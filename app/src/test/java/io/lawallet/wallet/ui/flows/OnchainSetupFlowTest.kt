package io.lawallet.wallet.ui.flows

import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import io.lawallet.wallet.R
import io.lawallet.wallet.app.OnchainWallet
import io.lawallet.wallet.core.btc.BtcImport
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.P2mr
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.core.btc.SilentPayment
import io.lawallet.wallet.core.btc.WatchKind
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.ui.R0
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Creating, backing up, importing and removing the wallets whose keys live only on this phone, and their servers. */
class OnchainSetupFlowTest : FlowTest() {
    // BIP-39's published test phrases, and the BIP-84 account key of the first.
    private val abandon = "abandon ".repeat(11) + "about"
    private val zoo = "zoo ".repeat(11) + "wrong"
    private val zpub = "zpub6rFR7y4Q2AijBEqTUquhVz398htDFrtymD9xYYfG1m4wAcvPhXNfE3EfH1r1ADqtfSdVCToUG868RvUUkgDKf31mGDtKsAYz2oz2AGutZYs"
    private val address = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"

    private val wallets get() = c.onchain.wallets.value
    private fun phrase(w: OnchainWallet) = c.onchain.secret(w.id)
    private fun first(w: OnchainWallet) = Descriptors.address(w.descriptors!!.external, 0, w.chain)
    private fun seed(name: String, words: String = abandon, chain: Chain = Chain.MAINNET) = c.onchain.add(
        OnchainWallet(name = name, script = ScriptType.P2WPKH, words = 12, chain = chain, descriptors = Descriptors.fromPhrase(words.split(" "), null, ScriptType.P2WPKH, chain)), words,
    )

    private fun open(route: String, tag: String) { launch(); waitForTag("home-root"); go(route); waitForTag(tag) }
    private fun secureWindow() = c.activityBridge.activity!!.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    // ---------- creating and backing up ----------

    @Test fun aNewWalletIsBackedUpOnlyOnceItsWordsAreGivenBack() {
        open(R0.ONCHAIN_CREATE, "onchain-create")
        tag("onchain-name").performTextInput("Savings")
        press("onchain-create")
        waitForTag("onchain-written")
        val w = wallets.single()
        assertEquals("Savings", w.name)
        assertFalse(w.backedUp)
        val words = phrase(w)!!.first
        assertEquals(12, words.size)
        // What was kept is what the wallet's addresses come from.
        assertEquals(Descriptors.fromPhrase(words, null, ScriptType.P2WPKH, Chain.MAINNET), w.descriptors)

        // Covered until asked for, and never in a screenshot; there's nothing to confirm before it was seen.
        assertTrue(secureWindow())
        assertTrue(disabled("onchain-written"))
        press("onchain-reveal")
        waitForEnabled("onchain-written")
        words.forEach { assertTrue(textShown(it)) }
        press("onchain-written")

        waitForTag("onchain-verify")
        val asked = words.indices.filter { p -> tagged("verify-$p-${words[p]}") }
        assertEquals(3, asked.size)
        assertTrue(disabled("onchain-verify"))
        // A wrong word doesn't pass.
        val wrong = c.bip39.words.first { it != words[asked[0]] && tagged("verify-${asked[0]}-$it") }
        press("verify-${asked[0]}-$wrong")
        asked.drop(1).forEach { press("verify-$it-${words[it]}") }
        waitForRes(R.string.onchain_verify_wrong)
        assertTrue(disabled("onchain-verify"))
        assertFalse(wallets.single().backedUp)
        press("verify-${asked[0]}-${words[asked[0]]}")
        waitForEnabled("onchain-verify")
        press("onchain-verify")
        waitUntil { wallets.single().backedUp }
        waitForTag("onchain-wallet-Savings")
        assertFalse(secureWindow())
        assertEquals(words, phrase(w)!!.first)
    }

