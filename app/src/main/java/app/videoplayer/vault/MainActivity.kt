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
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import androidx.core.content.FileProvider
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
import java.io.File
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

    private data class SourceVideo(val uri: Uri, val name: String, val size: Long, val category: DolphinFileCategory)
    private data class BatchDecryptItem(val uri: Uri, val title: String, val password: CharArray,
        val legacySecond: CharArray?, val deleteEncrypted: Boolean)
    private data class BatchDecryptSource(val uri: Uri, val title: String, val info: PvidFileInfo)
    private var sourceFiles: List<SourceVideo> = emptyList()
    private var pendingCredential: CharArray? = null
    private var pendingBatchDecrypt: List<BatchDecryptItem> = emptyList()
    private var pendingBatchMasterSources: List<BatchDecryptSource> = emptyList()
    private var pendingBatchMasterPassword: CharArray? = null
    private var pendingBatchMasterDeleteEncrypted = false
    private var busyText: TextView? = null
    private var pendingCredentialMode: Int = PvidHeader.MODE_MASTER
    private var pendingDeleteOriginal = false
    private var pendingSourceCategory: DolphinFileCategory = DolphinFileCategory.VIDEO
    private var pendingSettingsFolderKey: String? = null
    private var externalOpenFile: File? = null
    private var externalViewerLaunched = false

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
        window.statusBarColor = Color.rgb(248, 252, 253)
        window.navigationBarColor = Color.rgb(248, 252, 253)
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        File(cacheDir, "dolphin-open").listFiles()?.forEach { it.delete() }
        showHome()
    }

    override fun onResume() {
        super.onResume()
        if (externalViewerLaunched) {
            externalOpenFile?.delete()
            externalOpenFile = null
            externalViewerLaunched = false
        }
    }

    override fun onDestroy() {
        releasePlayback()
        clearPendingEncryption()
        clearPendingDecryption()
        pendingBatchDecrypt.forEach { wipe(it.password); wipe(it.legacySecond) }
        pendingBatchDecrypt = emptyList()
        clearPendingBatchMaster()
        externalOpenFile?.delete()
        File(cacheDir, "dolphin-open").listFiles()?.forEach { it.delete() }
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun createScreen(title: String, subtitle: String): Screen {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(26), dp(22), dp(14))
            setBackgroundColor(Color.rgb(248, 252, 253))
        }
        root.addView(TextView(this).apply {
            text = title
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(35, 63, 79))
        }, LinearLayout.LayoutParams(-1, -2))
        root.addView(TextView(this).apply {
            text = subtitle
            textSize = 14f
            setTextColor(Color.rgb(105, 133, 147))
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
            setTextColor(Color.rgb(35, 63, 79))
            setPadding(dp(2), dp(5), dp(2), dp(5))
        }

    private fun field(hint: String, password: Boolean = false): EditText =
        EditText(this).apply {
            this.hint = hint
            textSize = 16f
            setSingleLine(true)
            setTextColor(Color.rgb(35, 63, 79))
            setHintTextColor(Color.rgb(132, 158, 171))
            inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                else InputType.TYPE_CLASS_TEXT
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = rounded(Color.rgb(239, 247, 249), 18)
        }

    private fun button(text: String, primary: Boolean = false): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.rgb(35, 63, 79))
            background = rounded(
                if (primary) Color.rgb(126, 189, 209) else Color.rgb(225, 240, 244), 22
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
        val screen = createScreen("Dolphin", "A calm, private place for your videos, photos, music and files.")
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.dolphin_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Dolphin logo"
        }
        screen.body.addView(logo, LinearLayout.LayoutParams(-1, dp(156)).apply { bottomMargin = dp(4) })
        add(screen.body, button("Encrypt files", true).apply { setOnClickListener { chooseSourceVideo() } })
        add(screen.body, button("Open encrypted file").apply { setOnClickListener { chooseProtectedFile(REQUEST_OPEN_PVID) } })
        add(screen.body, button("Decrypt files").apply { setOnClickListener { chooseProtectedFile(REQUEST_DECRYPT_PVID) } })
        add(screen.body, button("Change file password").apply { setOnClickListener { chooseProtectedFile(REQUEST_CHANGE_PVID_PASSWORD) } })
        add(screen.body, button("Settings").apply { setOnClickListener { showSettings() } })
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(231, 244, 247), 24)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        add(info, label("ONE APP · FIVE FILE TYPES", 13f).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(59, 128, 150))
        }, 5)
        add(info, label(
            "Dolphin protects files with authenticated encryption. Choose separate encrypted and restored folders for videos, images, audio, documents and other files in Settings.",
            14f
        ).apply { setTextColor(Color.rgb(91, 124, 140)) }, 0)
        add(screen.body, info, 10)
        add(screen.body, label(
            "Video and audio open in Dolphin. Other file types open with a compatible app after being decrypted to a temporary private cache file.",
            12f
        ).apply { setTextColor(Color.rgb(109, 139, 153)) }, 0)
        setContentView(screen.root)
    }

    private fun showSettings() {
        val screen = createScreen("Settings", "Choose separate encrypted and restored folders for each file type.")
        DolphinFileCategory.values().forEach { category ->
            add(screen.body, label(category.label.uppercase(), 13f).apply {
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(59, 128, 150))
            }, 2)
            add(screen.body, label("Encrypted folder · " + folderDisplay(category.encryptedFolderKey), 12f))
            add(screen.body, button("Choose encrypted " + category.label.lowercase() + " folder").apply {
                setOnClickListener {
                    pendingSettingsFolderKey = category.encryptedFolderKey
                    chooseFolder(REQUEST_SETTINGS_ENCRYPT_FOLDER)
                }
            })
            add(screen.body, label("Decrypted folder · " + folderDisplay(category.decryptedFolderKey), 12f))
            add(screen.body, button("Choose decrypted " + category.label.lowercase() + " folder").apply {
                setOnClickListener {
                    pendingSettingsFolderKey = category.decryptedFolderKey
                    chooseFolder(REQUEST_SETTINGS_DECRYPT_FOLDER)
                }
            }, 14)
        }
        add(screen.body, label("MASTER PASSWORD", 13f).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(59, 128, 150))
        }, 8)
        add(screen.body, label(
            if (MasterPasswordStore.hasPassword(this)) "A master password is saved securely on this device."
            else "No master password is saved yet. You can enter one here or create it during encryption.",
            13f
        ))
        add(screen.body, button("Enter / change master password", true).apply {
            setOnClickListener { showMasterPasswordSettings() }
        })
        add(screen.body, label(
            "The encrypted file itself remains portable and does not depend on this phone's saved master-password copy.",
            12f
        ).apply { setTextColor(Color.rgb(109, 139, 153)) }, 14)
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
        val items = DolphinFileCategory.values()
        AlertDialog.Builder(this)
            .setTitle("Choose the file type")
            .setItems(items.map { it.label + "  ·  ." + it.encryptedExtension }.toTypedArray()) { _, which ->
                pendingSourceCategory = items[which]
                val category = pendingSourceCategory
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = category.pickerMimeType
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                try { startActivityForResult(intent, REQUEST_SOURCE) }
                catch (_: Exception) { toast("Android could not open the file picker.") }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseProtectedFile(requestCode: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, requestCode == REQUEST_DECRYPT_PVID)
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
                REQUEST_SOURCE -> sourceFiles = emptyList()
                REQUEST_ENCRYPT_FOLDER -> {
                    clearPendingEncryption()
                    sourceFiles = emptyList()
                }
                REQUEST_DECRYPT_FOLDER -> {
                    clearPendingDecryption()
                    pendingBatchDecrypt.forEach { wipe(it.password); wipe(it.legacySecond) }
                    pendingBatchDecrypt = emptyList()
                    clearPendingBatchMaster()
                }
            }
            return
        }
        val resultIntent = data ?: return
        val uri = resultIntent.data ?: resultIntent.clipData?.getItemAt(0)?.uri ?: return
        when (requestCode) {
            REQUEST_SOURCE -> {
                val selected = mutableListOf<Uri>()
                val clip = resultIntent.clipData
                if (clip != null) {
                    for (index in 0 until clip.itemCount) clip.getItemAt(index).uri?.let { selected += it }
                } else selected += uri
                val items = mutableListOf<SourceVideo>()
                for (source in selected.distinct()) {
                    keepPermission(resultIntent, source)
                    val size = querySize(source)
                    if (size == null || size <= 0L) {
                        toast("One selected file has an unknown size or cannot be read.")
                        return
                    }
                    items += SourceVideo(source, queryDisplayName(source) ?: "file.bin", size, pendingSourceCategory)
                }
                if (items.isEmpty()) { toast("No files selected."); return }
                sourceFiles = items
                showEncryptDialog()
            }
            REQUEST_ENCRYPT_FOLDER -> {
                keepPermission(resultIntent)
                val category = sourceFiles.firstOrNull()?.category ?: DolphinFileCategory.VIDEO
                saveFolder(category.encryptedFolderKey, uri)
                encryptIntoSavedFolder()
            }
            REQUEST_DECRYPT_FOLDER -> {
                keepPermission(resultIntent)
                val category = pendingBatchDecrypt.firstOrNull()?.title?.let {
                    DolphinFileCategory.fromEncryptedName(it)
                } ?: pendingBatchMasterSources.firstOrNull()?.title?.let {
                    DolphinFileCategory.fromEncryptedName(it)
                } ?: DolphinFileCategory.fromEncryptedName(pendingDecryptTitle)
                saveFolder(category.decryptedFolderKey, uri)
                val folder = getSavedFolder(category.decryptedFolderKey)
                if (folder != null && pendingBatchDecrypt.isNotEmpty()) decryptBatchIntoFolder(folder)
                else if (folder != null && pendingBatchMasterSources.isNotEmpty()) decryptBatchWithMaster(folder)
                else decryptIntoSavedFolder()
            }
            REQUEST_SETTINGS_ENCRYPT_FOLDER -> {
                keepPermission(resultIntent)
                saveFolder(pendingSettingsFolderKey ?: DolphinFileCategory.VIDEO.encryptedFolderKey, uri)
                pendingSettingsFolderKey = null
                showSettings()
                toast("Encrypted folder updated.")
            }
            REQUEST_SETTINGS_DECRYPT_FOLDER -> {
                keepPermission(resultIntent)
                saveFolder(pendingSettingsFolderKey ?: DolphinFileCategory.VIDEO.decryptedFolderKey, uri)
                pendingSettingsFolderKey = null
                showSettings()
                toast("Decrypted folder updated.")
            }
            REQUEST_OPEN_PVID, REQUEST_CHANGE_PVID_PASSWORD -> {
                keepPermission(resultIntent)
                inspectProtectedFile(uri, requestCode)
            }
            REQUEST_DECRYPT_PVID -> {
                val selected = mutableListOf<Uri>()
                val clip = resultIntent.clipData
                if (clip != null) {
                    for (index in 0 until clip.itemCount) clip.getItemAt(index).uri?.let { selected += it }
                } else selected += uri
                val unique = selected.distinct()
                unique.forEach { keepPermission(resultIntent, it) }
                val categories = unique.map {
                    DolphinFileCategory.fromEncryptedName(queryDisplayName(it) ?: "file.pvid")
                }.distinct()
                if (categories.size > 1) {
                    toast("For batch decryption, select files from one type at a time. Their folders are kept separate.")
                    return
                }
                if (unique.size > 1) startBatchDecryptCollection(unique)
                else inspectProtectedFile(uri, requestCode)
            }
        }
    }

    private fun keepPermission(data: Intent, selectedUri: Uri? = data.data) {
        val uri = selectedUri ?: return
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
        val category = sourceFiles.firstOrNull()?.category ?: pendingSourceCategory
        val totalBytes = sourceFiles.sumOf { it.size }
        add(panel, label("Selected: " + sourceFiles.size + " " + category.label.lowercase() + " file(s)", 14f), 2)
        add(panel, label(sourceFiles.take(6).joinToString("\n") { "• " + it.name } +
            if (sourceFiles.size > 6) "\n…and " + (sourceFiles.size - 6) + " more" else "", 12f)
            .apply { setTextColor(Color.rgb(108, 138, 152)) }, 4)
        add(panel, label(formatBytes(totalBytes) + " total · Original files are kept unless you request deletion.", 12f)
            .apply { setTextColor(Color.rgb(108, 138, 152)) }, 8)
        add(panel, label("ENCRYPT WITH", 12f).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(59, 128, 150))
        }, 2)
        val modes = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val masterChoice = RadioButton(this).apply { text = "Master password"; setTextColor(Color.rgb(35, 63, 79)); id = View.generateViewId() }
        val individualChoice = RadioButton(this).apply { text = "One individual password for this batch"; setTextColor(Color.rgb(35, 63, 79)); id = View.generateViewId() }
        modes.addView(masterChoice); modes.addView(individualChoice); modes.check(masterChoice.id)
        add(panel, modes, 6)
        val savedMaster = try { MasterPasswordStore.load(this) } catch (_: Exception) { null }
        val masterInfo = label(
            if (savedMaster != null) "The saved master password will be used. Manage it in Settings."
            else "No master password is saved. Enter one here; it will be stored securely on this phone.",
            12f
        ).apply { setTextColor(Color.rgb(106, 138, 153)) }
        val master = field("Master password (8+ characters)", true)
        val masterConfirm = field("Confirm master password", true)
        val individual = field("Individual password (8+ characters)", true)
        val individualConfirm = field("Confirm individual password", true)
        add(panel, masterInfo, 2); add(panel, master, 3); add(panel, masterConfirm, 8)
        add(panel, individual, 3); add(panel, individualConfirm, 8)
        individual.visibility = View.GONE
        individualConfirm.visibility = View.GONE
        val deleteOriginal = CheckBox(this).apply {
            text = "Delete original files only after successful encryption"
            setTextColor(Color.rgb(35, 63, 79))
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
            .setTitle(if (sourceFiles.size == 1) "Encrypt file" else "Encrypt " + sourceFiles.size + " files")
            .setView(panel)
            .setNegativeButton("Cancel") { _, _ -> wipe(savedMaster); sourceFiles = emptyList() }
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

    private fun nextEncryptedNumber(directory: DocumentFile, extension: String): Int {
        val pattern = Regex("^(\\d+)\\." + Regex.escape(extension) + "$", RegexOption.IGNORE_CASE)
        val highest = directory.listFiles().mapNotNull { file ->
            pattern.matchEntire(file.name ?: "")?.groupValues?.get(1)?.toIntOrNull()
        }.maxOrNull() ?: 0
        return highest + 1
    }

    private fun updateBusyText(message: String) {
        busyText?.text = message
    }

    private fun encryptIntoSavedFolder() {
        val category = sourceFiles.firstOrNull()?.category ?: pendingSourceCategory
        val folder = getSavedFolder(category.encryptedFolderKey)
        if (folder == null) {
            chooseFolder(REQUEST_ENCRYPT_FOLDER)
            return
        }
        encryptIntoFolder(folder)
    }

    private fun encryptIntoFolder(directory: DocumentFile) {
        val sources = sourceFiles.toList()
        if (sources.isEmpty()) { clearPendingEncryption(); toast("Select at least one file."); return }
        val category = sources.first().category
        if (sources.any { it.category != category }) {
            clearPendingEncryption()
            sourceFiles = emptyList()
            showError("Mixed file types", "Encrypt one file type per batch so each type can be stored in its own folder.")
            return
        }
        val password = pendingCredential?.copyOf() ?: run {
            toast("Choose a password before encrypting.")
            return
        }
        val mode = pendingCredentialMode
        val deleteSource = pendingDeleteOriginal
        val extension = category.encryptedExtension
        val firstNumber = nextEncryptedNumber(directory, extension)
        showBusy("Preparing batch encryption…")
        worker.execute {
            val completed = mutableListOf<String>()
            val keptOriginals = mutableListOf<String>()
            var failedName: String? = null
            try {
                sources.forEachIndexed { index, source ->
                    mainHandler.post { updateBusyText("Encrypting " + (index + 1) + " of " + sources.size + "…") }
                    val outputName = (firstNumber + index).toString() + "." + extension
                    val destination = createUniqueFile(directory, outputName, "application/octet-stream")
                        ?: throw IllegalStateException("Could not create " + outputName + ".")
                    try {
                        val input = contentResolver.openInputStream(source.uri)
                            ?: throw IllegalStateException("Could not open " + source.name + ".")
                        val output = contentResolver.openOutputStream(destination.uri, "w")
                            ?: throw IllegalStateException("Could not write " + outputName + ".")
                        input.use { inStream ->
                            output.use { outStream ->
                                PvidContainer.encryptStream(inStream, source.size, outStream, password, mode, source.name)
                            }
                        }
                        val actual = destination.length()
                        check(actual <= 0L || actual == expectedEncryptedLength(source.size)) {
                            "Encrypted output validation failed for " + source.name + "."
                        }
                        completed += outputName
                        if (deleteSource) {
                            val deleted = try { DocumentFile.fromSingleUri(this, source.uri)?.delete() == true }
                                catch (_: Exception) { false }
                            if (!deleted) keptOriginals += source.name
                        }
                    } catch (error: Exception) {
                        try { destination?.delete() } catch (_: Exception) { }
                        failedName = source.name
                        throw error
                    }
                }
                mainHandler.post {
                    dismissBusy()
                    clearPendingEncryption()
                    sourceFiles = emptyList()
                    val message = "Encrypted " + completed.size + " " + category.label.lowercase() + " file(s): " +
                        completed.joinToString(", ") +
                        (if (deleteSource && keptOriginals.isNotEmpty())
                            "\nOriginals Android kept: " + keptOriginals.joinToString(", ")
                         else if (deleteSource) "\nOriginal files were deleted after successful encryption."
                         else "\nOriginal files were kept.") +
                        "\nOriginal filenames are encrypted inside each ." + extension + " file."
                    AlertDialog.Builder(this).setTitle("Encryption complete")
                        .setMessage(message).setPositiveButton("Done") { _, _ -> showHome() }.show()
                }
            } catch (error: Exception) {
                mainHandler.post {
                    dismissBusy()
                    clearPendingEncryption()
                    sourceFiles = emptyList()
                    val message = "Encrypted " + completed.size + " of " + sources.size + " file(s)." +
                        (if (completed.isNotEmpty()) "\nCompleted: " + completed.joinToString(", ") else "") +
                        "\nFailed: " + (failedName ?: "unknown") +
                        "\n" + (error.message ?: "Encryption failed.") +
                        "\nOriginals not yet processed were kept."
                    AlertDialog.Builder(this).setTitle("Batch encryption stopped")
                        .setMessage(message).setPositiveButton("Done") { _, _ -> showHome() }.show()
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
                val title = queryDisplayName(uri) ?: "Protected file.div"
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
                    showError("Not a supported encrypted file", error.message ?: "Choose a Dolphin file (.div, .gmi, .dua, .cod, .hto) or a legacy .pvid file.")
                }
            }
        }
    }

    private fun showCredentialDialog(
        uri: Uri, title: String, info: PvidFileInfo, decrypt: Boolean,
        onBatchCredential: ((CharArray, CharArray?, Boolean) -> Unit)? = null,
        onBatchCancel: (() -> Unit)? = null,
        prefillSavedMaster: Boolean = true,
        defaultDeleteEncrypted: Boolean = false
    ) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val saved = if (info.credentialMode == PvidHeader.MODE_MASTER && prefillSavedMaster) {
            try { MasterPasswordStore.load(this) } catch (_: Exception) { null }
        } else null
        val first = field(
            if (info.requiresLegacySecondPassword || info.credentialMode == PvidHeader.MODE_MASTER)
                "Master password" else "Individual file password",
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
            text = "Delete this encrypted file after successful decryption"
            setTextColor(Color.rgb(35, 63, 79))
        } else null
        deleteEncrypted?.let {
            it.isChecked = defaultDeleteEncrypted
            add(panel, it, 0)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (decrypt) "Decrypt " + title else "Unlock " + title)
            .setView(panel)
            .setNegativeButton("Cancel") { _, _ -> wipe(saved); onBatchCancel?.invoke() }
            .setPositiveButton(if (onBatchCredential != null) "Add password" else if (decrypt) "Decrypt and save" else "Open file", null)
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
                if (onBatchCredential != null) onBatchCredential(password, legacyValue, deleteEncrypted?.isChecked == true)
                else if (decrypt) beginDecryption(uri, title, password, legacyValue, deleteEncrypted?.isChecked == true)
                else openForPlayback(uri, title, password, legacyValue, info.credentialMode)
            }
        }
        dialog.show()
    }

    private fun startBatchDecryptCollection(uris: List<Uri>) {
        inspectBatchFileAt(uris, 0, mutableListOf())
    }

    private fun inspectBatchFileAt(
        uris: List<Uri>,
        index: Int,
        inspected: MutableList<BatchDecryptSource>
    ) {
        if (index >= uris.size) {
            showBatchDecryptMethodDialog(inspected.toList())
            return
        }
        val uri = uris[index]
        showBusy("Inspecting encrypted file " + (index + 1) + " of " + uris.size + "…")
        worker.execute {
            try {
                val input = contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Could not open selected encrypted file.")
                val info = input.use { PvidContainer.inspect(it) }
                val title = queryDisplayName(uri) ?: "Protected video.pvid"
                mainHandler.post {
                    dismissBusy()
                    inspected += BatchDecryptSource(uri, title, info)
                    inspectBatchFileAt(uris, index + 1, inspected)
                }
            } catch (error: Exception) {
                mainHandler.post {
                    dismissBusy()
                    showError("Could not read encrypted file", error.message ?: "Choose supported .pvid files.")
                }
            }
        }
    }

    private fun showBatchDecryptMethodDialog(sources: List<BatchDecryptSource>) {
        if (sources.isEmpty()) {
            showHome()
            return
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        add(panel, label("Selected: " + sources.size + " encrypted file(s)", 14f), 4)
        add(panel, label(
            sources.take(6).joinToString("\n") { "• " + it.title } +
                if (sources.size > 6) "\n…and " + (sources.size - 6) + " more" else "",
            12f
        ).apply { setTextColor(Color.rgb(108, 138, 152)) }, 8)

        val savedMaster = try { MasterPasswordStore.load(this) } catch (_: Exception) { null }
        val modes = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val masterChoice = RadioButton(this).apply {
            text = "Try one master password across the whole batch"
            setTextColor(Color.rgb(35, 63, 79))
            id = View.generateViewId()
        }
        val individualChoice = RadioButton(this).apply {
            text = "Enter a separate password for each file"
            setTextColor(Color.rgb(35, 63, 79))
            id = View.generateViewId()
        }
        modes.addView(masterChoice)
        modes.addView(individualChoice)
        modes.check(masterChoice.id)
        add(panel, modes, 6)

        val note = label(
            "The master password is tried first on every selected file. Any file it cannot unlock will be shown afterward for its own password.",
            12f
        ).apply { setTextColor(Color.rgb(106, 138, 153)) }
        val masterPassword = field("Master password (8+ characters)", true)
        if (savedMaster != null) masterPassword.setText(String(savedMaster))
        val deleteEncrypted = CheckBox(this).apply {
            text = "Delete encrypted originals after successful decryption"
            setTextColor(Color.rgb(35, 63, 79))
        }
        add(panel, note, 5)
        add(panel, masterPassword, 6)
        add(panel, deleteEncrypted, 0)

        fun refresh() {
            val useMaster = modes.checkedRadioButtonId == masterChoice.id
            note.visibility = if (useMaster) View.VISIBLE else View.GONE
            masterPassword.visibility = if (useMaster) View.VISIBLE else View.GONE
            deleteEncrypted.visibility = if (useMaster) View.VISIBLE else View.GONE
        }
        modes.setOnCheckedChangeListener { _, _ -> refresh() }
        refresh()

        val dialog = AlertDialog.Builder(this)
            .setTitle("Decrypt selected videos")
            .setView(panel)
            .setNegativeButton("Cancel") { _, _ -> wipe(savedMaster); showHome() }
            .setPositiveButton("Continue", null)
            .create()
        dialog.setOnCancelListener { wipe(savedMaster) }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (modes.checkedRadioButtonId == masterChoice.id) {
                    val password = masterPassword.text.toString().toCharArray()
                    if (password.size < 8) {
                        wipe(password)
                        toast("Enter a master password of at least 8 characters.")
                        return@setOnClickListener
                    }
                    masterPassword.text?.clear()
                    wipe(savedMaster)
                    dialog.dismiss()
                    startBatchMasterDecrypt(sources, password, deleteEncrypted.isChecked)
                } else {
                    wipe(savedMaster)
                    dialog.dismiss()
                    collectIndividualBatchCredentialAt(sources, 0, mutableListOf())
                }
            }
        }
        dialog.show()
    }

    private fun collectIndividualBatchCredentialAt(
        sources: List<BatchDecryptSource>,
        index: Int,
        collected: MutableList<BatchDecryptItem>
    ) {
        if (index >= sources.size) {
            pendingBatchDecrypt = collected.toList()
            val category = DolphinFileCategory.fromEncryptedName(sources.first().title)
            val folder = getSavedFolder(category.decryptedFolderKey)
            if (folder == null) chooseFolder(REQUEST_DECRYPT_FOLDER) else decryptBatchIntoFolder(folder)
            return
        }
        val source = sources[index]
        showCredentialDialog(source.uri, source.title, source.info, true,
            onBatchCredential = { password, legacy, delete ->
                collected += BatchDecryptItem(source.uri, source.title, password, legacy, delete)
                collectIndividualBatchCredentialAt(sources, index + 1, collected)
            },
            onBatchCancel = {
                collected.forEach { wipe(it.password); wipe(it.legacySecond) }
                collected.clear()
                pendingBatchDecrypt = emptyList()
                showHome()
            })
    }

    private fun startBatchMasterDecrypt(
        sources: List<BatchDecryptSource>,
        password: CharArray,
        deleteEncrypted: Boolean
    ) {
        clearPendingBatchMaster()
        pendingBatchMasterSources = sources
        pendingBatchMasterPassword = password
        pendingBatchMasterDeleteEncrypted = deleteEncrypted
        val category = DolphinFileCategory.fromEncryptedName(sources.first().title)
        val folder = getSavedFolder(category.decryptedFolderKey)
        if (folder == null) chooseFolder(REQUEST_DECRYPT_FOLDER) else decryptBatchWithMaster(folder)
    }

    private fun clearPendingBatchMaster() {
        wipe(pendingBatchMasterPassword)
        pendingBatchMasterPassword = null
        pendingBatchMasterSources = emptyList()
        pendingBatchMasterDeleteEncrypted = false
    }

    private fun decryptBatchWithMaster(directory: DocumentFile) {
        val sources = pendingBatchMasterSources
        val password = pendingBatchMasterPassword?.copyOf()
        val deleteEncrypted = pendingBatchMasterDeleteEncrypted
        clearPendingBatchMaster()
        if (sources.isEmpty() || password == null) {
            wipe(password)
            toast("No encrypted videos are ready to decrypt.")
            showHome()
            return
        }

        showBusy("Trying the master password across the batch…")
        worker.execute {
            val restored = mutableListOf<String>()
            val needsPassword = mutableListOf<BatchDecryptSource>()
            val errors = mutableListOf<String>()
            val keptEncrypted = mutableListOf<String>()
            try {
                sources.forEachIndexed { index, source ->
                    mainHandler.post {
                        updateBusyText("Trying master password · " + (index + 1) + " of " + sources.size + "…")
                    }
                    val attemptPassword = password.copyOf()
                    val openedReader = try {
                        val descriptor = contentResolver.openFileDescriptor(source.uri, "r")
                            ?: throw IllegalStateException("Could not open encrypted source.")
                        PvidContainer.open(descriptor, attemptPassword)
                    } catch (error: SecurityException) {
                        needsPassword += source
                        null
                    } catch (error: Exception) {
                        errors += source.title + ": " + (error.message ?: "Could not open encrypted file.")
                        null
                    } finally {
                        wipe(attemptPassword)
                    }
                    if (openedReader == null) return@forEachIndexed

                    var reader: PvidReader? = openedReader
                    var destination: DocumentFile? = null
                    try {
                        val plainSize = openedReader.plaintextSize
                        val usedMasterPassword = openedReader.credentialMode == PvidHeader.MODE_MASTER
                        val outputName = safeFileName(
                            openedReader.originalFileName ?: decryptOutputName(source.title)
                        )
                        val createdDestination = createUniqueFile(directory, outputName, mimeForName(outputName))
                            ?: throw IllegalStateException("Could not create restored file " + outputName + ".")
                        destination = createdDestination
                        val output = contentResolver.openOutputStream(createdDestination.uri, "w")
                            ?: throw IllegalStateException("Could not write to the decrypted folder.")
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
                        check(position == plainSize) { "Decrypted file size validation failed." }
                        val restoredSize = createdDestination.length()
                        check(restoredSize <= 0L || restoredSize == plainSize) {
                            "The restored video file did not finish writing correctly."
                        }
                        openedReader.close()
                        reader = null
                        restored += createdDestination.name ?: outputName
                        if (deleteEncrypted) {
                            val deleted = try {
                                DocumentFile.fromSingleUri(this, source.uri)?.delete() == true
                            } catch (_: Exception) { false }
                            if (!deleted) keptEncrypted += source.title
                        }
                        if (usedMasterPassword && !MasterPasswordStore.hasPassword(this)) {
                            try { MasterPasswordStore.save(this, password) } catch (_: Exception) { }
                        }
                    } catch (error: Exception) {
                        reader?.close()
                        try { destination?.delete() } catch (_: Exception) { }
                        errors += source.title + ": " + (error.message ?: "Decryption failed.")
                    }
                }
            } finally {
                wipe(password)
            }
            mainHandler.post {
                dismissBusy()
                showMasterBatchSummary(
                    sources.size, restored, needsPassword, errors, keptEncrypted, directory, deleteEncrypted
                )
            }
        }
    }

    private fun showMasterBatchSummary(
        total: Int,
        restored: List<String>,
        needsPassword: List<BatchDecryptSource>,
        errors: List<String>,
        keptEncrypted: List<String>,
        directory: DocumentFile,
        deleteEncrypted: Boolean
    ) {
        val message = "Master-password pass restored " + restored.size + " of " + total + " video(s)." +
            (if (restored.isNotEmpty()) "\n\nRestored: " + restored.joinToString(", ") else "") +
            (if (needsPassword.isNotEmpty()) {
                "\n\nNot unlocked by the master password (" + needsPassword.size + "):\n" +
                    needsPassword.joinToString("\n") { "• " + it.title } +
                    "\n\nEnter each remaining file's password now."
            } else "") +
            (if (errors.isNotEmpty()) "\n\nOther errors:\n" + errors.joinToString("\n") else "") +
            (if (keptEncrypted.isNotEmpty()) {
                "\n\nEncrypted originals Android kept:\n" + keptEncrypted.joinToString(", ")
            } else "")
        val builder = AlertDialog.Builder(this)
            .setTitle(if (needsPassword.isNotEmpty()) "Master-password batch finished" else "Batch decryption complete")
            .setMessage(message)
        if (needsPassword.isNotEmpty()) {
            builder.setPositiveButton("Enter file passwords") { _, _ ->
                collectFallbackCredentialAt(
                    needsPassword, 0, directory, deleteEncrypted, mutableListOf(), restored.size, total
                )
            }
            builder.setNegativeButton("Done") { _, _ -> showHome() }
        } else {
            builder.setPositiveButton("Done") { _, _ -> showHome() }
        }
        builder.show()
    }

    private fun collectFallbackCredentialAt(
        sources: List<BatchDecryptSource>,
        index: Int,
        directory: DocumentFile,
        defaultDeleteEncrypted: Boolean,
        collected: MutableList<BatchDecryptItem>,
        initiallyRestored: Int,
        originalBatchSize: Int
    ) {
        if (index >= sources.size) {
            if (collected.isEmpty()) {
                AlertDialog.Builder(this)
                    .setTitle("Batch decryption finished")
                    .setMessage(
                        "The master password restored " + initiallyRestored + " of " + originalBatchSize +
                            " video(s). No additional file passwords were entered."
                    )
                    .setPositiveButton("Done") { _, _ -> showHome() }
                    .show()
            } else {
                pendingBatchDecrypt = collected.toList()
                decryptBatchIntoFolder(directory, "Individual-password retry results")
            }
            return
        }
        val source = sources[index]
        showCredentialDialog(
            source.uri, source.title, source.info, true,
            onBatchCredential = { password, legacy, delete ->
                collected += BatchDecryptItem(source.uri, source.title, password, legacy, delete)
                collectFallbackCredentialAt(
                    sources, index + 1, directory, defaultDeleteEncrypted, collected,
                    initiallyRestored, originalBatchSize
                )
            },
            onBatchCancel = {
                collectFallbackCredentialAt(
                    sources, index + 1, directory, defaultDeleteEncrypted, collected,
                    initiallyRestored, originalBatchSize
                )
            },
            prefillSavedMaster = false,
            defaultDeleteEncrypted = defaultDeleteEncrypted
        )
    }

    private fun decryptBatchIntoFolder(directory: DocumentFile, resultTitle: String = "Batch decryption complete") {
        val entries = pendingBatchDecrypt
        if (entries.isEmpty()) { toast("No encrypted videos selected."); showHome(); return }
        showBusy("Preparing batch decryption…")
        worker.execute {
            val restored = mutableListOf<String>()
            val failures = mutableListOf<String>()
            val keptEncrypted = mutableListOf<String>()
            entries.forEachIndexed { index, entry ->
                mainHandler.post { updateBusyText("Decrypting " + (index + 1) + " of " + entries.size + "…") }
                var reader: PvidReader? = null
                var destination: DocumentFile? = null
                try {
                    val descriptor = contentResolver.openFileDescriptor(entry.uri, "r")
                        ?: throw IllegalStateException("Could not open encrypted source.")
                    val openedReader = PvidContainer.open(descriptor, entry.password, entry.legacySecond)
                    reader = openedReader
                    val outputName = safeFileName(openedReader.originalFileName ?: decryptOutputName(entry.title))
                    val createdDestination = createUniqueFile(directory, outputName, mimeForName(outputName))
                        ?: throw IllegalStateException("Could not create restored file " + outputName + ".")
                    destination = createdDestination
                    val output = contentResolver.openOutputStream(createdDestination.uri, "w")
                        ?: throw IllegalStateException("Could not write restored file " + outputName + ".")
                    var position = 0L
                    val buffer = ByteArray(PvidHeader.CHUNK_SIZE)
                    try {
                        output.use { out ->
                            while (position < openedReader.plaintextSize) {
                                val amount = minOf(buffer.size.toLong(), openedReader.plaintextSize - position).toInt()
                                val count = openedReader.readAt(position, buffer, 0, amount)
                                check(count == amount) { "Encrypted video ended unexpectedly." }
                                out.write(buffer, 0, count)
                                Arrays.fill(buffer, 0, count, 0.toByte())
                                position += count.toLong()
                            }
                            out.flush()
                        }
                    } finally { Arrays.fill(buffer, 0) }
                    check(position == openedReader.plaintextSize) { "Restored video size validation failed." }
                    val outputLength = createdDestination.length()
                    check(outputLength <= 0L || outputLength == openedReader.plaintextSize) {
                        "Restored video failed its size check."
                    }
                    val usedMaster = openedReader.credentialMode == PvidHeader.MODE_MASTER
                    openedReader.close()
                    reader = null
                    restored += createdDestination.name ?: outputName
                    if (entry.deleteEncrypted) {
                        val deleted = try { DocumentFile.fromSingleUri(this, entry.uri)?.delete() == true }
                            catch (_: Exception) { false }
                        if (!deleted) keptEncrypted += entry.title
                    }
                    if (usedMaster && !MasterPasswordStore.hasPassword(this)) {
                        try { MasterPasswordStore.save(this, entry.password) } catch (_: Exception) { }
                    }
                } catch (error: Exception) {
                    reader?.close()
                    try { destination?.delete() } catch (_: Exception) { }
                    failures += entry.title + ": " + (error.message ?: "Decryption failed")
                } finally {
                    wipe(entry.password)
                    wipe(entry.legacySecond)
                }
            }
            pendingBatchDecrypt = emptyList()
            mainHandler.post {
                dismissBusy()
                val message = "Restored " + restored.size + " of " + entries.size + " video(s)." +
                    (if (restored.isNotEmpty()) "\nRestored: " + restored.joinToString(", ") else "") +
                    (if (failures.isNotEmpty()) "\n\nFailed:\n" + failures.joinToString("\n") else "") +
                    (if (keptEncrypted.isNotEmpty()) "\n\nEncrypted originals Android kept:\n" + keptEncrypted.joinToString(", ") else "")
                AlertDialog.Builder(this).setTitle(resultTitle)
                    .setMessage(message).setPositiveButton("Done") { _, _ -> showHome() }.show()
            }
        }
    }

    private fun openForPlayback(uri: Uri, title: String, password: CharArray,
                                legacySecond: CharArray?, mode: Int) {
        showBusy("Unlocking encrypted file…")
        worker.execute {
            var reader: PvidReader? = null
            try {
                val descriptor = contentResolver.openFileDescriptor(uri, "r")
                    ?: throw IllegalStateException("Could not open encrypted file for random access.")
                val openedReader = PvidContainer.open(descriptor, password, legacySecond)
                reader = openedReader
                val originalName = safeFileName(openedReader.originalFileName ?: decryptOutputName(title))
                if (mode == PvidHeader.MODE_MASTER && !MasterPasswordStore.hasPassword(this)) {
                    try { MasterPasswordStore.save(this, password) } catch (_: Exception) { }
                }
                val category = DolphinFileCategory.fromEncryptedName(title)
                if (category == DolphinFileCategory.VIDEO || category == DolphinFileCategory.AUDIO) {
                    reader = null
                    mainHandler.post {
                        dismissBusy()
                        startPlayback(originalName, openedReader)
                    }
                } else {
                    val temporary = decryptReaderToCache(openedReader, originalName)
                    openedReader.close()
                    reader = null
                    mainHandler.post {
                        dismissBusy()
                        openTemporaryWithCompatibleApp(temporary, originalName)
                    }
                }
            } catch (error: Exception) {
                reader?.close()
                mainHandler.post {
                    dismissBusy()
                    showError("Unable to open file", error.message ?: "Wrong password, damaged file, or no compatible viewer.")
                }
            } finally { wipe(password); wipe(legacySecond) }
        }
    }

    private fun decryptReaderToCache(reader: PvidReader, originalName: String): File {
        val directory = File(cacheDir, "dolphin-open")
        if (!directory.exists() && !directory.mkdirs()) throw IllegalStateException("Could not prepare private viewing storage.")
        directory.listFiles()?.forEach { it.delete() }
        val destination = File(directory, safeFileName(originalName))
        val buffer = ByteArray(PvidHeader.CHUNK_SIZE)
        var position = 0L
        try {
            FileOutputStream(destination).use { output ->
                while (position < reader.plaintextSize) {
                    val amount = minOf(buffer.size.toLong(), reader.plaintextSize - position).toInt()
                    val count = reader.readAt(position, buffer, 0, amount)
                    check(count == amount) { "Decrypted file ended unexpectedly." }
                    output.write(buffer, 0, count)
                    Arrays.fill(buffer, 0, count, 0.toByte())
                    position += count.toLong()
                }
                output.fd.sync()
            }
        } catch (error: Exception) {
            destination.delete()
            throw error
        } finally { Arrays.fill(buffer, 0) }
        check(destination.length() == reader.plaintextSize) { "Temporary file verification failed." }
        return destination
    }

    private fun openTemporaryWithCompatibleApp(file: File, displayName: String) {
        try {
            val contentUri = FileProvider.getUriForFile(this, packageName + ".fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, mimeForName(displayName))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            externalOpenFile = file
            externalViewerLaunched = true
            startActivity(Intent.createChooser(intent, "Open with"))
        } catch (_: Exception) {
            externalOpenFile = null
            externalViewerLaunched = false
            file.delete()
            showError("No compatible app found", "Install an app that can open this file type, or use Decrypt to save a normal copy.")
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
        val category = DolphinFileCategory.fromEncryptedName(title)
        val directory = getSavedFolder(category.decryptedFolderKey)
        if (directory == null) chooseFolder(REQUEST_DECRYPT_FOLDER) else decryptIntoFolder(directory)
    }

    private fun decryptIntoSavedFolder() {
        val category = DolphinFileCategory.fromEncryptedName(pendingDecryptTitle)
        val directory = getSavedFolder(category.decryptedFolderKey)
        if (directory == null) {
            clearPendingDecryption()
            showError("Decrypted folder unavailable", "Choose a decrypted folder for this file type in Settings and try again.")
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
        showBusy("Decrypting file to the selected folder…")
        worker.execute {
            var reader: PvidReader? = null
            var destination: DocumentFile? = null
            try {
                val descriptor = contentResolver.openFileDescriptor(uri, "r")
                    ?: throw IllegalStateException("Could not open the encrypted file.")
                val openedReader = PvidContainer.open(descriptor, password, legacySecond)
                reader = openedReader
                val plainSize = openedReader.plaintextSize
                val usedMasterPassword = openedReader.credentialMode == PvidHeader.MODE_MASTER
                val outputName = safeFileName(openedReader.originalFileName ?: decryptOutputName(title))
                val createdDestination = createUniqueFile(directory, outputName, mimeForName(outputName))
                    ?: throw IllegalStateException("Could not create restored video " + outputName + ".")
                destination = createdDestination
                val output = contentResolver.openOutputStream(createdDestination.uri, "w")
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
                val restoredSize = createdDestination.length()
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
                    val message = "Decrypted file saved as " + (createdDestination.name ?: outputName) +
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
                try { destination?.delete() } catch (_: Exception) { }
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
            setTextColor(Color.rgb(59, 128, 150))
        }, 2)
        val modes = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val masterChoice = RadioButton(this).apply { text = "Saved master password"; setTextColor(Color.rgb(35, 63, 79)); id = View.generateViewId() }
        val individualChoice = RadioButton(this).apply { text = "New individual password"; setTextColor(Color.rgb(35, 63, 79)); id = View.generateViewId() }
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
            setBackgroundColor(Color.rgb(248, 252, 253))
        }
        top.addView(button("‹  Home").apply { setOnClickListener { closePlayer() } },
            LinearLayout.LayoutParams(-2, dp(46)))
        top.addView(TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(Color.rgb(35, 63, 79))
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
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(7), dp(8), dp(8))
            setBackgroundColor(Color.rgb(248, 252, 253))
        }
        val speedButton = button("1.0×")
        val aspectButton = button("Fit")
        val repeatButton = button("Repeat off")
        val fullButton = button("Full screen")
        controls.addView(speedButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(4) })
        controls.addView(aspectButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(4) })
        controls.addView(repeatButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(4) })
        controls.addView(fullButton, LinearLayout.LayoutParams(0, dp(48), 1f))
        root.addView(controls, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        try {
            val exo = ExoPlayer.Builder(this).build()
            player = exo
            view.player = exo
            val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
            var speedIndex = 2
            speedButton.setOnClickListener {
                speedIndex = (speedIndex + 1) % speeds.size
                val speed = speeds[speedIndex]
                exo.setPlaybackSpeed(speed)
                speedButton.text = speed.toString() + "×"
            }
            val resizeModes = listOf(
                AspectRatioFrameLayout.RESIZE_MODE_FIT to "Fit",
                AspectRatioFrameLayout.RESIZE_MODE_FILL to "Fill",
                AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Zoom"
            )
            var resizeIndex = 0
            aspectButton.setOnClickListener {
                resizeIndex = (resizeIndex + 1) % resizeModes.size
                view.resizeMode = resizeModes[resizeIndex].first
                aspectButton.text = resizeModes[resizeIndex].second
            }
            var repeating = false
            repeatButton.setOnClickListener {
                repeating = !repeating
                exo.repeatMode = if (repeating) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                repeatButton.text = if (repeating) "Repeat on" else "Repeat off"
            }
            var immersive = false
            fullButton.setOnClickListener {
                immersive = !immersive
                window.decorView.systemUiVisibility = if (immersive) {
                    View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                } else 0
                fullButton.text = if (immersive) "Exit full" else "Full screen"
                if (!immersive) window.decorView.systemUiVisibility =
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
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
        window.decorView.systemUiVisibility = 0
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
        val extensions = listOf(".pvid", ".div", ".gmi", ".dua", ".cod", ".hto")
        val trimmed = extensions.firstOrNull { encryptedName.endsWith(it, ignoreCase = true) }
            ?.let { encryptedName.dropLast(it.length) } ?: encryptedName
        return safeFileName(trimmed).ifBlank { "decrypted-file.bin" }
    }

    private fun mimeForName(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
    }

    private fun expectedEncryptedLength(plainSize: Long): Long {
        val chunks = ((plainSize - 1L) / PvidHeader.CHUNK_SIZE) + 1L
        return Math.addExact(PvidHeader.CURRENT_HEADER_SIZE.toLong(),
            Math.addExact(plainSize, Math.multiplyExact(chunks, PvidHeader.GCM_TAG_BYTES.toLong())))
    }

    private fun showBusy(message: String) {
        dismissBusy()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(20))
            addView(ProgressBar(this@MainActivity), LinearLayout.LayoutParams(dp(34), dp(34)))
            busyText = TextView(this@MainActivity).apply {
                text = message
                textSize = 15f
                setTextColor(Color.rgb(35, 63, 79))
                setPadding(dp(16), 0, 0, 0)
            }
            addView(busyText, LinearLayout.LayoutParams(0, -2, 1f))
        }
        busyDialog = AlertDialog.Builder(this).setView(panel).setCancelable(false).create().also { it.show() }
    }

    private fun dismissBusy() {
        busyDialog?.dismiss()
        busyDialog = null
        busyText = null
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
