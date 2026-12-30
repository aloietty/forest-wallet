package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Bech32
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.taproot.TapBranch
import com.bitcoinwallet.core.taproot.TapLeaf
import com.bitcoinwallet.core.taproot.Taptree
import com.bitcoinwallet.core.taproot.Taptrees
import com.bitcoinwallet.core.transaction.Sighash
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.util.Hex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigInteger

/**
 * Golden tests against the official BIP-341 wallet test vectors:
 * scriptPubKey derivation, leaf hashes, merkle roots, tweaks, control
 * blocks, bech32m addresses, and the key-path sigMsg preimage.
 */
class TaprootTreeTest {

    private data class SpkVec(
        val internalX: String,
        val tree: Taptree?,
        val leafHashes: List<String>,
        val merkleRoot: String?,
        val tweak: String?,
        val scriptPubKey: String,
        val address: String,
        val controlBlocks: List<String>,
    )

    private val vectors = listOf(
    SpkVec(
        internalX = "d6889cb081036e0faefa3a35157ad71086b123b2b144b649798b494c300a961d",
        tree = null,
        leafHashes = listOf(),
        merkleRoot = null,
        tweak = "b86e7be8f39bab32a6f2c0443abbc210f0edac0e2c53d501b36b64437d9c6c70",
        scriptPubKey = "512053a1f6e454df1aa2776a2814a721372d6258050de330b3c6d10ee8f4e0dda343",
        address = "bc1p2wsldez5mud2yam29q22wgfh9439spgduvct83k3pm50fcxa5dps59h4z5",
        controlBlocks = listOf(),
    ),
    SpkVec(
        internalX = "187791b6f712a8ea41c8ecdd0ee77fab3e85263b37e1ec18a3651926b3a6cf27",
        tree = TapLeaf(192, Hex.decode("20d85a959b0290bf19bb89ed43c916be835475d013da4b362117393e25a48229b8ac")),
        leafHashes = listOf("5b75adecf53548f3ec6ad7d78383bf84cc57b55a3127c72b9a2481752dd88b21"),
        merkleRoot = "5b75adecf53548f3ec6ad7d78383bf84cc57b55a3127c72b9a2481752dd88b21",
        tweak = "cbd8679ba636c1110ea247542cfbd964131a6be84f873f7f3b62a777528ed001",
        scriptPubKey = "5120147c9c57132f6e7ecddba9800bb0c4449251c92a1e60371ee77557b6620f3ea3",
        address = "bc1pz37fc4cn9ah8anwm4xqqhvxygjf9rjf2resrw8h8w4tmvcs0863sa2e586",
        controlBlocks = listOf("c1187791b6f712a8ea41c8ecdd0ee77fab3e85263b37e1ec18a3651926b3a6cf27"),
    ),
    SpkVec(
        internalX = "93478e9488f956df2396be2ce6c5cced75f900dfa18e7dabd2428aae78451820",
        tree = TapLeaf(192, Hex.decode("20b617298552a72ade070667e86ca63b8f5789a9fe8731ef91202a91c9f3459007ac")),
        leafHashes = listOf("c525714a7f49c28aedbbba78c005931a81c234b2f6c99a73e4d06082adc8bf2b"),
        merkleRoot = "c525714a7f49c28aedbbba78c005931a81c234b2f6c99a73e4d06082adc8bf2b",
        tweak = "6af9e28dbf9d6aaf027696e2598a5b3d056f5fd2355a7fd5a37a0e5008132d30",
        scriptPubKey = "5120e4d810fd50586274face62b8a807eb9719cef49c04177cc6b76a9a4251d5450e",
        address = "bc1punvppl2stp38f7kwv2u2spltjuvuaayuqsthe34hd2dyy5w4g58qqfuag5",
        controlBlocks = listOf("c093478e9488f956df2396be2ce6c5cced75f900dfa18e7dabd2428aae78451820"),
    ),
    SpkVec(
        internalX = "ee4fe085983462a184015d1f782d6a5f8b9c2b60130aff050ce221ecf3786592",
        tree = TapBranch(TapLeaf(192, Hex.decode("20387671353e273264c495656e27e39ba899ea8fee3bb69fb2a680e22093447d48ac")), TapLeaf(250, Hex.decode("06424950333431"))),
        leafHashes = listOf("8ad69ec7cf41c2a4001fd1f738bf1e505ce2277acdcaa63fe4765192497f47a7", "f224a923cd0021ab202ab139cc56802ddb92dcfc172b9212261a539df79a112a"),
        merkleRoot = "6c2dc106ab816b73f9d07e3cd1ef2c8c1256f519748e0813e4edd2405d277bef",
        tweak = "9e0517edc8259bb3359255400b23ca9507f2a91cd1e4250ba068b4eafceba4a9",
        scriptPubKey = "5120712447206d7a5238acc7ff53fbe94a3b64539ad291c7cdbc490b7577e4b17df5",
        address = "bc1pwyjywgrd0ffr3tx8laflh6228dj98xkjj8rum0zfpd6h0e930h6saqxrrm",
        controlBlocks = listOf("c0ee4fe085983462a184015d1f782d6a5f8b9c2b60130aff050ce221ecf3786592f224a923cd0021ab202ab139cc56802ddb92dcfc172b9212261a539df79a112a", "faee4fe085983462a184015d1f782d6a5f8b9c2b60130aff050ce221ecf37865928ad69ec7cf41c2a4001fd1f738bf1e505ce2277acdcaa63fe4765192497f47a7"),
    ),
    SpkVec(
        internalX = "f9f400803e683727b14f463836e1e78e1c64417638aa066919291a225f0e8dd8",
        tree = TapBranch(TapLeaf(192, Hex.decode("2044b178d64c32c4a05cc4f4d1407268f764c940d20ce97abfd44db5c3592b72fdac")), TapLeaf(192, Hex.decode("07546170726f6f74"))),
        leafHashes = listOf("64512fecdb5afa04f98839b50e6f0cb7b1e539bf6f205f67934083cdcc3c8d89", "2cb2b90daa543b544161530c925f285b06196940d6085ca9474d41dc3822c5cb"),
        merkleRoot = "ab179431c28d3b68fb798957faf5497d69c883c6fb1e1cd9f81483d87bac90cc",
        tweak = "639f0281b7ac49e742cd25b7f188657626da1ad169209078e2761cefd91fd65e",
        scriptPubKey = "512077e30a5522dd9f894c3f8b8bd4c4b2cf82ca7da8a3ea6a239655c39c050ab220",
        address = "bc1pwl3s54fzmk0cjnpl3w9af39je7pv5ldg504x5guk2hpecpg2kgsqaqstjq",
        controlBlocks = listOf("c1f9f400803e683727b14f463836e1e78e1c64417638aa066919291a225f0e8dd82cb2b90daa543b544161530c925f285b06196940d6085ca9474d41dc3822c5cb", "c1f9f400803e683727b14f463836e1e78e1c64417638aa066919291a225f0e8dd864512fecdb5afa04f98839b50e6f0cb7b1e539bf6f205f67934083cdcc3c8d89"),
    ),
    SpkVec(
        internalX = "e0dfe2300b0dd746a3f8674dfd4525623639042569d829c7f0eed9602d263e6f",
        tree = TapBranch(TapLeaf(192, Hex.decode("2072ea6adcf1d371dea8fba1035a09f3d24ed5a059799bae114084130ee5898e69ac")), TapBranch(TapLeaf(192, Hex.decode("202352d137f2f3ab38d1eaa976758873377fa5ebb817372c71e2c542313d4abda8ac")), TapLeaf(192, Hex.decode("207337c0dd4253cb86f2c43a2351aadd82cccb12a172cd120452b9bb8324f2186aac")))),
        leafHashes = listOf("2645a02e0aac1fe69d69755733a9b7621b694bb5b5cde2bbfc94066ed62b9817", "ba982a91d4fc552163cb1c0da03676102d5b7a014304c01f0c77b2b8e888de1c", "9e31407bffa15fefbf5090b149d53959ecdf3f62b1246780238c24501d5ceaf6"),
        merkleRoot = "ccbd66c6f7e8fdab47b3a486f59d28262be857f30d4773f2d5ea47f7761ce0e2",
        tweak = "b57bfa183d28eeb6ad688ddaabb265b4a41fbf68e5fed2c72c74de70d5a786f4",
        scriptPubKey = "512091b64d5324723a985170e4dc5a0f84c041804f2cd12660fa5dec09fc21783605",
        address = "bc1pjxmy65eywgafs5tsunw95ruycpqcqnev6ynxp7jaasylcgtcxczs6n332e",
        controlBlocks = listOf("c0e0dfe2300b0dd746a3f8674dfd4525623639042569d829c7f0eed9602d263e6fffe578e9ea769027e4f5a3de40732f75a88a6353a09d767ddeb66accef85e553", "c0e0dfe2300b0dd746a3f8674dfd4525623639042569d829c7f0eed9602d263e6f9e31407bffa15fefbf5090b149d53959ecdf3f62b1246780238c24501d5ceaf62645a02e0aac1fe69d69755733a9b7621b694bb5b5cde2bbfc94066ed62b9817", "c0e0dfe2300b0dd746a3f8674dfd4525623639042569d829c7f0eed9602d263e6fba982a91d4fc552163cb1c0da03676102d5b7a014304c01f0c77b2b8e888de1c2645a02e0aac1fe69d69755733a9b7621b694bb5b5cde2bbfc94066ed62b9817"),
    ),
    SpkVec(
        internalX = "55adf4e8967fbd2e29f20ac896e60c3b0f1d5b0efa9d34941b5958c7b0a0312d",
        tree = TapBranch(TapLeaf(192, Hex.decode("2071981521ad9fc9036687364118fb6ccd2035b96a423c59c5430e98310a11abe2ac")), TapBranch(TapLeaf(192, Hex.decode("20d5094d2dbe9b76e2c245a2b89b6006888952e2faa6a149ae318d69e520617748ac")), TapLeaf(192, Hex.decode("20c440b462ad48c7a77f94cd4532d8f2119dcebbd7c9764557e62726419b08ad4cac")))),
        leafHashes = listOf("f154e8e8e17c31d3462d7132589ed29353c6fafdb884c5a6e04ea938834f0d9d", "737ed1fe30bc42b8022d717b44f0d93516617af64a64753b7a06bf16b26cd711", "d7485025fceb78b9ed667db36ed8b8dc7b1f0b307ac167fa516fe4352b9f4ef7"),
        merkleRoot = "2f6b2c5397b6d68ca18e09a3f05161668ffe93a988582d55c6f07bd5b3329def",
        tweak = "6579138e7976dc13b6a92f7bfd5a2fc7684f5ea42419d43368301470f3b74ed9",
        scriptPubKey = "512075169f4001aa68f15bbed28b218df1d0a62cbbcf1188c6665110c293c907b831",
        address = "bc1pw5tf7sqp4f50zka7629jrr036znzew70zxyvvej3zrpf8jg8hqcssyuewe",
        controlBlocks = listOf("c155adf4e8967fbd2e29f20ac896e60c3b0f1d5b0efa9d34941b5958c7b0a0312d3cd369a528b326bc9d2133cbd2ac21451acb31681a410434672c8e34fe757e91", "c155adf4e8967fbd2e29f20ac896e60c3b0f1d5b0efa9d34941b5958c7b0a0312dd7485025fceb78b9ed667db36ed8b8dc7b1f0b307ac167fa516fe4352b9f4ef7f154e8e8e17c31d3462d7132589ed29353c6fafdb884c5a6e04ea938834f0d9d", "c155adf4e8967fbd2e29f20ac896e60c3b0f1d5b0efa9d34941b5958c7b0a0312d737ed1fe30bc42b8022d717b44f0d93516617af64a64753b7a06bf16b26cd711f154e8e8e17c31d3462d7132589ed29353c6fafdb884c5a6e04ea938834f0d9d"),
    ),
    )

