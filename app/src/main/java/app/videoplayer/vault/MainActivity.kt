package app.videoplayer.vault

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.database.Cursor
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.videoplayer.vault.crypto.PvidContainer
import app.videoplayer.vault.crypto.PvidPasswordManager
import app.videoplayer.vault.crypto.PvidReader
import app.videoplayer.vault.crypto.VaultKeyStore
import java.io.File
import java.text.DateFormat
import java.util.Arrays
import java.util.Date
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val libraryStore by lazy { VaultLibraryStore(this) }
    private val vaultDirectory by lazy { File(filesDir, "videos") }
    private val keyFile by lazy { File(File(noBackupFilesDir, "vault"), "master.pvkey") }

    private var vaultRootKey: ByteArray? = null
    private val videos = mutableListOf<VaultVideo>()
    private var player: ExoPlayer? = null
    private var playerReader: PvidReader? = null
    private var busyDialog: AlertDialog? = null
    private var pendingImportUri: Uri? = null

    private data class Screen(val root: LinearLayout, val body: LinearLayout)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        window.statusBarColor = Color.rgb(18, 15, 29)
        window.navigationBarColor = Color.rgb(18, 15, 29)
        showVaultGate()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun createScreen(title: String, subtitle: String): Screen {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(24), dp(22), dp(12))
            setBackgroundColor(Color.rgb(18, 15, 29))
        }
        val heading = TextView(this).apply {
            text = title
            textSize = 27f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }
        root.addView(heading, LinearLayout.LayoutParams(-1, -2))
        val sub = TextView(this).apply {
            text = subtitle
            textSize = 14f
            setTextColor(Color.rgb(184, 174, 205))
            setPadding(0, dp(7), 0, dp(18))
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
        parent.addView(
            view,
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(bottom) }
        )
    }

    private fun label(value: String, size: Float = 15f): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(Color.rgb(236, 232, 245))
            setPadding(dp(2), dp(4), dp(2), dp(4))
        }

    private fun field(hint: String, password: Boolean = false): EditText =
        EditText(this).apply {
            this.hint = hint
            textSize = 16f
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(150, 143, 166))
            inputType = if (password) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT
            }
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
                if (primary) Color.rgb(125, 91, 194) else Color.rgb(54, 47, 72),
                15
            )
            minHeight = dp(48)
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }

    private fun rounded(color: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private fun showVaultGate(message: String? = null) {
        releasePlayback()
        val exists = keyFile.isFile
        val screen = createScreen(
            if (exists) "Welcome back" else "Create your private vault",
            if (exists) "Unlock your encrypted video library." else
                "Set a master password. Your videos and library index stay encrypted on this device."
        )
        add(screen.body, label("MASTER PASSWORD"))
        val master = field("At least 8 characters", true)
        add(screen.body, master)
        var confirm: EditText? = null
        if (!exists) {
            confirm = field("Confirm master password", true)
            add(screen.body, confirm)
        }
        message?.let {
            add(screen.body, label(it).apply { setTextColor(Color.rgb(255, 164, 164)) })
        }
        add(
            screen.body,
            button(if (exists) "Unlock vault" else "Create vault", true).apply {
                setOnClickListener {
                    val password = master.text.toString().toCharArray()
                    val confirmation = confirm?.text?.toString()?.toCharArray()
                    if (password.size < 8) {
                        toast("Use at least 8 characters for the master password.")
                        return@setOnClickListener
                    }
                    if (!exists && !password.contentEquals(confirmation)) {
                        Arrays.fill(password, '\u0000')
                        confirmation?.let { Arrays.fill(it, '\u0000') }
                        toast("The passwords do not match.")
                        return@setOnClickListener
                    }
                    master.text?.clear()
                    confirm?.text?.clear()
                    unlockOrCreate(password, !exists)
                }
            }
        )
        add(
            screen.body,
            label("Your master password is not stored in readable form. There is no password reset backdoor.", 13f)
                .apply { setTextColor(Color.rgb(169, 160, 190)) }
        )
        setContentView(screen.root)
    }

    private fun unlockOrCreate(password: CharArray, create: Boolean) {
        showBusy(if (create) "Creating encrypted vault…" else "Unlocking vault…")
        worker.execute {
            var key: ByteArray? = null
            try {
                key = if (create) VaultKeyStore.create(keyFile, password)
                else VaultKeyStore.unlock(keyFile, password)
                val loaded = libraryStore.load(key)
                val finalKey = key
                key = null
                mainHandler.post {
                    dismissBusy()
                    vaultRootKey?.let { Arrays.fill(it, 0) }
                    vaultRootKey = finalKey
                    videos.clear()
                    videos.addAll(loaded)
                    showLibrary()
                }
            } catch (error: Exception) {
                key?.let { Arrays.fill(it, 0) }
                mainHandler.post {
                    dismissBusy()
                    showVaultGate(error.message ?: "Unable to open the vault.")
                }
            } finally {
                Arrays.fill(password, '\u0000')
            }
        }
    }

    private fun showLibrary() {
        if (vaultRootKey == null) {
            showVaultGate()
            return
        }
        val screen = createScreen("Private Video Vault", "Your downloaded videos, protected at rest.")
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val importButton = button("+ Import video", true)
        importButton.layoutParams = LinearLayout.LayoutParams(0, dp(50), 1f).apply {
            marginEnd = dp(6)
        }
        importButton.setOnClickListener { chooseVideo() }
        val settingsButton = button("Settings")
        settingsButton.layoutParams = LinearLayout.LayoutParams(0, dp(50), 1f).apply {
            marginStart = dp(6)
        }
        settingsButton.setOnClickListener { showSettings() }
        actions.addView(importButton)
        actions.addView(settingsButton)
        add(screen.body, actions)
        add(
            screen.body,
            button("Lock vault", false).apply {
                setOnClickListener { lockVault() }
            }
        )

        if (videos.isEmpty()) {
            val empty = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = rounded(Color.rgb(35, 30, 49), 20)
                setPadding(dp(22), dp(28), dp(22), dp(28))
            }
            add(empty, label("Your vault is empty", 20f).apply {
                gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD
            }, 8)
            add(empty, label("Import a downloaded video. It will be encrypted into a .pvid file before it enters your library.", 14f).apply {
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(181, 172, 201))
            }, 0)
            add(screen.body, empty, 8)
        } else {
            add(screen.body, label("YOUR VIDEOS  ·  " + videos.size, 13f).apply {
                setTextColor(Color.rgb(190, 177, 219))
                typeface = Typeface.DEFAULT_BOLD
            })
            videos.forEach { video -> add(screen.body, videoCard(video), 12) }
        }
        add(
            screen.body,
            label("Protected files use authenticated encryption. Playback decrypts requested chunks in memory; no unencrypted playback copy is created.", 12f)
                .apply { setTextColor(Color.rgb(151, 144, 170)) },
            0
        )
        setContentView(screen.root)
    }

    private fun videoCard(video: VaultVideo): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(35, 30, 49), 18)
            setPadding(dp(16), dp(14), dp(16), dp(12))
        }
        add(card, label(video.title, 17f).apply {
            typeface = Typeface.DEFAULT_BOLD
        }, 3)
        val status = if (video.hasIndividualPassword) "Separate video password required" else "Master password protected"
        add(card, label(formatBytes(video.size) + "  ·  " + status, 12f).apply {
            setTextColor(Color.rgb(176, 166, 198))
        }, 10)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun rowButton(text: String, action: () -> Unit) {
            val control = button(text)
            control.layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                marginEnd = dp(4)
                marginStart = dp(4)
            }
            control.setOnClickListener { action() }
            row.addView(control)
        }
        rowButton("Play") { requestPlayback(video) }
        rowButton("Password") { changeVideoPassword(video) }
        rowButton("Delete") { confirmDelete(video) }
        card.addView(row)
        return card
    }

    private fun chooseVideo() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, REQUEST_PICK_VIDEO)
        } catch (_: Exception) {
            toast("No file picker is available.")
        }
    }

    @Deprecated("Uses the Storage Access Framework result callback for broad Android compatibility.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_PICK_VIDEO && resultCode == Activity.RESULT_OK) {
            val uri = data?.data ?: return
            pendingImportUri = uri
            val title = queryDisplayName(uri) ?: "Private video"
            val size = querySize(uri)
            if (size == null || size <= 0L) {
                toast("This file provider did not report the video size. Choose the downloaded file from Downloads or Files.")
                return
            }
            showImportDialog(uri, title, size)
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
            // Fall through to the asset descriptor length.
        } finally {
            cursor?.close()
        }
        return try {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                descriptor.length.takeIf { it > 0L }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun showImportDialog(uri: Uri, title: String, size: Long) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(10), dp(22), dp(4))
        }
        add(panel, label("Source: " + title, 14f))
        add(panel, label(formatBytes(size) + " · Will be encrypted before saving", 12f).apply {
            setTextColor(Color.rgb(170, 162, 190))
        })
        val separate = CheckBox(this).apply {
            text = "Require a separate password for this video"
            setTextColor(Color.WHITE)
            isChecked = false
        }
        add(panel, separate)
        val password = field("Video password (8+ characters)", true)
        val confirmation = field("Confirm video password", true)
        password.visibility = View.GONE
        confirmation.visibility = View.GONE
        separate.setOnCheckedChangeListener { _, checked ->
            password.visibility = if (checked) View.VISIBLE else View.GONE
            confirmation.visibility = if (checked) View.VISIBLE else View.GONE
        }
        add(panel, password)
        add(panel, confirmation)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Add to private vault")
            .setView(panel)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Encrypt video", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val individual = if (separate.isChecked) password.text.toString().toCharArray() else null
                val verify = if (separate.isChecked) confirmation.text.toString().toCharArray() else null
                if (separate.isChecked && (individual!!.size < 8 || !individual.contentEquals(verify))) {
                    individual?.let { Arrays.fill(it, '\u0000') }
                    verify?.let { Arrays.fill(it, '\u0000') }
                    toast("Enter matching video passwords with at least 8 characters.")
                    return@setOnClickListener
                }
                password.text?.clear()
                confirmation.text?.clear()
                dialog.dismiss()
                importVideo(uri, title, size, individual)
            }
        }
        dialog.show()
    }

    private fun importVideo(uri: Uri, title: String, size: Long, individualPassword: CharArray?) {
        val rootKey = vaultRootKey?.copyOf() ?: return
        val id = UUID.randomUUID().toString().replace("-", "")
        val safeTitle = title.substringAfterLast('/').take(180).ifBlank { "Private video" }
        val destination = File(vaultDirectory, id + ".pvid")
        showBusy("Encrypting " + safeTitle + "…")
        worker.execute {
            try {
                check(vaultDirectory.exists() || vaultDirectory.mkdirs()) { "Unable to create private video storage." }
                val source = contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Android could not open this video.")
                source.use {
                    PvidContainer.encryptStream(it, size, destination, rootKey, individualPassword)
                }
                val item = VaultVideo(id, safeTitle, size, System.currentTimeMillis(), individualPassword != null)
                val next = videos.toList() + item
                libraryStore.save(rootKey, next)
                mainHandler.post {
                    dismissBusy()
                    videos.clear()
                    videos.addAll(next)
                    showLibrary()
                    toast("Video encrypted and added to your vault.")
                }
            } catch (error: Exception) {
                destination.delete()
                mainHandler.post {
                    dismissBusy()
                    showError("Import failed", error.message ?: "Unable to encrypt this video.")
                }
            } finally {
                Arrays.fill(rootKey, 0)
                individualPassword?.let { Arrays.fill(it, '\u0000') }
            }
        }
    }

    private fun requestPlayback(video: VaultVideo) {
        if (video.hasIndividualPassword) {
            val password = field("Separate video password", true)
            val dialog = AlertDialog.Builder(this)
                .setTitle("Unlock video")
                .setView(password)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Play", null)
                .create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val value = password.text.toString().toCharArray()
                    if (value.isEmpty()) {
                        toast("Enter this video's password.")
                        return@setOnClickListener
                    }
                    password.text?.clear()
                    dialog.dismiss()
                    openEncryptedVideo(video, value)
                }
            }
            dialog.show()
        } else {
            openEncryptedVideo(video, null)
        }
    }

    private fun openEncryptedVideo(video: VaultVideo, individualPassword: CharArray?) {
        val rootKey = vaultRootKey?.copyOf() ?: return
        showBusy("Unlocking video…")
        worker.execute {
            var reader: PvidReader? = null
            try {
                reader = PvidContainer.open(File(vaultDirectory, video.id + ".pvid"), rootKey, individualPassword)
                val openedReader = reader
                reader = null
                mainHandler.post {
                    dismissBusy()
                    startPlayback(video, openedReader)
                }
            } catch (error: Exception) {
                reader?.close()
                mainHandler.post {
                    dismissBusy()
                    showError("Unable to play video", error.message ?: "Incorrect password or damaged file.")
                }
            } finally {
                Arrays.fill(rootKey, 0)
                individualPassword?.let { Arrays.fill(it, '\u0000') }
            }
        }
    }

    private fun startPlayback(video: VaultVideo, reader: PvidReader) {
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
        val close = button("‹  Library")
        close.setOnClickListener { closePlayer() }
        top.addView(close, LinearLayout.LayoutParams(-2, dp(46)))
        val name = TextView(this).apply {
            text = video.title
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
            val mediaItem = MediaItem.fromUri(Uri.parse("pvid://" + video.id))
            val source = ProgressiveMediaSource.Factory(PvidDataSourceFactory(reader))
                .createMediaSource(mediaItem)
            exo.setMediaSource(source)
            exo.prepare()
            exo.playWhenReady = true
        } catch (error: Exception) {
            releasePlayback()
            showLibrary()
            showError("Player error", error.message ?: "Unable to start playback.")
        }
    }

    private fun closePlayer() {
        releasePlayback()
        showLibrary()
    }

    private fun releasePlayback() {
        player?.release()
        player = null
        playerReader?.close()
        playerReader = null
    }

    private fun changeVideoPassword(video: VaultVideo) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val current = field("Current video password", true)
        current.visibility = if (video.hasIndividualPassword) View.VISIBLE else View.GONE
        val next = field("New video password (8+ characters)", true)
        val confirm = field("Confirm new password", true)
        val remove = CheckBox(this).apply {
            text = "Remove separate password"
            setTextColor(Color.WHITE)
            visibility = if (video.hasIndividualPassword) View.VISIBLE else View.GONE
        }
        remove.setOnCheckedChangeListener { _, checked ->
            next.visibility = if (checked) View.GONE else View.VISIBLE
            confirm.visibility = if (checked) View.GONE else View.VISIBLE
        }
        add(panel, current)
        add(panel, next)
        add(panel, confirm)
        add(panel, remove, 0)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Change video password")
            .setView(panel)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val oldValue = if (video.hasIndividualPassword) current.text.toString().toCharArray() else null
                val newValue = if (remove.isChecked) null else next.text.toString().toCharArray()
                val confirmValue = if (remove.isChecked) null else confirm.text.toString().toCharArray()
                if (!remove.isChecked && (newValue!!.size < 8 || !newValue.contentEquals(confirmValue))) {
                    newValue?.let { Arrays.fill(it, '\u0000') }
                    oldValue?.let { Arrays.fill(it, '\u0000') }
                    confirmValue?.let { Arrays.fill(it, '\u0000') }
                    toast("Enter matching new passwords with at least 8 characters.")
                    return@setOnClickListener
                }
                current.text?.clear()
                next.text?.clear()
                confirm.text?.clear()
                dialog.dismiss()
                applyVideoPasswordChange(video, oldValue, newValue)
                confirmValue?.let { Arrays.fill(it, '\u0000') }
            }
        }
        dialog.show()
    }

    private fun applyVideoPasswordChange(
        video: VaultVideo,
        oldPassword: CharArray?,
        newPassword: CharArray?
    ) {
        val rootKey = vaultRootKey?.copyOf() ?: return
        showBusy("Updating video password…")
        worker.execute {
            try {
                PvidPasswordManager.changeVideoPassword(
                    File(vaultDirectory, video.id + ".pvid"),
                    rootKey,
                    oldPassword,
                    newPassword
                )
                val next = videos.map {
                    if (it.id == video.id) it.copy(hasIndividualPassword = newPassword != null) else it
                }
                libraryStore.save(rootKey, next)
                mainHandler.post {
                    dismissBusy()
                    videos.clear()
                    videos.addAll(next)
                    showLibrary()
                    toast("Video password updated. The video itself was not re-encrypted.")
                }
            } catch (error: Exception) {
                mainHandler.post {
                    dismissBusy()
                    showError("Password was not changed", error.message ?: "Check the current video password.")
                }
            } finally {
                Arrays.fill(rootKey, 0)
                oldPassword?.let { Arrays.fill(it, '\u0000') }
                newPassword?.let { Arrays.fill(it, '\u0000') }
            }
        }
    }

    private fun confirmDelete(video: VaultVideo) {
        AlertDialog.Builder(this)
            .setTitle("Delete protected video?")
            .setMessage("This permanently removes " + video.title + " from this device's vault.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ -> deleteVideo(video) }
            .show()
    }

    private fun deleteVideo(video: VaultVideo) {
        val rootKey = vaultRootKey?.copyOf() ?: return
        showBusy("Deleting protected video…")
        worker.execute {
            try {
                val target = File(vaultDirectory, video.id + ".pvid")
                check(!target.exists() || target.delete()) { "Unable to delete the encrypted file." }
                val next = videos.filterNot { it.id == video.id }
                libraryStore.save(rootKey, next)
                mainHandler.post {
                    dismissBusy()
                    videos.clear()
                    videos.addAll(next)
                    showLibrary()
                    toast("Video deleted.")
                }
            } catch (error: Exception) {
                mainHandler.post {
                    dismissBusy()
                    showError("Delete failed", error.message ?: "Unable to remove this video.")
                }
            } finally {
                Arrays.fill(rootKey, 0)
            }
        }
    }

    private fun showSettings() {
        val screen = createScreen("Vault settings", "Manage the passwords protecting this library.")
        add(
            screen.body,
            button("Change master password", true).apply {
                setOnClickListener { changeMasterPassword() }
            }
        )
        add(
            screen.body,
            button("Lock vault now").apply {
                setOnClickListener { lockVault() }
            }
        )
        add(
            screen.body,
            label("How protection works", 18f).apply { typeface = Typeface.DEFAULT_BOLD }
        )
        add(
            screen.body,
            label(
                "The master password unlocks a random vault key. Videos marked with a separate password require both the unlocked vault and that video's password. The player decrypts authenticated 1 MiB chunks in memory as needed. It does not create a normal decrypted video file.",
                14f
            )
        )
        add(
            screen.body,
            label(
                "Changing a video password re-wraps only its small encryption key. Changing the master password re-wraps the vault key. Neither operation re-encrypts the video data.",
                14f
            ).apply { setTextColor(Color.rgb(190, 179, 214)) }
        )
        add(
            screen.body,
            button("Back to videos").apply { setOnClickListener { showLibrary() } }
        )
        setContentView(screen.root)
    }

    private fun changeMasterPassword() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val old = field("Current master password", true)
        val next = field("New master password (8+ characters)", true)
        val confirm = field("Confirm new master password", true)
        add(panel, old)
        add(panel, next)
        add(panel, confirm, 0)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Change master password")
            .setView(panel)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val oldValue = old.text.toString().toCharArray()
                val newValue = next.text.toString().toCharArray()
                val verify = confirm.text.toString().toCharArray()
                if (newValue.size < 8 || !newValue.contentEquals(verify)) {
                    Arrays.fill(oldValue, '\u0000')
                    Arrays.fill(newValue, '\u0000')
                    Arrays.fill(verify, '\u0000')
                    toast("Enter matching new master passwords with at least 8 characters.")
                    return@setOnClickListener
                }
                old.text?.clear()
                next.text?.clear()
                confirm.text?.clear()
                dialog.dismiss()
                val root = vaultRootKey?.copyOf() ?: return@setOnClickListener
                showBusy("Changing master password…")
                worker.execute {
                    try {
                        VaultKeyStore.changeMasterPassword(keyFile, oldValue, newValue)
                        mainHandler.post {
                            dismissBusy()
                            toast("Master password changed.")
                        }
                    } catch (error: Exception) {
                        mainHandler.post {
                            dismissBusy()
                            showError("Master password was not changed", error.message ?: "Check the current password.")
                        }
                    } finally {
                        Arrays.fill(root, 0)
                        Arrays.fill(oldValue, '\u0000')
                        Arrays.fill(newValue, '\u0000')
                        Arrays.fill(verify, '\u0000')
                    }
                }
            }
        }
        dialog.show()
    }

    private fun lockVault() {
        releasePlayback()
        vaultRootKey?.let { Arrays.fill(it, 0) }
        vaultRootKey = null
        videos.clear()
        showVaultGate()
    }

    private fun showBusy(message: String) {
        dismissBusy()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(20))
        }
        panel.addView(ProgressBar(this), LinearLayout.LayoutParams(dp(34), dp(34)))
        val text = TextView(this).apply {
            this.text = message
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(dp(16), 0, 0, 0)
        }
        panel.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        busyDialog = AlertDialog.Builder(this)
            .setView(panel)
            .setCancelable(false)
            .create()
        busyDialog?.show()
    }

    private fun dismissBusy() {
        busyDialog?.dismiss()
        busyDialog = null
    }

    private fun showError(title: String, message: String) {
        if (isFinishing) return
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) {
            String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
        } else {
            String.format(java.util.Locale.US, "%.1f MB", mb)
        }
    }

    override fun onBackPressed() {
        if (player != null) closePlayer() else super.onBackPressed()
    }

    override fun onDestroy() {
        dismissBusy()
        releasePlayback()
        if (isFinishing) {
            vaultRootKey?.let { Arrays.fill(it, 0) }
            vaultRootKey = null
            worker.shutdownNow()
        }
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_PICK_VIDEO = 7301
    }
}