    // Put off, the reminder stays on Home and on the wallet's page until it's done.
    @Test fun aWalletNotBackedUpKeepsSayingSo() {
        open(R0.ONCHAIN_CREATE, "onchain-create")
        press("onchain-create")
        waitForTag("onchain-later")
        press("onchain-later")
        val w = wallets.single()
        waitForTag("onchain-backup-nudge")
        go(R0.onchainWallet(w.id))
        waitForTag("onchain-detail-backup")
        waitForRes(R.string.onchain_notBackedUp)
        press("onchain-detail-backup")
        waitForTag("onchain-reveal")
        assertFalse(wallets.single().backedUp)
    }

    @Test fun aPassphraseIsAskedForAndIsPartOfTheWallet() {
        open(R0.ONCHAIN_CREATE, "onchain-create")
        press("onchain-advanced")
        waitForRes(R.string.onchain_passphrase)
        pressRes(R.string.onchain_passphrase)
        waitForTag("onchain-passphrase")
        // Turned on and left empty it would protect nothing.
        assertTrue(disabled("onchain-create"))
        tag("onchain-passphrase").performTextInput("correct horse")
        waitForEnabled("onchain-create")
        press("onchain-create")
        waitForRes(R.string.onchain_backup_passphrase)
        val w = wallets.single()
        val (words, pass) = phrase(w)!!
        assertTrue(w.passphrase)
        assertEquals("correct horse", pass)
        assertEquals(Descriptors.fromPhrase(words, pass, ScriptType.P2WPKH, Chain.MAINNET), w.descriptors)
        assertNotEquals(Descriptors.fromPhrase(words, null, ScriptType.P2WPKH, Chain.MAINNET), w.descriptors)
        // The record that isn't encrypted has neither.
        val stored = context.getSharedPreferences("onchain", 0).getString("wallets", "")!!
        assertFalse("correct horse" in stored || words.take(3).joinToString(" ") in stored)
    }

    @Test fun aSilentPaymentsWalletHas24WordsAndItsOwnAddress() {
        open(R0.ONCHAIN_CREATE, "onchain-create")
        press("script-SILENT")
        waitForTag("onchain-sp-note")
        press("bunker-tab-1")
        press("onchain-create")
        waitForTag("onchain-later")
        val w = wallets.single()
        val words = phrase(w)!!.first
        assertEquals(24, words.size)
        assertEquals(ScriptType.SILENT, w.script)
        assertNull(w.descriptors)
        assertEquals(Descriptors.secretKey(words, null, Chain.MAINNET).use { SilentPayment.keys(it, Chain.MAINNET) }.address(), w.address)
    }

    @Test fun aTestNetworkWalletIsOfferedOnlyOnceTurnedOn() {
        open(R0.ONCHAIN_SETTINGS, "onchain-signet-toggle")
        assertFalse(tagged("electrum-SIGNET"))
        press("onchain-signet-toggle")
        press("onchain-shrincsnet-toggle")
        waitForTag("electrum-SIGNET")
        waitForTag("electrum-SHRINCSNET")
        go(R0.ONCHAIN_CREATE)
        waitForTag("onchain-create")
        pressRes(R.string.onchain_signet)
        waitForRes(R.string.onchain_signet_note)
        press("onchain-create")
        waitUntil { wallets.size == 1 }
        assertEquals(Chain.SIGNET, wallets.single().chain)
        assertTrue(first(wallets.single()).startsWith("tb1q"))
    }

    // ---------- importing ----------

    private fun import() = open(R0.ONCHAIN_IMPORT, "onchain-import-field")
    private fun enter(text: String) = tag("onchain-import-field").performTextReplacement(text)
    /** What the screen says it is, and that it can't be imported. */
    private fun refused(text: String, says: String) { enter(text); waitForText(says); assertTrue(disabled("onchain-import")) }
    private fun imported(n: Int = 1): OnchainWallet { waitForEnabled("onchain-import"); press("onchain-import"); waitUntil { wallets.size == n }; waitForTag("home-root"); return wallets.last() }

