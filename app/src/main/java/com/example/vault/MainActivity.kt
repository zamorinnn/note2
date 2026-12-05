package com.example.vault

import android.content.Context
import android.content.Intent
import android.graphics.Color as AColor
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.fragment.app.FragmentActivity

/** File picker that also asks for write access so the original can be deleted after import. */
class OpenVideos : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
}

class MainActivity : FragmentActivity() {
    private var suppressLock = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Blocks screenshots, screen recording and blanks the recent-apps preview.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val vault = Vault(applicationContext)
        setContent {
            val dark = when (vault.themeMode) {
                1 -> false
                2 -> true
                else -> isSystemInDarkTheme()
            }
            SideEffect {
                val style = if (dark) SystemBarStyle.dark(AColor.TRANSPARENT)
                else SystemBarStyle.light(AColor.TRANSPARENT, AColor.TRANSPARENT)
                this@MainActivity.enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            VaultTheme(dark) { App(this@MainActivity, vault) }
        }
    }

    /** Call right before opening the system file picker so we don't lock ourselves out. */
    fun allowLeaving() { suppressLock = true }

    override fun onStart() {
        super.onStart()
        suppressLock = false
    }

    override fun onStop() {
        super.onStop()
        if (!suppressLock && !isChangingConfigurations) Session.unlocked = false
    }
}
