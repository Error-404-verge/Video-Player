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
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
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
import app.videoplayer.vault.crypto.PvidPasswordManager
import app.videoplayer.vault.crypto.PvidReader
import java.io.FileOutputStream
import java.util.Arrays
import java.util.concurrent.Executors

/**
 * Portable-file workflow. The app keeps no local vault key or permanent video copy.
 * Each .pvid file is independently unlocked by its portable master password.
 */
class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var busyDialog: AlertDialog? = null
    private var player: ExoPlayer? = null
    private var playerReader: PvidReader? = null

    private var sourceUri: Uri? = null
    private var sourceName: String = "video"
    private var sourceSize: Long = 0L
    private var pendingMaster: CharArray? = null
    private var pendingIndividual: CharArray? = null

    private companion object {
        const val REQUEST_SOURCE = 101
        const val REQUEST_DESTINATION = 102
        const val REQUEST_OPEN_PVID = 103
        const val REQUEST_CHANGE_PVID = 104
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
        clearPendingCredentials()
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
        val heading = TextView(this).apply {
            text = title
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }
        root.addView(heading, LinearLayout.LayoutParams(-1, -2))
        val sub = TextView(this).apply {
            text = subtitle
            textSize = 14f
            setTextColor(Color.rgb(184, 174, 205))
            setPadding(0, dp(8), 0, dp(22))
        }
        root.addView(sub, LinearLayout.LayoutParams(-1, -2))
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
        parent.addView( view, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(bottom) } )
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
            background = rounded(if (primary) Color.rgb(125, 91, 194) else Color.rgb(54, 47, 72), 15)
            minHeight = dp(54)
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
            "Encrypt downloaded videos into portable files. Your files stay in the storage location you choose."
        )
        add(screen.body, button("Encrypt a video", true).apply {
            setOnClickListener { chooseSourceVideo() }
        })
        add(screen.body, button("Open encrypted video", false).apply {
            setOnClickListener { chooseProtectedFile(false) }
        })
        add(screen.body, button("Change file passwords", false).apply {
            setOnClickListener { chooseProtectedFile(true) }
        })
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(35, 30, 49), 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        add(info, label("PORTABLE BY DESIGN", 13f).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(202, 181, 241))
        }, 5)
        add(info, label(
            "Each .pvid file contains its own encrypted video and password envelope. Copy it to another Android phone, install this app, choose the file and enter the same master password. No sign-in, first-phone key, or app-data transfer is needed.",
            14f
        ).apply { setTextColor(Color.rgb(193, 184, 210)) }, 0)
        add(screen.body, info, 16)
        add(screen.body, label(
            "When encrypting, Android will ask you to choose a destination folder. Select Internal storage or your SD card in the system folder picker. The original video is never changed or deleted.",
            13f
        ).apply { setTextColor(Color.rgb(155, 147, 174)) }, 0)
        setContentView(screen.root)
    }

    private fun chooseSourceVideo() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQUEST_SOURCE)
    }

    private fun chooseProtectedFile(changePassword: Boolean) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, if (changePassword) REQUEST_CHANGE_PVID else REQUEST_OPEN_PVID)
    }

    @Deprecated("Uses Storage Access Framework callbacks for broad Android compatibility.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK) {
            if (requestCode == REQUEST_DESTINATION) clearPendingCredentials()
            return
        }
        val uri = data?.data ?: return
        when (requestCode) {
            REQUEST_SOURCE -> {
                keepPermission(data)
                val name = queryDisplayName(uri) ?: "video"
                val size = querySize(uri)
                if (size == null || size <= 0L) {
                    toast("Unable to read the selected video's size. Choose a local file from Downloads or Files.")
                    return
                }
                sourceUri = uri
                sourceName = name
                sourceSize = size
                showEncryptDialog(uri, name, size)
            }
            REQUEST_DESTINATION -> {
                keepPermission(data)
                encryptToFolder(uri)
            }
            REQUEST_OPEN_PVID -> {
                keepPermission(data)
                inspectProtectedFile(uri, false)
            }
            REQUEST_CHANGE_PVID -> {
                keepPermission(data)
                inspectProtectedFile(uri, true)
            }
        }
    }

    private fun keepPermission(data: Intent) {
        val uri = data.data ?: return
        val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        if ((data.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0 && flags != 0) {
            try { contentResolver.takePersistableUriPermission(uri, flags) } catch (_: Exception) { }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        var cursor: Cursor? = null
        return try {
            cursor = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (cursor != null && cursor.moveToFirst()) {
                cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
            } else null
        } catch (_: Exception) {
            null
        } finally {
            cursor?.close()
        }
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
        } finally {
            cursor?.close()
        }
        return try {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length.takeIf { length -> length > 0L } }
        } catch (_: Exception) { null }
    }

    private fun showEncryptDialog(uri: Uri, title: String, size: Long) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        add(panel, label("Source: $title", 14f), 4)
        add(panel, label(formatBytes(size) + " · Original file will remain untouched", 12f).apply {
            setTextColor(Color.rgb(170, 162, 190))
        }, 8)
        add(panel, label("PORTABLE MASTER PASSWORD", 12f).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(202, 181, 241))
        }, 2)
        val master = field("At least 8 characters", true)
        val masterConfirm = field("Confirm master password", true)
        add(panel, master, 3)
        add(panel, masterConfirm, 10)
        val separate = CheckBox(this).apply {
            text = "Also require a separate password for this video"
            setTextColor(Color.WHITE)
        }
        add(panel, separate, 4)
        val videoPassword = field("Separate video password (8+ characters)", true)
        val videoConfirm = field("Confirm video password", true)
        videoPassword.visibility = View.GONE
        videoConfirm.visibility = View.GONE
        separate.setOnCheckedChangeListener { _, checked ->
            videoPassword.visibility = if (checked) View.VISIBLE else View.GONE
            videoConfirm.visibility = if (checked) View.VISIBLE else View.GONE
        }
        add(panel, videoPassword, 3)
        add(panel, videoConfirm, 0)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Protect video")
            .setView(panel)
            .setNegativeButton("Cancel") { _, _ -> clearPendingCredentials() }
            .setPositiveButton("Choose storage", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val masterValue = master.text.toString().toCharArray()
                val masterCheck = masterConfirm.text.toString().toCharArray()
                val videoValue = if (separate.isChecked) videoPassword.text.toString().toCharArray() else null
                val videoCheck = if (separate.isChecked) videoConfirm.text.toString().toCharArray() else null
                if (masterValue.size < 8 || !masterValue.contentEquals(masterCheck)) {
                    wipe(masterValue); wipe(masterCheck); wipe(videoValue); wipe(videoCheck)
                    toast("Enter matching master passwords with at least 8 characters.")
                    return@setOnClickListener
                }
                if (separate.isChecked && (videoValue!!.size < 8 || !videoValue.contentEquals(videoCheck))) {
                    wipe(masterValue); wipe(masterCheck); wipe(videoValue); wipe(videoCheck)
                    toast("Enter matching separate video passwords with at least 8 characters.")
                    return@setOnClickListener
                }
                wipe(masterCheck); wipe(videoCheck)
                clearPendingCredentials()
                pendingMaster = masterValue
                pendingIndividual = videoValue
                master.text?.clear(); masterConfirm.text?.clear()
                videoPassword.text?.clear(); videoConfirm.text?.clear()
                dialog.dismiss()
                chooseDestinationFolder()
            }
        }
        dialog.show()
    }

    private fun chooseDestinationFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, REQUEST_DESTINATION)
        } catch (_: Exception) {
            clearPendingCredentials()
            toast("Android could not open the storage folder picker.")
        }
    }

    private fun encryptToFolder(treeUri: Uri) {
        val source = sourceUri ?: run { clearPendingCredentials(); return }
        val master = pendingMaster?.copyOf() ?: run { toast("Enter the master password again."); return }
        val individual = pendingIndividual?.copyOf()
        val title = sourceName
        val size = sourceSize
        val directory = DocumentFile.fromTreeUri(this, treeUri)
        if (directory == null || !directory.isDirectory || !directory.canWrite()) {
            wipe(master); wipe(individual)
            clearPendingCredentials()
            toast("The selected folder is not writable.")
            return
        }
        val base = title.substringAfterLast('/').substringBeforeLast('.', title).ifBlank { "video" }
        val fileName = base.take(150) + ".pvid"
        val destination = directory.createFile("application/octet-stream", fileName)
        if (destination == null) {
            wipe(master); wipe(individual)
            clearPendingCredentials()
            toast("Could not create the encrypted file in that folder.")
            return
        }
        showBusy("Encrypting video directly to selected storage…")
        worker.execute {
            try {
                val input = contentResolver.openInputStream(source)
                    ?: throw IllegalStateException("Android could not open the source video.")
                val output = contentResolver.openOutputStream(destination.uri, "w")
                    ?: throw IllegalStateException("Android could not write to the selected folder.")
                input.use { sourceStream ->
                    output.use { destinationStream ->
                        PvidContainer.encryptStream(sourceStream, size, destinationStream, master, individual)
                    }
                }
                val masterForOpen = master.copyOf()
                val individualForOpen = individual?.copyOf()
                mainHandler.post {
                    dismissBusy()
                    clearPendingCredentials()
                    sourceUri = null
                    AlertDialog.Builder(this)
                        .setTitle("Video protected")
                        .setMessage(
                            "Saved as $fileName\n\nThe .pvid file is now in the folder you selected. Copy that file to another device to use it there."
                        )
                        .setNegativeButton("Done") { _, _ ->
                            wipe(masterForOpen); wipe(individualForOpen)
                            showHome()
                        }
                        .setPositiveButton("Play now") { _, _ ->
                            openEncryptedFile(destination.uri, base, masterForOpen, individualForOpen)
                        }
                        .setOnCancelListener {
                            wipe(masterForOpen); wipe(individualForOpen)
                            showHome()
                        }
                        .show()
                }
            } catch (error: Exception) {
                destination.delete()
                mainHandler.post {
                    dismissBusy()
                    clearPendingCredentials()
                    showError("Encryption failed", error.message ?: "Could not save the encrypted video.")
                }
            } finally {
                wipe(master); wipe(individual)
            }
        }
    }

    private fun inspectProtectedFile(uri: Uri, changePassword: Boolean) {
        showBusy("Reading encrypted file…")
        worker.execute {
            try {
                val input = contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Android could not open this file.")
                val info = input.use { PvidContainer.inspect(it) }
                val title = (queryDisplayName(uri) ?: "Protected video").removeSuffix(".pvid")
                mainHandler.post {
                    dismissBusy()
                    if (changePassword) showPasswordChangeDialog(uri, title, info)
                    else showUnlockDialog(uri, title, info)
                }
            } catch (error: Exception) {
                mainHandler.post {
                    dismissBusy()
                    showError("Not a supported encrypted video", error.message ?: "Choose a .pvid v2 file.")
                }
            }
        }
    }

    private fun showUnlockDialog(uri: Uri, title: String, info: PvidFileInfo) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val master = field("Portable master password", true)
        add(panel, label("Enter the same master password used when this file was encrypted.", 13f), 5)
        add(panel, master, 8)
        val individual = if (info.hasIndividualPassword) field("Separate video password", true) else null
        individual?.let { add(panel, it, 0) }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Unlock $title")
            .setView(panel)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Play", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val masterValue = master.text.toString().toCharArray()
                val videoValue = individual?.text?.toString()?.toCharArray()
                if (masterValue.size < 8 || (info.hasIndividualPassword && (videoValue == null || videoValue.isEmpty()))) {
                    wipe(masterValue); wipe(videoValue)
                    toast("Enter the required passwords.")
                    return@setOnClickListener
                }
                master.text?.clear(); individual?.text?.clear()
                dialog.dismiss()
                openEncryptedFile(uri, title, masterValue, videoValue)
            }
        }
        dialog.show()
    }

    private fun openEncryptedFile(
        uri: Uri,
        title: String,
        masterPassword: CharArray,
        individualPassword: CharArray?
    ) {
        showBusy("Unlocking encrypted video…")
        worker.execute {
            var reader: PvidReader? = null
            try {
                val descriptor = contentResolver.openFileDescriptor(uri, "r")
                    ?: throw IllegalStateException("Could not open the selected encrypted file for random access.")
                reader = PvidContainer.open(descriptor, masterPassword, individualPassword)
                val opened = reader ?: throw IllegalStateException("Video reader could not be created.")
                reader = null
                mainHandler.post {
                    dismissBusy()
                    startPlayback(title, opened)
                }
            } catch (error: Exception) {
                reader?.close()
                mainHandler.post {
                    dismissBusy()
                    showError("Unable to unlock video", error.message ?: "Wrong password or damaged file.")
                }
            } finally {
                wipe(masterPassword); wipe(individualPassword)
            }
        }
    }

    private fun showPasswordChangeDialog(uri: Uri, title: String, info: PvidFileInfo) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        add(panel, label("CURRENT PASSWORDS", 12f).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(202, 181, 241))
        }, 2)
        val oldMaster = field("Current master password", true)
        val oldVideo = if (info.hasIndividualPassword) field("Current separate video password", true) else null
        add(panel, oldMaster, 4)
        oldVideo?.let { add(panel, it, 10) }
        add(panel, label("WHAT DO YOU WANT TO CHANGE?", 12f).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(202, 181, 241))
        }, 3)
        val changeMaster = CheckBox(this).apply {
            text = "Change master password"
            setTextColor(Color.WHITE)
        }
        val changeVideo = CheckBox(this).apply {
            text = if (info.hasIndividualPassword) "Change or remove separate password" else "Add separate video password"
            setTextColor(Color.WHITE)
        }
        add(panel, changeMaster, 2)
        add(panel, changeVideo, 6)
        val newMaster = field("New master password (8+ characters)", true)
        val confirmMaster = field("Confirm new master password", true)
        val newVideo = field("New separate video password (8+ characters)", true)
        val confirmVideo = field("Confirm new video password", true)
        val removeVideo = CheckBox(this).apply {
            text = "Remove separate password"
            setTextColor(Color.WHITE)
            visibility = if (info.hasIndividualPassword) View.GONE else View.GONE
        }
        listOf(newMaster, confirmMaster, newVideo, confirmVideo, removeVideo).forEach { it.visibility = View.GONE }
        add(panel, newMaster, 2); add(panel, confirmMaster, 6)
        add(panel, newVideo, 2); add(panel, confirmVideo, 2); add(panel, removeVideo, 0)
        fun refresh() {
            newMaster.visibility = if (changeMaster.isChecked) View.VISIBLE else View.GONE
            confirmMaster.visibility = if (changeMaster.isChecked) View.VISIBLE else View.GONE
            val videoVisible = changeVideo.isChecked && !removeVideo.isChecked
            newVideo.visibility = if (videoVisible) View.VISIBLE else View.GONE
            confirmVideo.visibility = if (videoVisible) View.VISIBLE else View.GONE
            removeVideo.visibility = if (changeVideo.isChecked && info.hasIndividualPassword) View.VISIBLE else View.GONE
        }
        changeMaster.setOnCheckedChangeListener { _, _ -> refresh() }
        changeVideo.setOnCheckedChangeListener { _, _ -> refresh() }
        removeVideo.setOnCheckedChangeListener { _, _ -> refresh() }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Change passwords · $title")
            .setView(panel)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Update file", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (!changeMaster.isChecked && !changeVideo.isChecked) {
                    toast("Select at least one password change.")
                    return@setOnClickListener
                }
                val oldMasterValue = oldMaster.text.toString().toCharArray()
                val oldVideoValue = oldVideo?.text?.toString()?.toCharArray()
                val newMasterValue = if (changeMaster.isChecked) newMaster.text.toString().toCharArray()
                    else oldMasterValue.copyOf()
                val newVideoValue: CharArray? = when {
                    changeVideo.isChecked && removeVideo.isChecked -> null
                    changeVideo.isChecked -> newVideo.text.toString().toCharArray()
                    else -> oldVideoValue?.copyOf()
                }
                val masterOk = oldMasterValue.size >= 8 &&
                    (!changeMaster.isChecked || (newMasterValue.size >= 8 &&
                        newMasterValue.contentEquals(confirmMaster.text.toString().toCharArray())))
                val videoOk = !changeVideo.isChecked || removeVideo.isChecked ||
                    (newVideoValue != null && newVideoValue.size >= 8 &&
                        newVideoValue.contentEquals(confirmVideo.text.toString().toCharArray()))
                if (!masterOk || !videoOk || (info.hasIndividualPassword && (oldVideoValue == null || oldVideoValue.isEmpty()))) {
                    wipe(oldMasterValue); wipe(oldVideoValue); wipe(newMasterValue); wipe(newVideoValue)
                    toast("Check the current passwords and confirm all new passwords.")
                    return@setOnClickListener
                }
                oldMaster.text?.clear(); oldVideo?.text?.clear()
                newMaster.text?.clear(); confirmMaster.text?.clear()
                newVideo.text?.clear(); confirmVideo.text?.clear()
                dialog.dismiss()
                applyPasswordChange(uri, oldMasterValue, oldVideoValue, newMasterValue, newVideoValue)
            }
        }
        dialog.show()
    }

    private fun applyPasswordChange(
        uri: Uri,
        oldMaster: CharArray,
        oldVideo: CharArray?,
        newMaster: CharArray,
        newVideo: CharArray?
    ) {
        showBusy("Updating password envelope…")
        worker.execute {
            var reader: PvidReader? = null
            try {
                val readDescriptor = contentResolver.openFileDescriptor(uri, "r")
                    ?: throw IllegalStateException("Could not open encrypted file.")
                reader = PvidContainer.open(readDescriptor, oldMaster, oldVideo)
                val writeDescriptor = contentResolver.openFileDescriptor(uri, "rw")
                    ?: throw IllegalStateException("This storage provider does not allow password changes.")
                FileOutputStream(writeDescriptor.fileDescriptor).use { output ->
                    PvidPasswordManager.changePasswords(reader ?: throw IllegalStateException("Video reader is not open."), output.channel, newMaster, newVideo)
                    writeDescriptor.fileDescriptor.sync()
                }
                reader?.close()
                reader = null
                mainHandler.post {
                    dismissBusy()
                    AlertDialog.Builder(this)
                        .setTitle("Passwords updated")
                        .setMessage("Only this .pvid file was changed. Any duplicate copies elsewhere still use their previous password.")
                        .setPositiveButton("OK") { _, _ -> showHome() }
                        .show()
                }
            } catch (error: Exception) {
                reader?.close()
                mainHandler.post {
                    dismissBusy()
                    showError("Password was not changed", error.message ?: "Check the current passwords and storage permissions.")
                }
            } finally {
                wipe(oldMaster); wipe(oldVideo); wipe(newMaster); wipe(newVideo)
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
        top.addView(button("‹  Home").apply {
            setOnClickListener { closePlayer() }
        }, LinearLayout.LayoutParams(-2, dp(46)))
        val name = TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(12), 0, 0, 0)
        }
        top.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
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

    private fun clearPendingCredentials() {
        wipe(pendingMaster); wipe(pendingIndividual)
        pendingMaster = null
        pendingIndividual = null
    }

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