    private fun internal33(xHex: String): ByteArray = byteArrayOf(0x02) + Hex.decode(xHex)

    @Test
    fun `scriptPubKey vectors - leaf hashes, merkle root, tweak, address, control blocks`() {
        vectors.forEachIndexed { i, v ->
            val tree = v.tree
            val root: ByteArray? = tree?.let { Taptrees.rootHash(it) }

            if (tree != null) {
                val leaves = Taptrees.leaves(tree)
                assertEquals("vector " + i + " leaf count", v.leafHashes.size, leaves.size)
                v.leafHashes.forEachIndexed { j, expect ->
                    assertArrayEquals(
                        "vector " + i + " leafHash[" + j + "]",
                        Hex.decode(expect),
                        Taptrees.leafHash(leaves[j]),
                    )
                }
                assertArrayEquals("vector " + i + " merkleRoot", Hex.decode(v.merkleRoot!!), root)
            } else {
                assertNull("vector " + i + " merkleRoot should be null", v.merkleRoot)
            }

            if (v.tweak != null) {
                assertEquals(
                    "vector " + i + " tweak",
                    BigInteger(1, Hex.decode(v.tweak)),
                    Taproot.tweakInt(Hex.decode(v.internalX), root),
                )
            }

            val spk = Taproot.outputScript(internal33(v.internalX), root)
            assertArrayEquals("vector " + i + " scriptPubKey", Hex.decode(v.scriptPubKey), spk)
            assertEquals(
                "vector " + i + " address",
                v.address,
                Bech32.segwitEncode("bc", 1, Taproot.outputKey(internal33(v.internalX), root)),
            )

            if (tree != null) {
                val leaves = Taptrees.leaves(tree)
                assertEquals("vector " + i + " control block count", v.controlBlocks.size, leaves.size)
                v.controlBlocks.forEachIndexed { j, expectHex ->
                    val path = Taptrees.merklePath(tree, j)
                    assertNotNull("vector " + i + " merklePath(" + j + ")", path)
                    val parity = Taptrees.outputParityBit(internal33(v.internalX), root)
                    val ctrl = Taptrees.controlBlock(leaves[j], internal33(v.internalX), path!!, parity)
                    assertArrayEquals("vector " + i + " controlBlock[" + j + "]", Hex.decode(expectHex), ctrl)
                }
            }
        }
    }

