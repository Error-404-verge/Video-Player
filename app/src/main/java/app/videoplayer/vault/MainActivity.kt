package app.videoplayer.vault

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.database.Cursor
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.videoplayer.vault.crypto.PvidContainer
import app.videoplayer.vault.crypto.PvidFileInfo
import app.videoplayer.vault.crypto.PvidHeader
import app.videoplayer.vault.crypto.PvidPasswordManager
import app.videoplayer.vault.crypto.PvidReader
import java.io.FileOutputStream
import java.util.Arrays
import java.util.concurrent.Executors

/**
 * Portable encrypted-file app. Encrypted and decrypted destination folders are
 * persisted separately. Each file is authenticated and portable independent
 * of this app's local settings or Android Keystore.
 */
class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("portable_file_settings", MODE_PRIVATE) }

    private var busyDialog: AlertDialog? = null
    private var player: ExoPlayer? = null
    private var playerReader: PvidReader? = null

    private var sourceUri: Uri? = null
    private var sourceName: String = "video"
    private var sourceSize: Long = 0L
    private var pendingCredential: CharArray? = null
    private var pendingCredentialMode: Int = PvidHeader.MODE_MASTER
    private var pendingDeleteOriginal = false

    private var pendingEncryptedUri: Uri? = null
    private var pendingDecryptPassword: CharArray? = null
    private var pendingLegacySecondPassword: CharArray? = null
    private var pendingDecryptTitle: String = "video"
    private var pendingDeleteEncrypted = false

    private companion object {
        const val REQUEST_SOURCE = 100
        const val REQUEST_ENCRYPT_FOLDER = 101
        const val REQUEST_DECRYPT_FOLDER = 102
        const val REQUEST_OPEN_PVID = 103
        const val REQUEST_DECRYPT_PVID = 104
        const val REQUEST_CHANGE_PVID_PASSWORD = 105
        const val REQUEST_SETTINGS_ENCRYPT_FOLDER = 106
        const val REQUEST_SETTINGS_DECRYPT_FOLDER = 107

        const val KEY_ENCRYPT_FOLDER = "encrypted_folder_uri"
        const val KEY_DECRYPT_FOLDER = "decrypted_folder_uri"
    }

    private data class Screen(val root: LinearLayout, val body: LinearLayout)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        window.statusBarColor = Color.rgb(18, 15, 29)
        window.navigationBarColor = Color.rgb(18, 15, 29)
        showHome()
    }

    override fun onDestroy() {
        releasePlayback()
        clearPendingEncryption()
        clearPendingDecryption()
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun createScreen(title: String, subtitle: String): Screen {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(26), dp(22), dp(14))
            setBackgroundColor(Color.rgb(18, 15, 29))
        }
        root.addView(TextView(this).apply {
            text = title
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(-1, -2))
        root.addView(TextView(this).apply {
            text = subtitle
            textSize = 14f
            setTextColor(Color.rgb(184, 174, 205))
            setPadding(0, dp(8), 0, dp(22))
        }, LinearLayout.LayoutParams(-1, -2))
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(20))
        }
        scroll.addView(body, android.widget.FrameLayout.LayoutParams(-1, -2))
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        return Screen(root, body)
    }

    private fun add(parent: LinearLayout, view: View, bottom: Int = 12) {
        parent.addView(view, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(bottom) })
    }

    private fun label(value: String, size: Float = 15f): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(Color.rgb(236, 232, 245))
            setPadding(dp(2), dp(5), dp(2), dp(5))
        }

    private fun field(hint: String, password: Boolean = false): EditText =
        EditText(this).apply {
            this.hint = hint
            textSize = 16f
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(150, 143, 166))
            inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                else InputType.TYPE_CLASS_TEXT
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = rounded(Color.rgb(39, 34, 55), 14)
        }

    private fun button(text: String, primary: Boolean = false): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.WHITE)
            background = rounded(
                if (primary) Color.rgb(125, 91, 194) else Color.rgb(54, 47, 72), 15
            )
            minHeight = dp(52)
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }

    private fun rounded(color: Int, radius: Int) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private fun showHome() {
        releasePlayback()
        val screen = createScreen(
            "Private Video Player",
            "Encrypt videos into portable files, play them securely, or decrypt them back to normal video files."
        )
        add(screen.body, button("Encrypt a video", true).apply {
            setOnClickListener { chooseSourceVideo() }
        })
        add(screen.body, button("Open encrypted video").apply {
            setOnClickListener { chooseProtectedFile(REQUEST_OPEN_PVID) }
        })
        add(screen.body, button("Decrypt video").apply {
            setOnClickListener { chooseProtectedFile(REQUEST_DECRYPT_PVID) }
        })
        add(screen.body, button("Change an encrypted file's password").apply {
            setOnClickListener { chooseProtectedFile(REQUEST_CHANGE_PVID_PASSWORD) }
        })
        add(screen.body, button("Settings").apply {
            setOnClickListener { showSettings() }
        })
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(35, 30, 49), 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        add(info, label("PORTABLE FILES · TWO SEPARATE LOCATIONS", 13f).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(202, 181, 241))
        }, 5)
        add(info, label(
            "Encrypted files and decrypted videos have separate default folders. Choose each once; change them later in Settings. Each .pvid file carries its own salt and password envelope, so it can be opened on another device using the same password.",
            14f
        ).apply { setTextColor(Color.rgb(193, 184, 210)) }, 0)
        add(screen.body, info, 10)
        add(screen.body, label(
            "Master passwords saved in Settings are protected on this phone with Android Keystore. The encrypted files do not rely on that phone-only key.",
            12f
        ).apply { setTextColor(Color.rgb(155, 147, 174)) }, 0)
        setContentView(screen.root)
    }

    private fun showSettings() {
        val screen = createScreen("Settings", "Change default storage folders and the password saved on this device.")
        add(screen.body, label("ENCRYPTED VIDEO DESTINATION", 12f).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(202, 181, 241))
        }, 2)
        add(screen.body, label(folderDisplay(KEY_ENCRYPT_FOLDER), 13f))
        add(screen.body, button("Choose / change encrypted folder").apply {
            setOnClickListener { chooseFolder(REQUEST_SETTINGS_ENCRYPT_FOLDER) }
        })
        add(screen.body, label("DECRYPTED VIDEO DESTINATION", 12f).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(202, 181, 241))
        }, 2)
        add(screen.body, label(folderDisplay(KEY_DECRYPT_FOLDER), 13f))
        add(screen.body, button("Choose / change decrypted folder").apply {
            setOnClickListener { chooseFolder(REQUEST_SETTINGS_DECRYPT_FOLDER) }
        })
        add(screen.body, label("MASTER PASSWORD", 12f).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(202, 181, 241))
        }, 8)
        add(screen.body, label(
            if (MasterPasswordStore.hasPassword(this)) {
                "A master password is saved securely on this device."
            } else {
                "No master password is saved yet. You can enter one here or create it the first time you encrypt using Master password."
            }, 13f
        ))
        add(screen.body, button("Enter / change master password", true).apply {
            setOnClickListener { showMasterPasswordSettings() }
        })
        add(screen.body, label(
            "Changing the saved master password affects future encryptions and the password available on this phone. Existing .pvid files keep the password they were originally encrypted with. Use the file-password option to update an individual file.",
            12f
        ).apply { setTextColor(Color.rgb(155, 147, 174)) }, 14)
        add(screen.body, button("Back").apply { setOnClickListener { showHome() } })
        setContentView(screen.root)
    }

    private fun folderDisplay(key: String): String {
        val raw = prefs.getString(key, null) ?: return "Not set yet — the app will ask the first time."
        return try {
            val uri = Uri.parse(raw)
            val doc = DocumentFile.fromTreeUri(this, uri)
            if (doc != null && doc.isDirectory && doc.canWrite()) "Saved folder: " + (doc.name ?: uri.lastPathSegment)
            else "Saved folder is no longer available — choose another."
        } catch (_: Exception) { "Saved folder is unavailable — choose another." }
    }

    private fun showMasterPasswordSettings() {
        val saved = try { MasterPasswordStore.load(this) } catch (error: Exception) {
            showError("Could not read saved password", error.message ?: "Please set it again.")
            return
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val current = field("Current master password", true)
        current.visibility = if (saved == null) View.GONE else View.VISIBLE
        val next = field("New master password (at least 8 characters)", true)
        val confirm = field("Confirm new master password", true)
        if (saved != null) add(panel, current, 5)
        add(panel, next, 5)
        add(panel, confirm, 0)
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (saved == null) "Set master password" else "Change master password")
            .setView(panel)
            .setNegativeButton("Cancel") { _, _ -> wipe(saved) }
            .setPositiveButton("Save securely", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val oldValue = if (saved == null) null else current.text.toString().toCharArray()
                val newValue = next.text.toString().toCharArray()
                val confirmValue = confirm.text.toString().toCharArray()
                if ((saved != null && (oldValue == null || !oldValue.contentEquals(saved))) ||
                    newValue.size < 8 || !newValue.contentEquals(confirmValue)) {
                    wipe(oldValue); wipe(newValue); wipe(confirmValue)
                    toast("Check the current password and make sure the new passwords match (8+ characters).")
                    return@setOnClickListener
                }
                try {
                    MasterPasswordStore.save(this, newValue)
                    wipe(oldValue)
                    wipe(newValue)
                    wipe(confirmValue)
                    wipe(saved)
                    dialog.dismiss()
                    showSettings()
                    toast("Master password saved securely on this device.")
                } catch (error: Exception) {
                    wipe(oldValue); wipe(newValue); wipe(confirmValue)
                    showError("Could not save master password", error.message ?: "Android Keystore is unavailable.")
                }
            }
        }
        dialog.show()
    }

    private fun chooseSourceVideo() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQUEST_SOURCE)
    }

    private fun chooseProtectedFile(requestCode: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, requestCode)
    }

    private fun chooseFolder(requestCode: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, requestCode)
        } catch (_: Exception) {
            toast("Android could not open the folder picker.")
        }
    }

    @Deprecated("Storage Access Framework callbacks are retained for broad Android compatibility.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK) {
            when (requestCode) {
                REQUEST_ENCRYPT_FOLDER -> {
                    clearPendingEncryption()
                    sourceUri = null
                }
                REQUEST_DECRYPT_FOLDER -> clearPendingDecryption()
            }
            return
        }
        val uri = data?.data ?: return
        when (requestCode) {
            REQUEST_SOURCE -> {
                keepPermission(data)
                val size = querySize(uri)
                if (size == null || size <= 0L) {
                    toast("Could not read the selected video's size. Choose a local video from Downloads or Files.")
                    return
                }
                sourceUri = uri
                sourceName = queryDisplayName(uri) ?: "video.mp4"
                sourceSize = size
                showEncryptDialog()
            }
            REQUEST_ENCRYPT_FOLDER -> {
                keepPermission(data)
                saveFolder(KEY_ENCRYPT_FOLDER, uri)
                encryptIntoSavedFolder()
            }
            REQUEST_DECRYPT_FOLDER -> {
                keepPermission(data)
                saveFolder(KEY_DECRYPT_FOLDER, uri)
                decryptIntoSavedFolder()
            }
            REQUEST_SETTINGS_ENCRYPT_FOLDER -> {
                keepPermission(data)
                saveFolder(KEY_ENCRYPT_FOLDER, uri)
                showSettings()
                toast("Encrypted-video folder updated.")
            }
            REQUEST_SETTINGS_DECRYPT_FOLDER -> {
                keepPermission(data)
                saveFolder(KEY_DECRYPT_FOLDER, uri)
                showSettings()
                toast("Decrypted-video folder updated.")
            }
            REQUEST_OPEN_PVID, REQUEST_DECRYPT_PVID, REQUEST_CHANGE_PVID_PASSWORD -> {
                keepPermission(data)
                inspectProtectedFile(uri, requestCode)
            }
        }
    }

    private fun keepPermission(data: Intent) {
        val uri = data.data ?: return
        val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        if ((data.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0 && flags != 0) {
            try { contentResolver.takePersistableUriPermission(uri, flags) } catch (_: Exception) { }
        }
    }

    private fun saveFolder(key: String, uri: Uri) {
        prefs.edit().putString(key, uri.toString()).commit()
    }

    private fun getSavedFolder(key: String): DocumentFile? {
        val raw = prefs.getString(key, null) ?: return null
        return try {
            DocumentFile.fromTreeUri(this, Uri.parse(raw))?.takeIf { it.isDirectory && it.canWrite() }
        } catch (_: Exception) { null }
    }

    private fun queryDisplayName(uri: Uri): String? {
        var cursor: Cursor? = null
        return try {
            cursor = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (cursor != null && cursor.moveToFirst()) {
                cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
            } else null
        } catch (_: Exception) { null }
        finally { cursor?.close() }
    }

    private fun querySize(uri: Uri): Long? {
        var cursor: Cursor? = null
        try {
            cursor = contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            if (cursor != null && cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (index >= 0 && !cursor.isNull(index)) return cursor.getLong(index).takeIf { it > 0L }
            }
        } catch (_: Exception) {
        } finally { cursor?.close() }
        return try {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length.takeIf { size -> size > 0L } }
        } catch (_: Exception) { null }
    }

    private fun showEncryptDialog() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        add(panel, label("Source: " + sourceName, 14f), 2)
        add(panel, label(formatBytes(sourceSize) + " · The original is not changed unless you request deletion.", 12f)
            .apply { setTextColor(Color.rgb(170, 162, 190)) }, 8)
        add(panel, label("ENCRYPT WITH", 12f).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(202, 181, 241))
        }, 2)
        val modes = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val masterChoice = RadioButton(this).apply { text = "Master password"; setTextColor(Color.WHITE); id = View.generateViewId() }
        val individualChoice = RadioButton(this).apply { text = "Individual password for this video"; setTextColor(Color.WHITE); id = View.generateViewId() }
        modes.addView(masterChoice); modes.addView(individualChoice); modes.check(masterChoice.id)
        add(panel, modes, 6)

        val savedMaster = try { MasterPasswordStore.load(this) } catch (_: Exception) { null }
        val masterInfo = label(
            if (savedMaster != null) "The saved master password will be used. Manage it in Settings."
            else "No master password is saved. Enter one here; it will be stored securely on this phone.",
            12f
        ).apply { setTextColor(Color.rgb(176, 166, 198)) }
        val master = field("Master password (8+ characters)", true)
        val masterConfirm = field("Confirm master password", true)
                val individual = field("Individual password (8+ characters)", true)
        val individualConfirm = field("Confirm individual password", true)
        add(panel, masterInfo, 2)
        add(panel, master, 3)
        add(panel, masterConfirm, 8)
        add(panel, individual, 3)
        add(panel, individualConfirm, 8)
        individual.visibility = View.GONE
        individualConfirm.visibility = View.GONE
        val deleteOriginal = CheckBox(this).apply {
            text = "Delete original unencrypted video after successful encryption"
            setTextColor(Color.WHITE)
        }
        add(panel, deleteOriginal, 0)

        fun refresh() {
            val useMaster = modes.checkedRadioButtonId == masterChoice.id
            masterInfo.visibility = if (useMaster) View.VISIBLE else View.GONE
            master.visibility = if (useMaster && savedMaster == null) View.VISIBLE else View.GONE
            masterConfirm.visibility = if (useMaster && savedMaster == null) View.VISIBLE else View.GONE
            individual.visibility = if (useMaster) View.GONE else View.VISIBLE
            individualConfirm.visibility = if (useMaster) View.GONE else View.VISIBLE
        }
        modes.setOnCheckedChangeListener { _, _ -> refresh() }
        refresh()

        val dialog = AlertDialog.Builder(this)
            .setTitle("Encrypt video")
            .setView(panel)
            .setNegativeButton("Cancel") { _, _ -> wipe(savedMaster); sourceUri = null }
            .setPositiveButton("Continue", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val useMaster = modes.checkedRadioButtonId == masterChoice.id
                val mode = if (useMaster) PvidHeader.MODE_MASTER else PvidHeader.MODE_INDIVIDUAL
                val password = if (useMaster && savedMaster != null) savedMaster.copyOf()
                    else if (useMaster) master.text.toString().toCharArray()
                    else individual.text.toString().toCharArray()
                val confirmValue = if (useMaster && savedMaster == null) masterConfirm.text.toString().toCharArray()
                    else if (!useMaster) individualConfirm.text.toString().toCharArray() else null
                if (password.size < 8 || (confirmValue != null && !password.contentEquals(confirmValue))) {
                    wipe(password); wipe(confirmValue)
                    toast("Enter a password of at least 8 characters and confirm it correctly.")
                    return@setOnClickListener
                }
                try {
                    if (useMaster && savedMaster == null) MasterPasswordStore.save(this, password)
                } catch (error: Exception) {
                    wipe(password); wipe(confirmValue); wipe(savedMaster)
                    showError("Master password could not be saved", error.message ?: "Check Android Keystore.")
                    return@setOnClickListener
                }
                wipe(confirmValue)
                clearPendingEncryption()
                pendingCredential = password
                pendingCredentialMode = mode
                pendingDeleteOriginal = deleteOriginal.isChecked
                wipe(savedMaster)
                dialog.dismiss()
                encryptIntoSavedFolder()
            }
        }
        dialog.show()
    }

    private fun clearPendingEncryption() {
        wipe(pendingCredential)
        pendingCredential = null
        pendingDeleteOriginal = false
    }

    private fun encryptIntoSavedFolder() {
        val folder = getSavedFolder(KEY_ENCRYPT_FOLDER)
        if (folder == null) {
            chooseFolder(REQUEST_ENCRYPT_FOLDER)
            return
        }
        encryptIntoFolder(folder)
    }

    private fun encryptIntoFolder(directory: DocumentFile) {
        val source = sourceUri ?: run { clearPendingEncryption(); return }
        val password = pendingCredential?.copyOf() ?: run {
            toast("Choose a password before encrypting.")
            return
        }
        val mode = pendingCredentialMode
        val deleteSource = pendingDeleteOriginal
        val title = sourceName
        val size = sourceSize
        val outputName = safeFileName(title) + ".pvid"
        val destination = createUniqueFile(directory, outputName, "application/octet-stream")
        if (destination == null) {
            wipe(password)
            clearPendingEncryption()
            showError("Cannot create encrypted file", "The selected encrypted-video folder is not writable.")
            return
        }
        showBusy("Encrypting video to the selected folder…")
        worker.execute {
            try {
                val input = contentResolver.openInputStream(source)
                    ?: throw IllegalStateException("Could not open the original video.")
                val output = contentResolver.openOutputStream(destination.uri, "w")
                    ?: throw IllegalStateException("Could not write to the selected encrypted-video folder.")
                input.use { inStream ->
                    output.use { outStream ->
                        PvidContainer.encryptStream(inStream, size, outStream, password, mode)
                    }
                }
                val expected = expectedEncryptedLength(size)
                val actual = destination.length()
                check(actual <= 0L || actual == expected) { "The encrypted file did not finish writing correctly." }
                val originalDeleted = if (deleteSource) {
                    try { DocumentFile.fromSingleUri(this, source)?.delete() == true } catch (_: Exception) { false }
                } else false
                mainHandler.post {
                    dismissBusy()
                    clearPendingEncryption()
                    sourceUri = null
                    val message = "Encrypted file saved as " + (destination.name ?: outputName) +
                        if (deleteSource) {
                            if (originalDeleted) ". The original unencrypted video was deleted."
                            else ". Android did not allow deleting the original; it has been kept."
                        } else ". The original unencrypted video was kept."
                    AlertDialog.Builder(this)
                        .setTitle("Encryption complete")
                        .setMessage(message)
                        .setPositiveButton("Done") { _, _ -> showHome() }
                        .show()
                }
            } catch (error: Exception) {
                try { destination.delete() } catch (_: Exception) { }
                mainHandler.post {
                    dismissBusy()
                    clearPendingEncryption()
                    sourceUri = null
                    showError("Encryption failed", error.message ?: "The original video has been kept.")
                }
            } finally { wipe(password) }
        }
    }

    private fun inspectProtectedFile(uri: Uri, requestCode: Int) {
        showBusy("Reading encrypted-file header…")
        worker.execute {
            try {
                val input = contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Could not open the selected file.")
                val info = input.use { PvidContainer.inspect(it) }
                val title = queryDisplayName(uri) ?: "Protected video.pvid"
                mainHandler.post {
                    dismissBusy()
                    when (requestCode) {
                        REQUEST_OPEN_PVID -> showCredentialDialog(uri, title, info, false)
                        REQUEST_DECRYPT_PVID -> showCredentialDialog(uri, title, info, true)
                        REQUEST_CHANGE_PVID_PASSWORD -> showPasswordChangeDialog(uri, title, info)
                    }
                }
            } catch (error: Exception) {
                mainHandler.post {
                    dismissBusy()
                    showError("Not a supported encrypted video", error.message ?: "Choose a PVID file.")
                }
            }
        }
    }

    private fun showCredentialDialog(uri: Uri, title: String, info: PvidFileInfo, decrypt: Boolean) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val saved = if (info.credentialMode == PvidHeader.MODE_MASTER) {
            try { MasterPasswordStore.load(this) } catch (_: Exception) { null }
        } else null
        val first = field(
            if (info.requiresLegacySecondPassword || info.credentialMode == PvidHeader.MODE_MASTER)
                "Master password" else "Individual video password",
            true
        )
        if (saved != null) first.setText(String(saved))
        add(panel, label(
            if (info.requiresLegacySecondPassword) {
                "This is a previous-beta file. It requires its original master password and separate video password."
            } else if (info.credentialMode == PvidHeader.MODE_MASTER) {
                "Enter the master password selected when this file was encrypted."
            } else {
                "Enter the individual password selected for this file. No master password is needed."
            }, 13f
        ), 5)
        add(panel, first, 5)
        val legacySecond = if (info.requiresLegacySecondPassword) field("Legacy separate video password", true) else null
        legacySecond?.let { add(panel, it, 5) }
        val deleteEncrypted = if (decrypt) CheckBox(this).apply {
            text = "Delete this encrypted .pvid file after successful decryption"
            setTextColor(Color.WHITE)
        } else null
        deleteEncrypted?.let { add(panel, it, 0) }

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (decrypt) "Decrypt " + title else "Unlock " + title)
            .setView(panel)
            .setNegativeButton("Cancel") { _, _ -> wipe(saved) }
            .setPositiveButton(if (decrypt) "Decrypt and save" else "Play video", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val password = first.text.toString().toCharArray()
                val legacyValue = legacySecond?.text?.toString()?.toCharArray()
                if (password.size < 8 || (info.requiresLegacySecondPassword &&
                        (legacyValue == null || legacyValue.size < 8))) {
                    wipe(password); wipe(legacyValue)
                    toast("Enter the required password(s).")
                    return@setOnClickListener
                }
                first.text?.clear(); legacySecond?.text?.clear()
                wipe(saved)
                dialog.dismiss()
                if (decrypt) beginDecryption(uri, title, password, legacyValue, deleteEncrypted?.isChecked == true)
                else openForPlayback(uri, title, password, legacyValue, info.credentialMode)
            }
        }
        dialog.show()
    }

    private fun openForPlayback(uri: Uri, title: String, password: CharArray,
                                legacySecond: CharArray?, mode: Int) {
        showBusy("Unlocking encrypted video…")
        worker.execute {
            var reader: PvidReader? = null
            try {
                val descriptor = contentResolver.openFileDescriptor(uri, "r")
                    ?: throw IllegalStateException("Could not open encrypted file for random access.")
                reader = PvidContainer.open(descriptor, password, legacySecond)
                val opened = reader ?: throw IllegalStateException("Could not open encrypted video.")
                reader = null
                if (mode == PvidHeader.MODE_MASTER && !MasterPasswordStore.hasPassword(this)) {
                    MasterPasswordStore.save(this, password)
                }
                mainHandler.post {
                    dismissBusy()
                    startPlayback(title.removeSuffix(".pvid"), opened)
                }
            } catch (error: Exception) {
                reader?.close()
                mainHandler.post {
                    dismissBusy()
                    showError("Unable to unlock video", error.message ?: "Wrong password or damaged file.")
                }
            } finally { wipe(password); wipe(legacySecond) }
        }
    }

    private fun beginDecryption(uri: Uri, title: String, password: CharArray,
                                legacySecond: CharArray?, deleteEncrypted: Boolean) {
        clearPendingDecryption()
        pendingEncryptedUri = uri
        pendingDecryptTitle = title
        pendingDecryptPassword = password
        pendingLegacySecondPassword = legacySecond
        pendingDeleteEncrypted = deleteEncrypted
        val directory = getSavedFolder(KEY_DECRYPT_FOLDER)
        if (directory == null) {
            chooseFolder(REQUEST_DECRYPT_FOLDER)
        } else {
            decryptIntoFolder(directory)
        }
    }

    private fun decryptIntoSavedFolder() {
        val directory = getSavedFolder(KEY_DECRYPT_FOLDER)
        if (directory == null) {
            clearPendingDecryption()
            showError("Decrypted folder unavailable", "Choose a decrypted-video folder in Settings and try again.")
            return
        }
        decryptIntoFolder(directory)
    }

    private fun decryptIntoFolder(directory: DocumentFile) {
        val uri = pendingEncryptedUri ?: run { clearPendingDecryption(); return }
        val password = pendingDecryptPassword?.copyOf() ?: run {
            clearPendingDecryption()
            toast("Enter the encrypted file password again.")
            return
        }
        val legacySecond = pendingLegacySecondPassword?.copyOf()
        val title = pendingDecryptTitle
        val deleteEncrypted = pendingDeleteEncrypted
        val outputName = decryptOutputName(title)
        val mime = mimeForName(outputName)
        val destination = createUniqueFile(directory, outputName, mime)
        if (destination == null) {
            wipe(password); wipe(legacySecond)
            clearPendingDecryption()
            showError("Cannot create decrypted video", "The selected decrypted-video folder is not writable.")
            return
        }
        showBusy("Decrypting video to the selected folder…")
        worker.execute {
            var reader: PvidReader? = null
            try {
                val descriptor = contentResolver.openFileDescriptor(uri, "r")
                    ?: throw IllegalStateException("Could not open the encrypted file.")
                val openedReader = PvidContainer.open(descriptor, password, legacySecond)
                reader = openedReader
                val plainSize = openedReader.plaintextSize
                val usedMasterPassword = openedReader.credentialMode == PvidHeader.MODE_MASTER
                val output = contentResolver.openOutputStream(destination.uri, "w")
                    ?: throw IllegalStateException("Could not write to the decrypted-video folder.")
                var position = 0L
                val buffer = ByteArray(PvidHeader.CHUNK_SIZE)
                try {
                    output.use { out ->
                        while (position < plainSize) {
                            val amount = minOf(buffer.size.toLong(), plainSize - position).toInt()
                            val count = openedReader.readAt(position, buffer, 0, amount)
                            check(count == amount) { "Decrypted video ended unexpectedly." }
                            out.write(buffer, 0, count)
                            Arrays.fill(buffer, 0, count, 0.toByte())
                            position += count.toLong()
                        }
                        out.flush()
                    }
                } finally {
                    Arrays.fill(buffer, 0)
                }
                check(position == plainSize) { "Decrypted video size validation failed." }
                val restoredSize = destination.length()
                check(restoredSize <= 0L || restoredSize == plainSize) {
                    "The restored video file did not finish writing correctly."
                }
                openedReader.close()
                reader = null
                if (usedMasterPassword && !MasterPasswordStore.hasPassword(this)) {
                    MasterPasswordStore.save(this, password)
                }
                val encryptedDeleted = if (deleteEncrypted) {
                    try { DocumentFile.fromSingleUri(this, uri)?.delete() == true } catch (_: Exception) { false }
                } else false
                mainHandler.post {
                    dismissBusy()
                    clearPendingDecryption()
                    val message = "Decrypted video saved as " + (destination.name ?: outputName) +
                        if (deleteEncrypted) {
                            if (encryptedDeleted) ". The original encrypted file was deleted."
                            else ". Android did not allow deleting the encrypted source; it has been kept."
                        } else ". The original encrypted file was kept."
                    AlertDialog.Builder(this)
                        .setTitle("Decryption complete")
                        .setMessage(message)
                        .setPositiveButton("Done") { _, _ -> showHome() }
                        .show()
                }
            } catch (error: Exception) {
                reader?.close()
                try { destination.delete() } catch (_: Exception) { }
                mainHandler.post {
                    dismissBusy()
                    clearPendingDecryption()
                    showError("Decryption failed", error.message ?: "The encrypted original has been kept.")
                }
            } finally {
                wipe(password); wipe(legacySecond)
            }
        }
    }

    private fun clearPendingDecryption() {
        wipe(pendingDecryptPassword)
        wipe(pendingLegacySecondPassword)
        pendingDecryptPassword = null
        pendingLegacySecondPassword = null
        pendingEncryptedUri = null
        pendingDeleteEncrypted = false
    }

    private fun showPasswordChangeDialog(uri: Uri, title: String, info: PvidFileInfo) {
        if (info.isLegacyFormat) {
            showError("Previous-beta encrypted file",
                "This older format can be opened and decrypted, but its password cannot be changed in place. Decrypt it and encrypt it again with the new password.")
            return
        }
        if (info.requiresLegacySecondPassword) {
            showError("Previous-beta file", "Change its password by decrypting it, then encrypting it again with the new password.")
            return
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val savedMaster = try { MasterPasswordStore.load(this) } catch (_: Exception) { null }
        val old = field(if (info.credentialMode == PvidHeader.MODE_MASTER) "Current master password" else "Current individual password", true)
        if (savedMaster != null && info.credentialMode == PvidHeader.MODE_MASTER) old.setText(String(savedMaster))
        add(panel, old, 8)
        add(panel, label("CHANGE FILE PASSWORD TO", 12f).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(202, 181, 241))
        }, 2)
        val modes = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val masterChoice = RadioButton(this).apply { text = "Saved master password"; setTextColor(Color.WHITE); id = View.generateViewId() }
        val individualChoice = RadioButton(this).apply { text = "New individual password"; setTextColor(Color.WHITE); id = View.generateViewId() }
        modes.addView(masterChoice); modes.addView(individualChoice); modes.check(masterChoice.id)
        add(panel, modes, 4)
        val newIndividual = field("New individual password (8+ characters)", true)
        val confirmIndividual = field("Confirm new individual password", true)
        add(panel, newIndividual, 3); add(panel, confirmIndividual, 0)
        fun refresh() {
            val individual = modes.checkedRadioButtonId == individualChoice.id
            newIndividual.visibility = if (individual) View.VISIBLE else View.GONE
            confirmIndividual.visibility = if (individual) View.VISIBLE else View.GONE
        }
        modes.setOnCheckedChangeListener { _, _ -> refresh() }
        refresh()

        val dialog = AlertDialog.Builder(this)
            .setTitle("Change password · " + title)
            .setView(panel)
            .setNegativeButton("Cancel") { _, _ -> wipe(savedMaster) }
            .setPositiveButton("Update file", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val oldValue = old.text.toString().toCharArray()
                val newMode = if (modes.checkedRadioButtonId == masterChoice.id)
                    PvidHeader.MODE_MASTER else PvidHeader.MODE_INDIVIDUAL
                val newValue = if (newMode == PvidHeader.MODE_MASTER) {
                    savedMaster?.copyOf()
                } else newIndividual.text.toString().toCharArray()
                val confirm = if (newMode == PvidHeader.MODE_INDIVIDUAL)
                    confirmIndividual.text.toString().toCharArray() else null
                if (oldValue.size < 8 || newValue == null || newValue.size < 8 ||
                    (confirm != null && !newValue.contentEquals(confirm))) {
                    wipe(oldValue); wipe(newValue); wipe(confirm)
                    toast("Enter the current password and a valid new password.")
                    return@setOnClickListener
                }
                old.text?.clear(); newIndividual.text?.clear(); confirmIndividual.text?.clear()
                wipe(confirm)
                wipe(savedMaster)
                dialog.dismiss()
                applyFilePasswordChange(uri, oldValue, newValue, newMode)
            }
        }
        dialog.show()
    }

    private fun applyFilePasswordChange(uri: Uri, oldPassword: CharArray,
                                        newPassword: CharArray, newMode: Int) {
        showBusy("Updating this file's password envelope…")
        worker.execute {
            var reader: PvidReader? = null
            var writeDescriptor: ParcelFileDescriptor? = null
            try {
                val readDescriptor = contentResolver.openFileDescriptor(uri, "r")
                    ?: throw IllegalStateException("Could not open encrypted file.")
                val openedReader = PvidContainer.open(readDescriptor, oldPassword)
                reader = openedReader
                writeDescriptor = contentResolver.openFileDescriptor(uri, "rw")
                    ?: throw IllegalStateException("This storage provider does not permit password changes.")
                val output = FileOutputStream(writeDescriptor.fileDescriptor)
                PvidPasswordManager.changeCredential(openedReader, output.channel, newPassword, newMode)
                writeDescriptor.fileDescriptor.sync()
                output.close()
                writeDescriptor.close()
                writeDescriptor = null
                openedReader.close()
                reader = null
                if (newMode == PvidHeader.MODE_MASTER) MasterPasswordStore.save(this, newPassword)
                mainHandler.post {
                    dismissBusy()
                    showHome()
                    toast("This encrypted file's password has been changed. Other copies are unchanged.")
                }
            } catch (error: Exception) {
                mainHandler.post {
                    dismissBusy()
                    showError("Password was not changed", error.message ?: "Check the current password and file permissions.")
                }
            } finally {
                try { writeDescriptor?.close() } catch (_: Exception) { }
                try { reader?.close() } catch (_: Exception) { }
                wipe(oldPassword); wipe(newPassword)
            }
        }
    }

    private fun startPlayback(title: String, reader: PvidReader) {
        releasePlayback()
        playerReader = reader
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(12), dp(8))
            setBackgroundColor(Color.rgb(18, 15, 29))
        }
        top.addView(button("‹  Home").apply { setOnClickListener { closePlayer() } },
            LinearLayout.LayoutParams(-2, dp(46)))
        top.addView(TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(12), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(top, LinearLayout.LayoutParams(-1, -2))
        val view = PlayerView(this).apply {
            useController = true
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            setBackgroundColor(Color.BLACK)
            keepScreenOn = true
        }
        root.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        try {
            val exo = ExoPlayer.Builder(this).build()
            player = exo
            view.player = exo
            exo.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    toast("Playback error: " + (error.message ?: "Unable to decode this video."))
                }
            })
            val media = MediaItem.fromUri(Uri.parse("pvid://portable-file"))
            exo.setMediaSource(
                ProgressiveMediaSource.Factory(PvidDataSourceFactory(reader)).createMediaSource(media)
            )
            exo.prepare()
            exo.playWhenReady = true
        } catch (error: Exception) {
            releasePlayback()
            showHome()
            showError("Player error", error.message ?: "Unable to start playback.")
        }
    }

    private fun closePlayer() {
        releasePlayback()
        showHome()
    }

    private fun releasePlayback() {
        player?.release()
        player = null
        playerReader?.close()
        playerReader = null
    }

    private fun createUniqueFile(directory: DocumentFile, requestedName: String, mime: String): DocumentFile? {
        val base = requestedName.substringBeforeLast('.', requestedName)
        val extension = requestedName.substringAfterLast('.', "")
        var candidate = requestedName
        var index = 1
        while (directory.findFile(candidate) != null && index < 1000) {
            candidate = if (extension.isBlank()) "$base ($index)" else "$base ($index).$extension"
            index++
        }
        return directory.createFile(mime, candidate)
    }

    private fun safeFileName(value: String): String {
        val cleaned = value.substringAfterLast('/')
            .replace("/", "_").replace("\\", "_")
            .replace(":", "_").replace("*", "_").replace("?", "_")
            .replace("\"", "_").replace("<", "_").replace(">", "_")
            .replace("|", "_").trim()
        return cleaned.take(160).ifBlank { "video.mp4" }
    }

    private fun decryptOutputName(encryptedName: String): String {
        val trimmed = encryptedName.removeSuffix(".pvid").removeSuffix(".PVID")
        return safeFileName(trimmed).ifBlank { "decrypted-video.mp4" }
    }

    private fun mimeForName(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "video/mp4"
    }

    private fun expectedEncryptedLength(plainSize: Long): Long {
        val chunks = ((plainSize - 1L) / PvidHeader.CHUNK_SIZE) + 1L
        return Math.addExact(PvidHeader.HEADER_SIZE.toLong(),
            Math.addExact(plainSize, Math.multiplyExact(chunks, PvidHeader.GCM_TAG_BYTES.toLong())))
    }

    private fun showBusy(message: String) {
        dismissBusy()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(20))
            addView(ProgressBar(this@MainActivity), LinearLayout.LayoutParams(dp(34), dp(34)))
            addView(TextView(this@MainActivity).apply {
                text = message
                textSize = 15f
                setTextColor(Color.WHITE)
                setPadding(dp(16), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        busyDialog = AlertDialog.Builder(this).setView(panel).setCancelable(false).create().also { it.show() }
    }

    private fun dismissBusy() {
        busyDialog?.dismiss()
        busyDialog = null
    }

    private fun showError(title: String, message: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setPositiveButton("OK") { _, _ -> showHome() }.show()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun wipe(value: CharArray?) {
        if (value != null) Arrays.fill(value, '\u0000')
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = -1
        do { value /= 1024.0; unit++ } while (value >= 1024.0 && unit < units.lastIndex)
        return String.format(java.util.Locale.US, "%.1f %s", value, units[unit])
    }
}