    @Test fun aPhraseIsCheckedAsItIsTyped() {
        import()
        // The word being typed isn't wrong yet: its completions are offered.
        enter("aban")
        waitForTag("bip39-abandon")
        press("bip39-abandon")
        waitUntil { textShown("abandon ") }
        refused("abandon bitcoiner abandon ", str(R.string.onchain_detect_unknown, "bitcoiner"))
        refused("abandon ".repeat(12), str(R.string.onchain_detect_checksum))
        refused("abandon ".repeat(25), str(R.string.onchain_detect_length))
        enter(abandon)
        val w = imported()
        assertEquals(address, first(w))
        assertEquals(abandon.split(" ") to null, phrase(w))
        assertTrue(w.canSend)
        // It was already written down somewhere: no backup step.
        assertTrue(w.backedUp)
        waitForTag("onchain-wallet-${w.name}")
        assertFalse(tagged("onchain-backup-nudge"))
    }

    @Test fun theSameWalletIsNotAddedTwiceButItsPassphraseMakesAnother() {
        seed("Mine")
        import()
        enter(abandon)
        waitForEnabled("onchain-import")
        press("onchain-import")
        waitForRes(R.string.onchain_import_exists)
        assertEquals(1, wallets.size)
        press("onchain-advanced")
        waitForRes(R.string.onchain_passphrase)
        pressRes(R.string.onchain_passphrase)
        waitForTag("onchain-passphrase")
        tag("onchain-passphrase").performTextInput("TREZOR")
        val w = imported(2)
        assertEquals("TREZOR", phrase(w)!!.second)
        assertNotEquals(wallets.first().descriptors, w.descriptors)
    }

    @Test fun anotherAddressTypeFindsTheOtherWalletsCoins() {
        import()
        enter(abandon)
        waitForTag("script-P2TR")
        press("script-P2TR")
        val w = imported()
        assertEquals(ScriptType.P2TR, w.script)
        assertEquals("bc1p5cyxnuxmeuwuvkwfem96lqzszd02n6xdcjrs20cac6yqjjwudpxqkedrcr", first(w)) // BIP-86's
    }

    @Test fun aRestoredSilentWalletScansFromTheBlockGiven() {
        import()
        enter(abandon)
        waitForTag("script-SILENT")
        press("script-SILENT")
        waitForTag("onchain-sp-birthday")
        tag("onchain-sp-birthday").performTextInput("850,000")
        val w = imported()
        assertEquals(850_000, w.birthday)
        assertFalse(w.watchOnly)
        assertEquals(abandon.split(" "), phrase(w)!!.first)
    }

    @Test fun anExtendedPublicKeyOnlyWatches() {
        import()
        enter(zpub)
        waitForText(str(R.string.onchain_kind_xpub) + " · Native SegWit")
        // The key says which type it is: nothing to pick.
        assertFalse(tagged("script-P2TR"))
        val w = imported()
        assertEquals(address, first(w))
        assertTrue(w.watchOnly)
        go(R0.onchainWallet(w.id))
        waitForRes(R.string.onchain_watchOnly)
        // Paying goes out as a PSBT for the device with the keys: there's no phrase or key to show here.
        waitForTag("onchain-psbt-open")
        assertFalse(textShown(str(R.string.onchain_backup_title)) || tagged("onchain-private-key") || tagged("onchain-cosigner"))
        go(R0.onchainBackup(w.id))
        waitUntil { !tagged("onchain-words") }
    }

    @Test fun aSingleAddressIsWatched() {
        import()
        enter(address)
        val w = imported()
        assertEquals(WatchKind.ADDRESS to address, w.watch to w.source)
        assertFalse(w.canSend)
        go(R0.ONCHAIN_IMPORT)
        waitForTag("onchain-import-field")
        enter(address)
        waitForEnabled("onchain-import")
        press("onchain-import")
        waitForRes(R.string.onchain_import_exists)
        assertEquals(1, wallets.size)
    }

