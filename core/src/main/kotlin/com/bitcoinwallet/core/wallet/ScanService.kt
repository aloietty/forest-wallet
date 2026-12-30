package com.bitcoinwallet.core.wallet

import com.bitcoinwallet.core.explorer.EsploraTx
import com.bitcoinwallet.core.explorer.ExplorerApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** One scanned address with its live stats. */
data class AddressInfo(
    val address: String,
    val chain: Int,
    val index: Int,
    val txCount: Int,
    val balanceSats: Long,
)

/** A row of transaction history. */
data class HistoryRow(
    val txid: String,
    /** Signed net amount that moved our funds: > 0 received, < 0 sent. */
    val amountSats: Long,
    val feeSats: Long?,
    val timestamp: Long?,
    val confirmed: Boolean,
    val blockHeight: Long?,
)

data class ScanResult(
    val balanceSats: Long,
    val lastUsedReceive: Int,
    val lastUsedChange: Int,
    val receiveAddresses: List<AddressInfo>,
    val changeAddresses: List<AddressInfo>,
    val history: List<HistoryRow>,
)

/**
 * Gap-limit scanner: walks derived addresses (receive + change chains) against the explorer
 * until [GAP_LIMIT] consecutive unused addresses are found, then builds balance and history.
 */
class ScanService(private val api: ExplorerApi) {

    companion object {
        const val GAP_LIMIT = 10
        const val MAX_ADDRESSES = 200

        /** Used addresses whose transactions are pulled into history. */
        const val MAX_HISTORY_ADDRESSES = 200

        /** Confirmed-transaction pages fetched per address (25 txs each). */
        const val MAX_TX_PAGES = 8

        /** Hard cap on merged history rows (newest first). */
        const val MAX_HISTORY_ROWS = 500
    }

    /**
     * @param extraAddresses (chain, index) pairs to check DIRECTLY (one lookup
     * each), regardless of the gap window — e.g. a far-out address the user says
     * they handed out. These never widen the gap scan itself: watching #514 must
     * not turn every sync into a 515-address sweep. Indices already covered by
     * the normal scan are skipped.
     */
    suspend fun scan(
        wallet: WalletData,
        account: Account,
        extraAddresses: List<Pair<Int, Int>> = emptyList(),
    ): ScanResult = coroutineScope {
        // A fixed-key taproot wallet (tr(HEX,…)/tr(fixed-path xpub,…)) has ONE
        // address for every chain/index — a gap scan would look it up hundreds
        // of times and sum its balance once per lookup. One lookup instead.
        if (account is FixedKeyAccount) {
            val address = account.address(0, 0)
            val info = api.addressInfo(address)
            val one = AddressInfo(address, 0, 0, info.txCount, info.balanceSats)
            return@coroutineScope ScanResult(
                balanceSats = info.balanceSats,
                lastUsedReceive = wallet.lastUsedReceive,
                lastUsedChange = wallet.lastUsedChange,
                receiveAddresses = listOf(one),
                changeAddresses = emptyList(),
                history = buildHistory(listOf(one)),
            )
        }
        // Always scan from index 0: resuming near lastUsed would silently hide the
        // balance and history of older addresses (the chains stop GAP_LIMIT unused
        // addresses past the last used one, so the cost is bounded).
        val receiveJob = async { scanChain(account, 0, 0, wallet.lastUsedReceive) }
        val changeJob = async { scanChain(account, 1, 0, wallet.lastUsedChange) }
        val receive = receiveJob.await()
        val change = changeJob.await()

        // Given-out addresses: one direct lookup each; only the ones with activity
        // contribute balance/history. lastUsed is NOT advanced to their index.
        val extras = extraAddresses
            .filter { (ch, idx) -> ch in 0..1 && idx in 0..10_000 }
            .distinct()
            .mapNotNull { (ch, idx) ->
                val scanned = if (ch == 0) receive.addresses else change.addresses
                if (scanned.any { it.index == idx }) {
                    null // already covered by the normal gap scan
                } else {
                    val address = account.address(ch, idx)
                    val info = runCatching { api.addressInfo(address) }.getOrNull()
                    info?.let { AddressInfo(address, ch, idx, it.txCount, it.balanceSats) }
                }
            }
        val receiveAll = receive.addresses + extras.filter { it.chain == 0 }
        val changeAll = change.addresses + extras.filter { it.chain == 1 }

        val all = receiveAll + changeAll
        // Change-chain lookups below the receive scan are cheap; the balance must
        // never depend on which window happened to be scanned.
        val balance = all.sumOf { it.balanceSats }

        val history = buildHistory(all)
        ScanResult(
            balanceSats = balance,
            lastUsedReceive = maxOf(receive.lastUsed, wallet.lastUsedReceive),
            lastUsedChange = maxOf(change.lastUsed, wallet.lastUsedChange),
            receiveAddresses = receiveAll,
            changeAddresses = changeAll,
            history = history,
        )
    }

