package com.bitcoinwallet.studio

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** The curated leaf policies the studio can build. */
@Serializable
enum class LeafKind(val isMulti: Boolean, val hasTime: Boolean, val hasSecret: Boolean) {
    PK(false, false, false),            // pk(K)
    KEY_AFTER(false, true, false),      // and_v(v:pk(K),after(T))
    KEY_OLDER(false, false, false),     // and_v(v:pk(K),older(N))
    MULTI_A(true, false, false),        // multi_a(k,…)
    MULTI_AFTER(true, true, false),     // and_v(v:multi_a(k,…),after(T))
    MULTI_OLDER(true, false, false),    // and_v(v:multi_a(k,…),older(N))
    KEY_SECRET(false, false, true),     // and_v(v:pk(K),sha256(h))
    MULTI_SECRET(true, false, true),    // and_v(v:multi_a(k,…),sha256(h))
}

/**
 * Pseudo ring-key id meaning "the FROST group key" in a condition. Only valid
 * as a single KEY atom (the group signature is one signature — it cannot join
 * a multi_a k-of-n of individual keys) and only when the project has a group.
 */
const val FROST_GROUP_KEY_ID = "frost-group"

/** One key in the project's key ring: seed-derived or imported. */
@Serializable
data class RingKey(
    val id: String,
    var label: String,
    val fromSeed: Boolean,
    /** Seed keys: child index under m/86'/coin'/0'/1/. */
    val childIndex: Long = 0,
    /** Imported keys: the raw descriptor token (origin + xkey + optional path, or hex key). */
    var tokenBase: String? = null,
)

/** Atoms of the policy builder. */
@Serializable
enum class PolicyAtom { KEY, KEYS, AFTER, OLDER, SECRET }

/** How a group combines its children. */
@Serializable
enum class GroupMode { ALL, ANY, AT_LEAST }

/**
 * One node of a spending condition: either an atom ([atom] != null) or a group
 * of child nodes combined with ALL / ANY / at-least-k. Groups nest freely, so
 * any AND/OR/k-of-n combination of keys, timelocks and secrets is expressible.
 */
@Serializable
data class PolicyNode(
    val id: String,
    var atom: PolicyAtom? = null,
    // KEY
    var keyId: String? = null,
    // KEYS (k of keyIds)
    var keyIds: MutableList<String> = mutableListOf(),
    var k: Int = 1,
    // AFTER
    var locktime: Long = 0,
    var afterIsDate: Boolean = true,
    // OLDER
    var delay: Int = 0,
    var delaySeconds: Boolean = false,
    // SECRET
    var secretHashHex: String = "",
    var secretHashAlgo: String = "sha256",
    var secretPreimageHex: String? = null,
    // group
    var mode: GroupMode = GroupMode.ALL,
    var threshold: Int = 1,
    var children: MutableList<PolicyNode> = mutableListOf(),
)

/** One spending-condition leaf configuration. */
@Serializable
data class LeafConfig(
    val id: String,
    var kind: LeafKind = LeafKind.MULTI_A,
    var label: String = "",
    var keyIds: MutableList<String> = mutableListOf(),
    var k: Int = 1,
    /** after(): epoch seconds (date mode) or block height. */
    var locktime: Long = 0,
    var afterIsDate: Boolean = true,
    /** older(): delay value; unit 512-second multiples when [delaySeconds]. */
    var delay: Int = 0,
    var delaySeconds: Boolean = false,
    var secretHashHex: String = "",
    var secretHashAlgo: String = "sha256",
    /** Set when the secret was generated here (kept so the holder can retrieve it). */
    var secretPreimageHex: String? = null,
    /**
     * General policy tree (v0.3+). Null in old saves — migrated from [kind]
     * and the legacy fields on first load.
     */
    var root: PolicyNode? = null,
) {
    /** The effective policy tree, migrating legacy leaves on first touch. */
    fun effectiveRoot(): PolicyNode {
        root?.let { return it }
        val afterAtom = PolicyNode(
            id = "$id-after", atom = PolicyAtom.AFTER,
            locktime = this.locktime, afterIsDate = this.afterIsDate,
        )
        val olderAtom = PolicyNode(
            id = "$id-older", atom = PolicyAtom.OLDER,
            delay = this.delay, delaySeconds = this.delaySeconds,
        )
        val secretAtom = PolicyNode(
            id = "$id-secret", atom = PolicyAtom.SECRET,
            secretHashHex = this.secretHashHex, secretPreimageHex = this.secretPreimageHex,
            secretHashAlgo = this.secretHashAlgo,
        )
        val keyAtom = PolicyNode(id = "$id-key", atom = PolicyAtom.KEY, keyId = keyIds.firstOrNull())
        val keysAtom = PolicyNode(id = "$id-keys", atom = PolicyAtom.KEYS, keyIds = keyIds, k = k)
        val migrated = PolicyNode(id = "root-$id", mode = GroupMode.ALL)
        when (kind) {
            LeafKind.PK -> migrated.children.add(keyAtom)
            LeafKind.KEY_AFTER -> { migrated.children.add(keyAtom); migrated.children.add(afterAtom) }
            LeafKind.KEY_OLDER -> { migrated.children.add(keyAtom); migrated.children.add(olderAtom) }
            LeafKind.MULTI_A -> migrated.children.add(keysAtom)
            LeafKind.MULTI_AFTER -> { migrated.children.add(keysAtom); migrated.children.add(afterAtom) }
            LeafKind.MULTI_OLDER -> { migrated.children.add(keysAtom); migrated.children.add(olderAtom) }
            LeafKind.KEY_SECRET -> { migrated.children.add(keyAtom); migrated.children.add(secretAtom) }
            LeafKind.MULTI_SECRET -> { migrated.children.add(keysAtom); migrated.children.add(secretAtom) }
        }
        return migrated
    }
}