    @Test fun aPrivateKeyIsKeptEncryptedAndShownOnlyWhenAsked() {
        val xprv = Descriptors.secretKey(abandon.split(" "), null, Chain.MAINNET).toString().substringBefore('/')
        import()
        enter(xprv)
        waitForRes(R.string.onchain_detect_private)
        val w = imported()
        assertTrue(w.keyOnly)
        assertTrue(w.canSend)
        assertNull(phrase(w)) // there's no phrase to back up
        assertEquals(xprv, c.onchain.privateKey(w.id))
        assertFalse(context.getSharedPreferences("onchain", 0).all.values.any { xprv in it.toString() })
        go(R0.onchainWallet(w.id))
        waitForTag("onchain-private-key")
        assertFalse(textShown(xprv))
        press("onchain-private-key")
        waitForText(xprv)
        assertTrue(secureWindow())
    }

    @Test fun whatCannotBeImportedSaysWhy() {
        import()
        refused("not a wallet at all", str(R.string.onchain_detect_unknown, "not"))
        refused("bc1qnotreallyanaddress", str(R.string.onchain_reject_invalid))
        // Signet's keys, until signet is on.
        val tpub = Regex("[tv]pub\\w+").find(Descriptors.fromPhrase(abandon.split(" "), null, ScriptType.P2WPKH, Chain.SIGNET).external)!!.value
        refused(tpub, str(R.string.onchain_reject_testnet))
        // One cosigner's key belongs in a vault.
        refused(Descriptors.cosigner(abandon.split(" "), null, Chain.MAINNET), str(R.string.onchain_reject_multisig))
        assertTrue(wallets.isEmpty())
        rule.runOnIdle { c.onchain.setSignet(true) }
        enter(tpub)
        assertEquals(Chain.SIGNET, imported().chain)
    }

    @Test fun aHardwareWalletsFileIsImportedFromTheChosenAccount() {
        val xpub = BtcImport.extendedKey(zpub)!!.xpub
        import()
        enter("""{"chain":"BTC","xfp":"73C5DA0A","account":0,"bip84":{"name":"p2wpkh","deriv":"m/84'/0'/0'","xpub":"$xpub","_pub":"$zpub"}}""")
        waitForText(str(R.string.onchain_kind_export, "Coldcard"), substring = true)
        val w = imported()
        assertEquals(WatchKind.DESCRIPTOR, w.watch)
        assertEquals(address, first(w))
        // With its origin, so the device knows its own key in a PSBT.
        assertTrue("[73c5da0a/84'/0'/0']" in w.descriptors!!.external)
    }

    // A vault that has one of this phone's keys signs with it.
    @Test fun aVaultFindsThePhonesKeyInIt() {
        val mine = seed("Mine")
        val vault = Descriptors.multisig(2, listOf(abandon, zoo).map { Descriptors.cosigner(it.split(" "), null, Chain.MAINNET) }, Chain.MAINNET)
        import()
        enter(vault.external)
        waitForRes(R.string.onchain_detect_multisig)
        val w = imported(2)
        assertEquals(mine.id, w.signer)
        assertEquals(2 to 2, w.quorum)
        assertFalse(w.watchOnly)
    }

    @Test fun aQuantumPhraseBringsBackItsAddress() {
        c.onchain.setShrincsnet(true)
        import()
        enter(abandon)
        waitForRes(R.string.onchain_shrincsnet)
        pressRes(R.string.onchain_shrincsnet)
        waitForTag("onchain-kind-note")
        val w = imported()
        val expected = c.onchainWallets.quantumFromPhrase("x", abandon.split(" "), null, fresh = false, P2mr.Kind.HASHCOVER)
        assertEquals(expected.address, w.address)
        // Its past signatures are unknown here, so the counted ones are never used.
        assertNull(c.onchainWallets.quantumSignaturesLeft(w))
    }

