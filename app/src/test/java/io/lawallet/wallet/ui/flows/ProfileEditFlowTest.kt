package io.lawallet.wallet.ui.flows

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import io.lawallet.wallet.R
import io.lawallet.wallet.core.nostr.Keys
import io.lawallet.wallet.core.nostr.NostrEvent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Editing the public profile. It's shared by every Nostr app the user has: what this one doesn't know about it must
 * survive a save, and nothing may be saved over a profile that wasn't read.
 */
class ProfileEditFlowTest : FlowTest() {
    /** A relay holding one profile. */
    private class Relay : WebSocketListener() {
        private val server = MockWebServer()
        @Volatile var profile: NostrEvent? = null
        @Volatile var answers = true
        @Volatile var accepts = true
        /** It took the save but still hands out the old one. */
        @Volatile var lags = false
        val published = CopyOnWriteArrayList<NostrEvent>()

        fun start() = apply { repeat(8) { server.enqueue(MockResponse().withWebSocketUpgrade(this)) }; server.start() }
        val url get() = server.url("/").toString().replace("http", "ws")
        fun close() = server.shutdown()

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = Unit
        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = NostrEvent.json.parseToJsonElement(text).jsonArray
            when (msg[0].jsonPrimitive.content) {
                "REQ" -> if (answers) {
                    val id = msg[1].jsonPrimitive.content
                    profile?.let { webSocket.send("""["EVENT","$id",${it.toJson()}]""") }
                    webSocket.send("""["EOSE","$id"]""")
                }
                "EVENT" -> {
                    val e = NostrEvent.json.decodeFromJsonElement<NostrEvent>(msg[1])
                    published += e
                    if (accepts && !lags) profile = e
                    webSocket.send("""["OK","${e.id}",$accepts,"${if (accepts) "" else "blocked: no"}"]""")
                }
            }
        }
    }

    private val relay = Relay().start()
    private val keys = Keys.fromHex(TEST_SECRET)
    private val old = NostrEvent.sign(
        keys, 0, """{"name":"sat","display_name":"Satoshi","about":"Hello","lud16":"sat@example.com","website":"https://example.com","nip05":"_@example.com","pronouns":"they"}""",
        emptyList(), createdAt = 1_700_000_000,
    )

    @Before fun useTheRelay() { relay.profile = old; c.session.profileRelays = listOf(relay.url) }
    @After fun closeRelay() = relay.close()

    private fun open() { launch(); waitForTag("avatar"); tag("avatar").performClick(); waitForTag("profile-logout") }
    private fun edit() { waitForEnabled("profile-edit"); press("profile-edit"); waitForTag("profile-displayName") }
    private fun NostrEvent.fields(): JsonObject = NostrEvent.json.parseToJsonElement(content).jsonObject
    private fun lastSaved() = relay.published.last()

    @Test fun aSaveChangesOnlyWhatWasEdited() {
        open()
        waitForText("Satoshi")
        waitForText("@sat  ·  example.com")
        waitForText("Hello")
        waitForText("sat@example.com")
        edit()
        tag("profile-displayName").performTextReplacement("Satoshi N")
        tag("profile-aboutField").performTextReplacement("")
        press("profile-save")
        toast(str(R.string.profile_saved))
        waitForTagText("profile-name", "Satoshi N")
        assertFalse(tagged("profile-displayName"))
        val e = lastSaved()
        assertTrue(e.verify() && e.pubkey == keys.pubkey && e.kind == 0)
        // Emptied, "about" is gone; the rest, even what this app has no field for, is as it was.
        assertEquals(old.fields() - "about" + ("display_name" to JsonPrimitive("Satoshi N")), e.fields().toMap())
    }

    // Reading none isn't reading an empty one: saving now would wipe it.
    @Test fun withoutTheProfileThereIsNothingToEdit() {
        relay.answers = false
        open()
        waitForText(str(R.string.profile_loadFailed), 20_000)
        assertTrue(disabled("profile-edit"))
        relay.answers = true
        tap(R.string.common_retry)
        waitForText("Satoshi")
        waitUntil { !textShown(str(R.string.profile_loadFailed)) }
        edit()
        assertTrue(relay.published.isEmpty())
    }

    @Test fun aSaveNoRelayTookKeepsTheDraftToTryAgain() {
        open()
        edit()
        tag("profile-username").performTextReplacement("new name")
        relay.accepts = false
        press("profile-save")
        waitForRes(R.string.profile_saveFailed)
        assertTrue(textShown("newname")) // still being edited, without the space a username can't have
        assertEquals("sat", c.session.nostrProfile.value?.name)
        relay.accepts = true
        waitForEnabled("profile-save")
        press("profile-save")
        toast(str(R.string.profile_saved))
        assertEquals("newname", c.session.nostrProfile.value?.name)
        assertEquals("newname", lastSaved().fields()["name"]!!.jsonPrimitive.content)
    }

    @Test fun aRelayStillOnTheOldOneDoesNotUndoTheSave() {
        open()
        edit()
        tag("profile-displayName").performTextReplacement("Newer")
        relay.lags = true
        press("profile-save")
        toast(str(R.string.profile_saved))
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.Default) { assertTrue(c.session.loadNostrProfile()) }
        waitForTagText("profile-name", "Newer")
    }

    @Test fun leavingTheEditChangesNothing() {
        open()
        edit()
        tag("profile-displayName").performTextReplacement("Oops")
        back()
        waitForTagText("profile-name", "Satoshi")
        assertTrue(tagged("profile-logout")) // back left the edit, not the page
        edit()
        assertTrue(textShown("Satoshi")) // and the draft is gone
        assertTrue(relay.published.isEmpty())
    }

    // Signed in with a passkey linked to the account: it can't sign for the account's own key.
    @Test fun aLinkedPasskeyIsToldItCannotEdit() {
        val primary = Keys.generate()
        instance.accountPubkey = primary.pubkey
        relay.profile = NostrEvent.sign(primary, 0, """{"name":"main"}""", emptyList())
        open()
        waitForTagText("profile-name", "main")
        waitForEnabled("profile-edit")
        press("profile-edit")
        waitForRes(R.string.profile_nostrOnly_title)
        assertFalse(tagged("profile-displayName"))
        press("modal-action")
        waitUntil { !textShown(str(R.string.profile_nostrOnly_title)) }
        assertTrue(relay.published.isEmpty())
    }

    // ---------- the photo ----------

    /** Answers the system photo picker with [uri] (null: closed without choosing). */
    private fun choose(uri: Uri?) {
        var asked: org.robolectric.shadows.ShadowActivity.IntentForResult? = null
        val activity = c.activityBridge.activity!!
        waitUntil { asked = shadowOf(activity).nextStartedActivityForResult ?: asked; asked != null }
        onActivity { shadowOf(activity).receiveResult(asked!!.intent, if (uri != null) Activity.RESULT_OK else Activity.RESULT_CANCELED, uri?.let { Intent().setData(it) }) }
    }

    private fun photo() = File.createTempFile("photo", ".png").apply {
        outputStream().use { Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }.let(Uri::fromFile)

    @Test fun aPhotoIsUploadedThenSavedWithTheProfile() {
        var refuse = true
        val uploads = CopyOnWriteArrayList<String>()
        instance.settings += "blossom_servers" to """["${instance.url}"]"""
        instance.answer = {
            if (it.path != "/upload") null
            else { uploads += it.auth.orEmpty(); if (refuse) instance.error(500, "down") else instance.ok("""{"url":"https://cdn.example.com/a.jpg"}""") }
        }
        open()
        kotlinx.coroutines.runBlocking { c.session.refreshSettings() } // the container's own fetch may have come before the test's
        edit()
        tag("profile-avatar").performClick()
        choose(null) // changed their mind
        assertFalse(tagged("crop-confirm"))
        tag("profile-avatar").performClick()
        choose(photo())
        waitForTag("crop-confirm")
        press("crop-cancel")
        waitUntil { !tagged("crop-confirm") }
        assertTrue(uploads.isEmpty())

        tag("profile-avatar").performClick()
        choose(photo())
        waitForTag("crop-confirm")
        press("crop-confirm")
        waitUntil { uploads.size == 1 }
        // It didn't arrive: saving now would quietly leave it out.
        waitUntil { disabled("profile-save") }
        refuse = false
        waitUntil { if (uploads.size == 1) tag("profile-avatar").performClick(); uploads.size == 2 } // tapped again: the same photo, not the picker
        assertNull(shadowOf(c.activityBridge.activity).nextStartedActivityForResult)
        waitForEnabled("profile-save")
        press("profile-save")
        toast(str(R.string.profile_saved))
        assertEquals("https://cdn.example.com/a.jpg", lastSaved().fields()["picture"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive("sat@example.com"), lastSaved().fields()["lud16"])
        assertFalse("banner" in lastSaved().fields())
        assertTrue(uploads.all { it.startsWith("Nostr ") })
    }

    @Test fun aFileThatIsNoImageSaysSo() {
        open()
        edit()
        tag("profile-cover").performClick()
        choose(Uri.fromFile(File.createTempFile("not", ".png").apply { writeText("nope") }))
        toast(str(R.string.profile_imageFailed))
        assertFalse(tagged("crop-confirm"))
        assertFalse(disabled("profile-save"))
    }
}
