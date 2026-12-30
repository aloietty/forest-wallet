package com.bitcoinwallet.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.bitcoinwallet.app.ui.AppRoot
import com.bitcoinwallet.app.ui.theme.AppPalette
import com.bitcoinwallet.app.ui.theme.BitcoinWalletTheme
import com.bitcoinwallet.app.ui.theme.ThemeStore

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeStore.selected.value = AppPalette.fromId(
            getSharedPreferences("settings", MODE_PRIVATE).getString("theme", null)
        )
        enableEdgeToEdge()
        setContent {
            BitcoinWalletTheme {
                AppRoot()
            }
        }
    }
}