    // ---------- multisig ----------

    private fun addKey(key: String) { press("ms-add-key"); waitForTag("ms-key-field"); tag("ms-key-field").performTextReplacement(key) }

    @Test fun aVaultIsMadeOfOneKeyHereAndOthersElsewhere() {
        val mine = seed("Mine")
        val theirs = Descriptors.cosigner(zoo.split(" "), null, Chain.MAINNET)
        open(R0.ONCHAIN_MULTISIG, "ms-create")
        assertTrue(disabled("ms-create"))
        press("ms-add-phone")
        waitForTag("ms-seed-sheet")
        rule.onNode(androidx.compose.ui.test.hasText("Mine") and androidx.compose.ui.test.hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        waitForTag("ms-key-0")
        // One key per phone: a second one here would be lost with the first.
        assertFalse(tagged("ms-add-phone"))
        assertTrue(disabled("ms-create")) // one key isn't a vault

        addKey("not a cosigner key, whatever it is")
        waitForRes(R.string.onchain_ms_keyInvalid)
        assertTrue(disabled("ms-key-add"))
        tag("ms-key-field").performTextReplacement(Descriptors.cosigner(zoo.split(" "), null, Chain.SIGNET))
        waitForRes(R.string.onchain_ms_wrongNet)
        assertTrue(disabled("ms-key-add"))
        tag("ms-key-field").performTextReplacement(theirs)
        waitForEnabled("ms-key-add")
        press("ms-key-add")
        waitForTag("ms-key-1")
        waitForText(str(R.string.onchain_ms_of, 2, 2))
        waitForEnabled("ms-create")
        press("ms-create")

        waitUntil { wallets.size == 2 }
        val vault = wallets.single { it.multisig }
        assertEquals(Descriptors.multisig(2, listOf(Descriptors.cosigner(abandon.split(" "), null, Chain.MAINNET), theirs), Chain.MAINNET), vault.descriptors)
        assertEquals(mine.id, vault.signer)
        // Straight to its page, where the descriptor everyone has to keep is.
        waitForTag("onchain-descriptor")
        waitForText("Mine")

        // Without the wallet that signed for it, the vault stays and only watches.
        rule.runOnIdle { c.onchain.remove(mine.id) }
        waitForRes(R.string.onchain_noKeyHere)
        assertTrue(wallets.single().watchOnly)
    }

    // regression: 7622489 fix(onchain): say that a cosigner key is already in the vault
    // The reason was written on the page under the sheet: tapping Add did nothing one could see.
    @Test fun regression_7622489_aKeyAlreadyInTheVaultSaysSo() {
        val key = Descriptors.cosigner(zoo.split(" "), null, Chain.MAINNET)
        open(R0.ONCHAIN_MULTISIG, "ms-create")
        addKey(key); press("ms-key-add")
        waitForTag("ms-key-0")
        waitUntil { !tagged("ms-key-sheet") }
        addKey(key.substringAfter(']')) // the same key, without its origin
        press("ms-key-add")
        waitForRes(R.string.onchain_ms_keyDup)
        waitUntil { !tagged("ms-key-sheet") }
        assertFalse(tagged("ms-key-1"))
        assertTrue(disabled("ms-create"))
    }

    @Test fun theVaultsSignaturesStayBetweenOneAndItsKeys() {
        open(R0.ONCHAIN_MULTISIG, "ms-create")
        listOf(abandon, zoo, "legal winner thank year wave sausage worth useful legal winner thank yellow").forEachIndexed { i, words ->
            addKey(Descriptors.cosigner(words.split(" "), null, Chain.MAINNET)); press("ms-key-add"); waitForTag("ms-key-$i")
            waitUntil { !tagged("ms-key-sheet") }
        }
        waitForText(str(R.string.onchain_ms_of, 2, 3))
        repeat(3) { press("ms-plus") }
        waitForText(str(R.string.onchain_ms_of, 3, 3))
        repeat(4) { press("ms-minus") }
        waitForText(str(R.string.onchain_ms_of, 1, 3))
        press("ms-plus")
        press("ms-create")
        waitUntil { wallets.size == 1 }
        assertEquals(2 to 3, wallets.single().quorum)
        assertTrue(wallets.single().watchOnly) // none of its keys is here
    }

    // ---------- removing ----------

    @Test fun removingAWalletSaysWhatIsLostAndKeepsTheOthers() {
        val keep = seed("Keep")
        val gone = seed("Gone", zoo)
        c.onchain.update(gone.id) { it.copy(backedUp = false) }
        open(R0.onchainWallet(gone.id), "onchain-descriptor")
        pressRes(R.string.onchain_remove)
        waitForRes(R.string.onchain_remove_notBackedUp)
        closeDialog()
        assertEquals(2, wallets.size)
        assertEquals(zoo.split(" "), phrase(gone)!!.first)
        pressRes(R.string.onchain_remove)
        waitForTag("onchain-remove-confirm")
        press("onchain-remove-confirm")
        waitUntil { wallets.map { it.id } == listOf(keep.id) }
        assertNull(phrase(gone))
        assertFalse(context.getSharedPreferences("onchain", 0).contains("secret:${gone.id}"))
        assertEquals(abandon.split(" "), phrase(keep)!!.first)
        waitForTag("home-root")
    }

    // The keys here aren't the account's: leaving it can't take them along.
    @Test fun loggingOutKeepsThePhrases() {
        val w = seed("Savings")
        open(R0.onchainWallet(w.id), "onchain-descriptor")
        c.session.logout()
        rule.waitForIdle()
        assertEquals(listOf(w.id), wallets.map { it.id })
        assertEquals(abandon.split(" "), phrase(w)!!.first)
        assertEquals(listOf(w.id), io.lawallet.wallet.app.OnchainStore(context).wallets.value.map { it.id })
    }

    @Test fun aWalletIsRenamedAndSharesItsKeysForAVault() {
        seed("First")
        val w = seed("Second", zoo)
        open(R0.onchainWallet(w.id), "onchain-descriptor")
        pressRes(R.string.remoteWallets_list_setPrimary)
        waitUntil { wallets.single { it.isPrimary }.id == w.id }
        pressRes(R.string.rw_rename)
        waitForTag("prompt-field")
        tag("prompt-field").performTextReplacement("Cold")
        press("prompt-save")
        waitUntil { wallets.single { it.id == w.id }.name == "Cold" }
        press("onchain-cosigner")
        waitForText(Descriptors.cosigner(zoo.split(" "), null, Chain.MAINNET))
        assertFalse(textShown("zoo", substring = true))
    }

    // ---------- the servers ----------

    @Test fun onlyAServerThatCanBeReadIsSaved() {
        open(R0.ONCHAIN_SETTINGS, "electrum-MAINNET")
        for ((row, reset, url) in listOf(
            Triple("electrum-MAINNET", "electrum-reset-MAINNET") { c.onchain.electrum(Chain.MAINNET).value },
            Triple("frigate-MAINNET", "frigate-reset-MAINNET") { c.onchain.frigate(Chain.MAINNET).value },
        )) {
            press(row)
            waitForTag("prompt-field")
            for (bad in listOf("https://server.example:50002", "server.example", "ssl://server.example:70000", "ssl://server.example/x:50002")) {
                tag("prompt-field").performTextReplacement(bad)
                org.robolectric.shadows.ShadowToast.reset()
                press("prompt-save")
                toast(str(R.string.onchain_settings_invalidUrlDebug))
                assertEquals(TestContainer.NO_SERVER, url())
            }
            tag("prompt-field").performTextReplacement("tcp://127.0.0.1:19")
            press("prompt-save")
            waitUntil { url() == "tcp://127.0.0.1:19" && !tagged("prompt-field") }
            assertTrue(tagged(reset))
        }
    }
}
