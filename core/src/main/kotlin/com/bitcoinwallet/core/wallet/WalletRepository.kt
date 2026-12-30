package com.bitcoinwallet.core.wallet

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Persists wallets as a JSON file in the app's private storage.
 */
class WalletRepository(private val storageDir: File) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val file = File(storageDir, "wallets.json")

    private val _wallets = MutableStateFlow<List<WalletData>>(emptyList())
    val wallets: StateFlow<List<WalletData>> = _wallets

    init {
        storageDir.mkdirs()
        load()
    }

    fun load() {
        _wallets.value = if (file.exists()) {
            try {
                json.decodeFromString(ListSerializer(WalletData.serializer()), file.readText())
            } catch (e: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
    }

    @Synchronized
    fun add(wallet: WalletData) {
        persist(_wallets.value + wallet)
    }

    @Synchronized
    fun update(wallet: WalletData) {
        persist(_wallets.value.map { if (it.id == wallet.id) wallet else it })
    }

    @Synchronized
    fun delete(id: String) {
        persist(_wallets.value.filterNot { it.id == id })
    }

    fun byId(id: String): WalletData? = _wallets.value.firstOrNull { it.id == id }

    private fun persist(list: List<WalletData>) {
        _wallets.value = list
        val tmp = File(storageDir, file.name + ".tmp")
        tmp.writeText(json.encodeToString(ListSerializer(WalletData.serializer()), list))
        if (!tmp.renameTo(file)) {
            file.writeText(json.encodeToString(ListSerializer(WalletData.serializer()), list))
            tmp.delete()
        }
    }
}
