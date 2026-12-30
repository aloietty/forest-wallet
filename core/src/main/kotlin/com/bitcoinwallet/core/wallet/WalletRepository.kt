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
        // Persist before publishing the new in-memory state. If writing fails
        // (for example, storage is full during a security migration), callers
        // must not observe an update that was never committed to disk.
        val serialized = json.encodeToString(ListSerializer(WalletData.serializer()), list)
        val tmp = File(storageDir, file.name + ".tmp")
        tmp.writeText(serialized)
        if (!tmp.renameTo(file)) {
            // Never fall back to truncating the existing wallet file. If the
            // atomic replacement fails, preserve the old file and fail closed.
            tmp.delete()
            throw java.io.IOException("Could not atomically replace the wallet file")
        }
        _wallets.value = list
    }
}