    // ==================== key-path sigMsg (BIP-341 wallet vectors) ====================

    private val kpRawTx = "02000000097de20cbff686da83a54981d2b9bab3586f4ca7e48f57f5b55963115f3b334e9c010000000000000000d7b7cab57b1393ace2d064f4d4a2cb8af6def61273e127517d44759b6dafdd990000000000fffffffff8e1f583384333689228c5d28eac13366be082dc57441760d957275419a418420000000000fffffffff0689180aa63b30cb162a73c6d2a38b7eeda2a83ece74310fda0843ad604853b0100000000feffffffaa5202bdf6d8ccd2ee0f0202afbbb7461d9264a25e5bfd3c5a52ee1239e0ba6c0000000000feffffff956149bdc66faa968eb2be2d2faa29718acbfe3941215893a2a3446d32acd050000000000000000000e664b9773b88c09c32cb70a2a3e4da0ced63b7ba3b22f848531bbb1d5d5f4c94010000000000000000e9aa6b8e6c9de67619e6a3924ae25696bb7b694bb677a632a74ef7eadfd4eabf0000000000ffffffffa778eb6a263dc090464cd125c466b5a99667720b1c110468831d058aa1b82af10100000000ffffffff0200ca9a3b000000001976a91406afd46bcdfd22ef94ac122aa11f241244a37ecc88ac807840cb0000000020ac9a87f5594be208f8532db38cff670c450ed2fea8fcdefcc9a663f78bab962b0065cd1d"
    private val kpAmounts = listOf(420000000L, 462000000L, 294000000L, 504000000L, 630000000L, 378000000L, 672000000L, 546000000L, 588000000L)
    private val kpSpks = listOf("512053a1f6e454df1aa2776a2814a721372d6258050de330b3c6d10ee8f4e0dda343", "5120147c9c57132f6e7ecddba9800bb0c4449251c92a1e60371ee77557b6620f3ea3", "76a914751e76e8199196d454941c45d1b3a323f1433bd688ac", "5120e4d810fd50586274face62b8a807eb9719cef49c04177cc6b76a9a4251d5450e", "512091b64d5324723a985170e4dc5a0f84c041804f2cd12660fa5dec09fc21783605", "00147dd65592d0ab2fe0d0257d571abf032cd9db93dc", "512075169f4001aa68f15bbed28b218df1d0a62cbbcf1188c6665110c293c907b831", "5120712447206d7a5238acc7ff53fbe94a3b64539ad291c7cdbc490b7577e4b17df5", "512077e30a5522dd9f894c3f8b8bd4c4b2cf82ca7da8a3ea6a239655c39c050ab220")
    private val kpSigMsgs = listOf(Triple(0, 3, "0003020000000065cd1de3b33bb4ef3a52ad1fffb555c0d82828eb22737036eaeb02a235d82b909c4c3f58a6964a4f5f8f0b642ded0a8a553be7622a719da71d1f5befcefcdee8e0fde623ad0f61ad2bca5ba6a7693f50fce988e17c3780bf2b1e720cfbb38fbdd52e2118959c7221ab5ce9e26c3cd67b22c24f8baa54bac281d8e6b05e400e6c3a957e0000000000d0418f0e9a36245b9a50ec87f8bf5be5bcae434337b87139c3a5b1f56e33cba0"), Triple(1, 131, "0083020000000065cd1d00d7b7cab57b1393ace2d064f4d4a2cb8af6def61273e127517d44759b6dafdd9900000000808f891b00000000225120147c9c57132f6e7ecddba9800bb0c4449251c92a1e60371ee77557b6620f3ea3ffffffffffcef8fb4ca7efc5433f591ecfc57391811ce1e186a3793024def5c884cba51d"), Triple(3, 1, "0001020000000065cd1de3b33bb4ef3a52ad1fffb555c0d82828eb22737036eaeb02a235d82b909c4c3f58a6964a4f5f8f0b642ded0a8a553be7622a719da71d1f5befcefcdee8e0fde623ad0f61ad2bca5ba6a7693f50fce988e17c3780bf2b1e720cfbb38fbdd52e2118959c7221ab5ce9e26c3cd67b22c24f8baa54bac281d8e6b05e400e6c3a957ea2e6dab7c1f0dcd297c8d61647fd17d821541ea69c3cc37dcbad7f90d4eb4bc50003000000"), Triple(4, 0, "0000020000000065cd1de3b33bb4ef3a52ad1fffb555c0d82828eb22737036eaeb02a235d82b909c4c3f58a6964a4f5f8f0b642ded0a8a553be7622a719da71d1f5befcefcdee8e0fde623ad0f61ad2bca5ba6a7693f50fce988e17c3780bf2b1e720cfbb38fbdd52e2118959c7221ab5ce9e26c3cd67b22c24f8baa54bac281d8e6b05e400e6c3a957ea2e6dab7c1f0dcd297c8d61647fd17d821541ea69c3cc37dcbad7f90d4eb4bc50004000000"), Triple(6, 2, "0002020000000065cd1de3b33bb4ef3a52ad1fffb555c0d82828eb22737036eaeb02a235d82b909c4c3f58a6964a4f5f8f0b642ded0a8a553be7622a719da71d1f5befcefcdee8e0fde623ad0f61ad2bca5ba6a7693f50fce988e17c3780bf2b1e720cfbb38fbdd52e2118959c7221ab5ce9e26c3cd67b22c24f8baa54bac281d8e6b05e400e6c3a957e0006000000"), Triple(7, 130, "0082020000000065cd1d00e9aa6b8e6c9de67619e6a3924ae25696bb7b694bb677a632a74ef7eadfd4eabf00000000804c8b2000000000225120712447206d7a5238acc7ff53fbe94a3b64539ad291c7cdbc490b7577e4b17df5ffffffff"), Triple(8, 129, "0081020000000065cd1da2e6dab7c1f0dcd297c8d61647fd17d821541ea69c3cc37dcbad7f90d4eb4bc500a778eb6a263dc090464cd125c466b5a99667720b1c110468831d058aa1b82af101000000002b0c230000000022512077e30a5522dd9f894c3f8b8bd4c4b2cf82ca7da8a3ea6a239655c39c050ab220ffffffff"))

    @Test
    fun `key-path signature message matches BIP-341 vectors`() {
        val tx = Transaction.fromHex(kpRawTx)
        val spks = kpSpks.map { Hex.decode(it) }
        kpSigMsgs.forEach { (idx, hashType, expectHex) ->
            assertArrayEquals(
                "sigMsg for input " + idx + " hashType " + hashType,
                Hex.decode(expectHex),
                Sighash.bip341SigMsg(tx, idx, kpAmounts, spks, hashType),
            )
        }
    }
}
