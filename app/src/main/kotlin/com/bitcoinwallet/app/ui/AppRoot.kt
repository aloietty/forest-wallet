package com.bitcoinwallet.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.screens.AddressBookScreen
import com.bitcoinwallet.app.ui.screens.AddressInspectorScreen
import com.bitcoinwallet.app.ui.screens.CreateWalletScreen
import com.bitcoinwallet.app.ui.screens.DecodeTxScreen
import com.bitcoinwallet.app.ui.screens.ExportScreen
import com.bitcoinwallet.app.ui.screens.FeeSimulatorScreen
import com.bitcoinwallet.app.ui.screens.DerivationExplorerScreen
import com.bitcoinwallet.app.ui.screens.ImportWalletScreen
import com.bitcoinwallet.app.ui.screens.KeysScreen
import com.bitcoinwallet.app.ui.screens.MessageSignScreen
import com.bitcoinwallet.app.ui.screens.MultisigSetupScreen
import com.bitcoinwallet.app.ui.screens.RawBuilderScreen
import com.bitcoinwallet.app.ui.screens.ReceiveScreen
import com.bitcoinwallet.app.ui.screens.SavedTxsScreen
import com.bitcoinwallet.app.ui.screens.SendScreen
import com.bitcoinwallet.app.ui.screens.SettingsScreen
import com.bitcoinwallet.app.ui.screens.SignPsbtScreen
import com.bitcoinwallet.app.ui.screens.ToolsHubScreen
import com.bitcoinwallet.app.ui.screens.TxDetailScreen
import com.bitcoinwallet.app.ui.screens.UtxoScreen
import com.bitcoinwallet.app.ui.screens.WalletDetailScreen
import com.bitcoinwallet.app.ui.screens.WalletListScreen
import com.bitcoinwallet.app.ui.screens.WalletStatsScreen
import com.bitcoinwallet.app.ui.screens.ConnectionScreen
import com.bitcoinwallet.app.ui.screens.LockScreen
import com.bitcoinwallet.app.ui.screens.WalletSecurityScreen
import com.bitcoinwallet.app.ui.screens.WelcomeScreen

private fun openWalletFresh(nav: androidx.navigation.NavHostController, id: String) {
    // Make "home" the root, then open the new wallet on top.
    nav.navigate("home") { popUpTo(0) }
    nav.navigate("wallet/$id")
}