/** How the internal (key-path) key of the taproot output is chosen. */
@Serializable
enum class InternalKind { SEED_CHAIN, NUMS, RING, FROST }

/** A stored FROST group: this device's share of a collaborative threshold key. */
@Serializable
data class FrostGroupConfig(
    val groupName: String,
    /** This device's participant id (1-based). */
    val participantId: Int,
    val threshold: Int,
    val participants: List<Int>,
    /** X-only aggregate group key, hex — the taproot internal key. */
    val groupPubX: String,
    /** AES-GCM(passphrase) of this device's share; needs the group passphrase. */
    val encShare: String,
    val encShareSalt: String,
    /** Every participant's PUBLIC key share (hex), id-as-string -> 33-byte hex. */
    val sharePubs: Map<String, String> = emptyMap(),
    val createdAt: Long = 0,
)

/**
 * A FROST keygen ceremony in progress: enough to resume exactly where the
 * participant left off if the app closes. The DKG state (which contains the
 * secret polynomial) is stored encrypted with the group passphrase — or
 * plain-marked for passphrase-less test groups, exactly like finished shares.
 */
@Serializable
data class FrostInProgress(
    val step: Int,
    val myId: Int,
    val inviteText: String,
    val myPackage: String,
    val packageTexts: List<String> = emptyList(),
    val encState: String,
    val encStateSalt: String,
    val createdAt: Long,
)

@Serializable
data class StudioProject(
    val id: String,
    var name: String,
    val networkName: String,
    /** Space-separated BIP-39 words; null for import-only projects. */
    var mnemonic: String? = null,
    var passphrase: String = "",
    /** 33-byte hex (02…) provably-unspendable internal key, generated per project. */
    var numsKeyHex: String = "",
    var ring: MutableList<RingKey> = mutableListOf(),
    var leaves: MutableList<LeafConfig> = mutableListOf(),
    var internalKind: InternalKind = InternalKind.SEED_CHAIN,
    var internalKeyId: String? = null,
    /** Collaborative threshold key (FROST), when this project has one. */
    var frost: FrostGroupConfig? = null,

    /** An unfinished FROST keygen ceremony on this device, resumable. */
    var frostInProgress: FrostInProgress? = null,
    val createdAt: Long = 0L,
    var nextSeedKeyIndex: Long = 0,
)

/** JSON file storage in the app's private directory — no permissions needed. */
class ProjectStore(private val baseDir: File) {

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }

    private fun dir(): File = File(baseDir, "projects").apply { mkdirs() }

    fun list(): List<StudioProject> =
        dir().listFiles { f -> f.extension == "json" }
            ?.mapNotNull { runCatching { json.decodeFromString<StudioProject>(it.readText()) }.getOrNull() }
            ?.sortedBy { it.createdAt }
            ?: emptyList()

    fun load(id: String): StudioProject? {
        val f = File(dir(), "$id.json")
        return if (f.exists()) runCatching { json.decodeFromString<StudioProject>(f.readText()) }.getOrNull() else null
    }

    fun save(project: StudioProject) {
        File(dir(), "${project.id}.json").writeText(json.encodeToString(project))
    }

    fun delete(id: String) {
        File(dir(), "$id.json").delete()
    }
}