    private data class ChainScan(val addresses: List<AddressInfo>, val lastUsed: Int)

    /**
     * Scans one chain with a sliding parallel window of [GAP_LIMIT] address
     * lookups. [coverTo] is the highest index that must be reached even if the
     * gap limit is hit earlier (given-out addresses / high-water lastUsed).
     */
    private suspend fun scanChain(account: Account, chain: Int, start: Int, coverTo: Int): ChainScan = coroutineScope {
        val fetched = HashMap<Int, AddressInfo>()
        var nextToFetch = start
        var gap = 0
        var index = start
        var lastUsed = -1

        suspend fun ensureFetched(uptoExclusive: Int) {
            if (nextToFetch >= uptoExclusive) return
            val indexes = (nextToFetch until uptoExclusive).toList()
            val results = indexes.map { i ->
                async {
                    val address = account.address(chain, i)
                    val info = api.addressInfo(address)
                    AddressInfo(address, chain, i, info.txCount, info.balanceSats)
                }
            }.awaitAll()
            for (r in results) fetched[r.index] = r
            nextToFetch = uptoExclusive
        }

        // Cover at least through coverTo (gap limit cannot stop us earlier), then
        // keep the usual GAP_LIMIT lookahead past the last used address.
        val cap = maxOf(start + MAX_ADDRESSES, coverTo + 1 + GAP_LIMIT)
        while ((gap < GAP_LIMIT || index <= coverTo) && index < cap) {
            ensureFetched(index + GAP_LIMIT)
            val info = fetched[index] ?: break
            if (info.txCount > 0) {
                gap = 0
                lastUsed = index
            } else {
                gap++
            }
            index++
        }

        val addresses = (start until index).mapNotNull { fetched[it] }
        ChainScan(addresses, lastUsed)
    }

    /**
     * Fetches txs for all used addresses (paging through the confirmed chain so
     * deep history is covered) and merges them into a deduplicated history.
     */
    private suspend fun buildHistory(addresses: List<AddressInfo>): List<HistoryRow> = coroutineScope {
        val ours = addresses.map { it.address }.toHashSet()
        val used = addresses.filter { it.txCount > 0 }.take(MAX_HISTORY_ADDRESSES)

        val txs = mutableListOf<EsploraTx>()
        for (chunk in used.chunked(6)) {
            val results = chunk.map { a ->
                async {
                    val page = api.addressTxs(a.address).toMutableList()
                    // /txs returns up to 25 confirmed + mempool txs; if a full page
                    // of confirmed txs came back there may be older ones — page
                    // through the confirmed chain until the address is exhausted.
                    var pages = 0
                    while (pages < MAX_TX_PAGES) {
                        val confirmedCount = page.count { it.status?.confirmed == true }
                        if (confirmedCount < 25) break
                        val oldestConfirmed = page.last { it.status?.confirmed == true }
                        val older = try {
                            api.addressTxsChain(a.address, oldestConfirmed.txid)
                        } catch (e: Exception) {
                            break
                        }
                        if (older.isEmpty()) break
                        page.addAll(older)
                        pages++
                        if (older.size < 25) break
                    }
                    page
                }
            }.awaitAll()
            for (list in results) txs.addAll(list)
        }

        val seen = HashSet<String>()
        val rows = mutableListOf<HistoryRow>()
        for (tx in txs) {
            if (!seen.add(tx.txid)) continue
            val incoming = tx.vout.filter { it.scriptpubkey_address in ours }.sumOf { it.value }
            val outgoing = tx.vin
                .filter { !it.is_coinbase }
                .filter { it.prevout?.scriptpubkey_address in ours }
                .sumOf { it.prevout?.value ?: 0L }
            if (incoming == 0L && outgoing == 0L) continue
            rows.add(
                HistoryRow(
                    txid = tx.txid,
                    amountSats = incoming - outgoing,
                    feeSats = tx.fee,
                    timestamp = tx.status?.block_time,
                    confirmed = tx.status?.confirmed ?: false,
                    blockHeight = tx.status?.block_height,
                ),
            )
        }
        rows.sortWith(
            compareByDescending<HistoryRow> { !it.confirmed }
                .thenByDescending { it.timestamp ?: 0L }
                .thenBy { it.txid },
        )
        rows.take(MAX_HISTORY_ROWS)
    }
}
