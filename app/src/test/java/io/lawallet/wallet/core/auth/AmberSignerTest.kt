package io.lawallet.wallet.core.auth

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.lawallet.wallet.core.nostr.Keys
import io.lawallet.wallet.core.nostr.NostrEvent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/** The app's side of NIP-55, against a signer that keeps to it. Amber itself isn't here: only a device has it. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class AmberSignerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keys = Keys.generate()
    private val tags = listOf(listOf("u", "https://wallet.example/api/jwt"), listOf("method", "POST"))

    private fun signed(unsigned: String, by: Keys = keys): String = NostrEvent.json.parseToJsonElement(unsigned).jsonObject.let { e ->
        NostrEvent.sign(by, e["kind"]!!.jsonPrimitive.int, e["content"]!!.jsonPrimitive.content, e["tags"]!!.jsonArray.map { t -> t.jsonArray.map { it.jsonPrimitive.content } }).toJson()
    }

    /** The signer's silent answers: null when the user hasn't let it sign on its own. */
    private class Provider(val answer: (List<String>) -> Cursor?) : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = answer(projection!!.toList())
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
    }

    private val asked = mutableListOf<Intent>()
    private fun signer(silent: (List<String>) -> Cursor?, prompted: (Intent) -> Intent?): AmberSigner {
        ShadowContentResolver.registerProviderInternal("$PKG.SIGN_EVENT", Provider(silent))
        return AmberSigner.Factory(context) { asked += it; prompted(it) }.create(keys.pubkey, PKG)
    }

    private fun row(event: String) = MatrixCursor(arrayOf("signature", "event")).apply { addRow(arrayOf("sig", event)) }
    private fun unsignedOf(i: Intent) = Uri.decode(i.data.toString()).removePrefix("nostrsigner:")

    @Test fun anAllowedKindIsSignedWithoutOpeningTheSigner() = runBlocking {
        var account = ""
        val event = signer({ (unsigned, _, who) -> account = who; row(signed(unsigned)) }, { null }).sign(27235, "hi", tags, 1_700_000_000)
        assertEquals(keys.pubkey, account) // the signer may hold several
        assertEquals(27235 to tags, event.kind to event.tags)
        assertTrue(event.verify())
        assertTrue(asked.isEmpty())
    }

    @Test fun otherwiseItAsksInTheSignerForThatAccount() = runBlocking {
        val event = signer({ null }, { Intent().putExtra("event", signed(unsignedOf(it))) }).sign(22242, "", tags, 1_700_000_000)
        assertEquals(tags, event.tags)
        val i = asked.single()
        assertEquals(listOf(PKG, "sign_event", keys.pubkey), listOf(i.`package`, i.getStringExtra("type"), i.getStringExtra("current_user")))
    }

    private fun refusal(silent: (List<String>) -> Cursor?, prompted: (Intent) -> Intent?) =
        runBlocking { runCatching { signer(silent, prompted).sign(27235, "", tags, 1_700_000_000) } }.exceptionOrNull()?.message

    @Test fun aDeclinedRequestSignsNothing() {
        assertEquals("The signer did not sign the request", refusal({ null }, { null }))
        assertEquals("The signer did not sign the request", refusal({ null }, { Intent() }))
        // "Always reject" answers with that column; what comes with it is no signature.
        assertEquals("The signer did not sign the request", refusal({ MatrixCursor(arrayOf("rejected")).apply { addRow(arrayOf("true")) } }, { null }))
    }

    @Test fun anotherAccountsSignatureIsRefused() {
        val other = Keys.generate()
        assertEquals("The signer returned an invalid signature", refusal({ row(signed(it[0], by = other)) }, { null }))
    }

    @Test fun anAlteredEventIsRefused() {
        assertEquals("The signer returned an invalid signature", refusal({ row(signed(it[0]).replace("wallet.example", "evil.example")) }, { null }))
    }

    private companion object { const val PKG = "org.example.signer" }
}