@Composable
fun AppRoot(vm: MainViewModel = viewModel()) {
    val nav = rememberNavController()
    val wallets by vm.wallets.collectAsState()
    val appLock by vm.appLock.collectAsState()

    LaunchedEffect(Unit) {
        vm.loadPrice()
    }

    // Lock the app (and all unlocked wallets) when it goes to the background.
    val lifecycleOwner = LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner, appLock.lockOnBackground) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && appLock.lockOnBackground) {
                vm.lockAppIfEnabled()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (appLock.enabled && appLock.locked) {
        LockScreen(vm)
        return
    }

    NavHost(navController = nav, startDestination = if (wallets.isEmpty()) "welcome" else "home") {
        composable("welcome") {
            WelcomeScreen(
                onCreate = { nav.navigate("create") },
                onImport = { nav.navigate("import") },
                onMultisig = { nav.navigate("multisig") },
            )
        }
        composable("home") {
            WalletListScreen(
                vm = vm,
                onOpen = { nav.navigate("wallet/$it") },
                onCreate = { nav.navigate("create") },
                onImport = { nav.navigate("import") },
                onMultisig = { nav.navigate("multisig") },
                onSettings = { nav.navigate("settings") },
                onTools = { nav.navigate("tools") },
            )
        }
        composable("create") {
            CreateWalletScreen(
                vm = vm,
                onBack = { nav.popBackStack() },
                onDone = { id -> openWalletFresh(nav, id) },
            )
        }
        composable("import") {
            ImportWalletScreen(
                vm = vm,
                onBack = { nav.popBackStack() },
                onDone = { id -> openWalletFresh(nav, id) },
            )
        }
        composable("multisig") {
            MultisigSetupScreen(
                vm = vm,
                onBack = { nav.popBackStack() },
                onDone = { id -> openWalletFresh(nav, id) },
            )
        }
        composable("wallet/{id}") { entry ->
            val id = entry.arguments?.getString("id") ?: return@composable
            WalletDetailScreen(
                vm = vm,
                walletId = id,
                onSend = { nav.navigate("send/$id") },
                onReceive = { nav.navigate("receive/$id") },
                onExport = { nav.navigate("export/$id") },
                onUtxos = { nav.navigate("utxos/$id") },
                onStats = { nav.navigate("stats/$id") },
                onSaved = { nav.navigate("savedtxs/$id") },
                onKeys = { nav.navigate("keys/$id") },
                onSecurity = { nav.navigate("security/$id") },
                onConnection = { nav.navigate("connection/$id") },
                onTx = { txid -> nav.navigate("txdetail/$id/$txid") },
                onBack = { nav.popBackStack() },
                onDeleted = {
                    nav.popBackStack("home", inclusive = false)
                },
            )
        }
        composable("send/{id}") { entry ->
            val id = entry.arguments?.getString("id") ?: return@composable
            SendScreen(
                vm = vm,
                walletId = id,
                onDone = { nav.popBackStack() },
                onOpenUtxos = { nav.navigate("utxos/$id") },
                onOpenSaved = { nav.navigate("savedtxs/$id") },
            )
        }
        composable("receive/{id}") { entry ->
            val id = entry.arguments?.getString("id") ?: return@composable
            ReceiveScreen(vm = vm, walletId = id, onBack = { nav.popBackStack() })
        }
        composable("export/{id}") { entry ->
            val id = entry.arguments?.getString("id") ?: return@composable
            ExportScreen(vm = vm, walletId = id, onBack = { nav.popBackStack() })
        }
        composable("settings") {
            SettingsScreen(vm = vm, onBack = { nav.popBackStack() })
        }
        composable("security/{id}") { entry ->
            val id = entry.arguments?.getString("id") ?: return@composable
            WalletSecurityScreen(vm = vm, walletId = id, onBack = { nav.popBackStack() })
        }
        composable("connection/{id}") { entry ->
            val id = entry.arguments?.getString("id") ?: return@composable
            ConnectionScreen(vm = vm, walletId = id, onBack = { nav.popBackStack() })
        }
        composable("tools") {
            ToolsHubScreen(vm = vm, onBack = { nav.popBackStack() }, onOpen = { nav.navigate(it) })
        }
        composable("signpsbt") {
            SignPsbtScreen(vm = vm, onBack = { nav.popBackStack() })
        }
        composable("decode") {
            DecodeTxScreen(vm = vm, onBack = { nav.popBackStack() })
        }
        composable("inspect") {
            AddressInspectorScreen(vm = vm, onBack = { nav.popBackStack() })
        }
        composable("message") {
            MessageSignScreen(vm = vm, onBack = { nav.popBackStack() })
        }
        composable("simulator") {
            FeeSimulatorScreen(onBack = { nav.popBackStack() })
        }
        composable("addressbook") {
            AddressBookScreen(vm = vm, onBack = { nav.popBackStack() })
        }
        composable("keys/{id}") { entry ->
            val id = entry.arguments?.getString("id") ?: return@composable
            KeysScreen(vm = vm, walletId = id, onBack = { nav.popBackStack() })
        }
        composable("derive") {
            DerivationExplorerScreen(vm = vm, onBack = { nav.popBackStack() })
        }
        composable("rawbuild") {
            RawBuilderScreen(vm = vm, onBack = { nav.popBackStack() })
        }
        composable("utxos/{id}") { entry ->
            val id = entry.arguments?.getString("id") ?: return@composable
            UtxoScreen(
                vm = vm,
                walletId = id,
                onBack = { nav.popBackStack() },
                onUseSelected = { ids ->
                    vm.setPendingUtxoSelection(id, ids)
                    nav.popBackStack()
                },
            )
        }
        composable("stats/{id}") { entry ->
            val id = entry.arguments?.getString("id") ?: return@composable
            WalletStatsScreen(vm = vm, walletId = id, onBack = { nav.popBackStack() })
        }
        composable("savedtxs/{id}") { entry ->
            val id = entry.arguments?.getString("id") ?: return@composable
            SavedTxsScreen(
                vm = vm,
                walletId = id,
                onBack = { nav.popBackStack() },
                onOpen = { tx ->
                    vm.setPendingDraft(tx)
                    nav.navigate("send/$id") {
                        popUpTo("wallet/$id")
                    }
                },
            )
        }
        composable("txdetail/{id}/{txid}") { entry ->
            val id = entry.arguments?.getString("id") ?: return@composable
            val txid = entry.arguments?.getString("txid") ?: return@composable
            TxDetailScreen(
                vm = vm,
                walletId = id,
                txid = txid,
                onBack = { nav.popBackStack() },
                onBumpFee = { wid ->
                    nav.navigate("send/$wid")
                },
            )
        }
    }
}
