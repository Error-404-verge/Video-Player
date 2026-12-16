package app.videoplayer.vault

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Initial shell only. Import, password and playback flows are added after the
 * encrypted container passes its automated tests.
 */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Prevent ordinary screenshots and screen capture while the vault is open.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28, 32, 28, 32)
            setBackgroundColor(Color.rgb(19, 17, 30))
        }

        val title = TextView(this).apply {
            text = "Private Video Vault"
            textSize = 27f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        val subtitle = TextView(this).apply {
            text = "Encrypted video storage and private playback"
            textSize = 15f
            setTextColor(Color.rgb(205, 195, 225))
            gravity = Gravity.CENTER
            setPadding(0, 14, 0, 26)
        }
        val status = TextView(this).apply {
            text = "Vault foundation\n\nThe encrypted .pvid engine is being built and tested.\n\nNo background service or periodic monitoring is used."
            textSize = 15f
            setTextColor(Color.rgb(232, 226, 243))
            gravity = Gravity.CENTER
            setPadding(18, 22, 18, 22)
            setBackgroundColor(Color.rgb(39, 34, 55))
        }

        root.addView(title)
        root.addView(subtitle)
        root.addView(status)
        setContentView(root)
    }
}
