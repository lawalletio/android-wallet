package io.lawallet.wallet.core.auth

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.CancellationSignal
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CreateCredentialRequest
import androidx.credentials.CreateCredentialResponse
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialManagerCallback
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PrepareGetCredentialResponse
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialException
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.lawallet.wallet.core.api.LaWalletApi
import io.lawallet.wallet.core.nostr.Keys
import io.lawallet.wallet.core.nostr.NostrEvent
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.testing.FakeInstance
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import java.util.Base64
import java.util.concurrent.Executor
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialNoCreateOptionException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.domerrors.InvalidStateError
import androidx.credentials.exceptions.domerrors.NotAllowedError
import androidx.credentials.exceptions.domerrors.SecurityError
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import org.junit.Assert.assertEquals
import org.junit.Test

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class PasskeysTest {
    private fun kind(e: Exception) = Passkeys.translate(e).kind

    @Test fun mapsByTypeNotClassName() {
        assertEquals("cancelled", kind(GetCredentialCancellationException("x")))
        assertEquals("cancelled", kind(CreateCredentialCancellationException("x")))
        assertEquals("cancelled", kind(GetPublicKeyCredentialDomException(NotAllowedError(), "timed out")))
        assertEquals("no-credential", kind(NoCredentialException("x")))
        assertEquals("duplicate", kind(CreatePublicKeyCredentialDomException(InvalidStateError(), "excluded")))
        assertEquals("rp", kind(CreatePublicKeyCredentialDomException(SecurityError(), "rp id")))
        assertEquals("unsupported", kind(CreateCredentialNoCreateOptionException("x")))
        assertEquals("failed", kind(GetCredentialUnknownException("boom")))
        assertEquals("boom", Passkeys.translate(GetCredentialUnknownException("boom")).message)
    }

    // From here on, a fake provider stands in for the system's (Credential Manager needs a device with a passkey in it):
    // what the app asks it for, what it derives from the answer, and what it tells the server.
    private val instance = FakeInstance()
    @After fun stop() = instance.close()

    private val requests = mutableListOf<JsonObject>()
    private var created: () -> String = { throw CreateCredentialCancellationException("x") }
    private var found: () -> String = { throw GetCredentialCancellationException("x") }

    private val provider = object : CredentialManager {
        override fun createCredentialAsync(
            context: Context, request: CreateCredentialRequest, cancellationSignal: CancellationSignal?, executor: Executor,
            callback: CredentialManagerCallback<CreateCredentialResponse, CreateCredentialException>,
        ) {
            requests += json((request as CreatePublicKeyCredentialRequest).requestJson)
            val r = try { created() } catch (e: CreateCredentialException) { return callback.onError(e) }
            callback.onResult(CreatePublicKeyCredentialResponse(r))
        }
        override fun getCredentialAsync(
            context: Context, request: GetCredentialRequest, cancellationSignal: CancellationSignal?, executor: Executor,
            callback: CredentialManagerCallback<GetCredentialResponse, GetCredentialException>,
        ) {
            requests += json((request.credentialOptions.single() as GetPublicKeyCredentialOption).requestJson)
            val r = try { found() } catch (e: GetCredentialException) { return callback.onError(e) }
            callback.onResult(GetCredentialResponse(PublicKeyCredential(r)))
        }
        override fun getCredentialAsync(
            context: Context, pendingGetCredentialHandle: PrepareGetCredentialResponse.PendingGetCredentialHandle, cancellationSignal: CancellationSignal?,
            executor: Executor, callback: CredentialManagerCallback<GetCredentialResponse, GetCredentialException>,
        ) = throw UnsupportedOperationException()
        override fun prepareGetCredentialAsync(
            request: GetCredentialRequest, cancellationSignal: CancellationSignal?, executor: Executor,
            callback: CredentialManagerCallback<PrepareGetCredentialResponse, GetCredentialException>,
        ) = throw UnsupportedOperationException()
        override fun clearCredentialStateAsync(
            request: ClearCredentialStateRequest, cancellationSignal: CancellationSignal?, executor: Executor,
            callback: CredentialManagerCallback<Void?, ClearCredentialException>,
        ) = throw UnsupportedOperationException()
        override fun createSettingsPendingIntent() = throw UnsupportedOperationException()
    }

    private fun json(s: String) = NostrEvent.json.parseToJsonElement(s).jsonObject
    private operator fun JsonElement.get(vararg path: String): JsonElement? = path.fold(this as JsonElement?) { e, k -> (e as? JsonObject)?.get(k) }

    private val activity = Robolectric.buildActivity(Activity::class.java).get()
    /** What a passkey's PRF answers for the app's salt; never a real one's. */
    private val prf = "11".repeat(32).hexToBytes()
    private val prf64 = Base64.getUrlEncoder().withoutPadding().encodeToString(prf)
    private fun credential(ext: String) = """{"id":"cred-1","type":"public-key","response":{},"clientExtensionResults":$ext}"""
    private val withPrf = """{"prf":{"enabled":true,"results":{"first":"$prf64"}}}"""

    private fun passkeys(verify: (FakeInstance.Req) -> MockResponse = { instance.ok("{}") }): Passkeys {
        instance.answer = {
            when (it.path) {
                "/api/auth/passkey/registration/options" -> instance.ok("""{"options":{"challenge":"$CHALLENGE","rp":{"id":"wallet.example"},"user":{"id":"dQ","name":"me","displayName":"Me"},"extensions":{"credProps":true}}}""")
                "/api/auth/passkey/registration/verify" -> verify(it)
                else -> null
            }
        }
        instance.start()
        val api = LaWalletApi(instance.url, OkHttpClient(), { null }, object : LaWalletApi.TokenStore {
            override fun load(): String? = null
            override fun save(token: String?) = Unit
        })
        return Passkeys({ api }, { "wallet.example" }) { provider }
    }

    private fun kindOf(r: Result<*>) = (r.exceptionOrNull() as? PasskeyException)?.kind
    private fun verified() = instance.requests.filter { it.path.endsWith("/verify") }

    @Test fun loggingInDerivesTheWebsKeyWithoutTellingAnyone() = runBlocking {
        found = { credential(withPrf) }
        val id = passkeys().authenticate(activity)
        assertEquals(PasskeyPrf.deriveSecretHex(prf) to "cred-1", id.secretHex to id.credentialId)
        val asked = requests.single()
        assertEquals("wallet.example", asked["rpId"]!!.jsonPrimitive.content)
        assertEquals("required", asked["userVerification"]!!.jsonPrimitive.content)
        assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(PasskeyPrf.salt()), asked["extensions", "prf", "eval", "first"]!!.jsonPrimitive.content)
        assertTrue(instance.requests.isEmpty())
    }

    @Test fun aPasskeyThatDerivesNoKeyIsNoLogin() = runBlocking {
        val p = passkeys()
        found = { credential("{}") }
        assertEquals("prf-unsupported", kindOf(runCatching { p.authenticate(activity) }))
        found = { throw GetCredentialCancellationException("x") }
        assertEquals("cancelled", kindOf(runCatching { p.authenticate(activity) }))
    }

    @Test fun registeringProvesTheKeyAndNeverSendsWhatItsDerivedFrom() = runBlocking {
        created = { credential(withPrf) }
        val id = passkeys().register(activity, "Phone", authenticated = false)
        val keys = Keys.fromHex(PasskeyPrf.deriveSecretHex(prf))
        assertEquals(keys.secretHex, id.secretHex)
        assertEquals("true", requests.single()["extensions", "credProps"]!!.jsonPrimitive.content) // the server's own are kept

        val sent = verified().single().body
        assertFalse(sent, prf64 in sent || keys.secretHex in sent || keys.nsec in sent)
        val body = json(sent)
        assertEquals("""{"prf":{"enabled":true}}""", body["credential", "clientExtensionResults"].toString())
        assertEquals(keys.pubkey, body["pubkey"]!!.jsonPrimitive.content)
        val proof = NostrEvent.json.decodeFromString(NostrEvent.serializer(), body["proof"].toString())
        assertTrue(proof.verify())
        assertEquals(keys.pubkey to CHALLENGE, proof.pubkey to proof.tag("challenge"))
    }

    // Many providers only say "enabled" when creating: the key comes from asking the same passkey again.
    @Test fun aProviderThatDerivesNothingWhileCreatingIsAskedAgain() = runBlocking {
        created = { credential("""{"prf":{"enabled":true}}""") }
        found = { credential(withPrf) }
        assertEquals(PasskeyPrf.deriveSecretHex(prf), passkeys().register(activity, null, authenticated = false).secretHex)
        assertEquals("cred-1", requests.last()["allowCredentials"]!!.jsonArray.single()["id"]!!.jsonPrimitive.content)
        assertEquals(1, verified().size)
    }

    @Test fun nothingIsRegisteredWithoutAKeyOrTheUsersYes() = runBlocking {
        val p = passkeys()
        created = { credential("""{"prf":{"enabled":false}}""") }
        assertEquals("prf-unsupported", kindOf(runCatching { p.register(activity, null, authenticated = false) }))
        created = { throw CreateCredentialCancellationException("x") }
        assertEquals("cancelled", kindOf(runCatching { p.register(activity, null, authenticated = false) }))
        assertTrue(verified().isEmpty())
    }

    @Test fun aPasskeyTheServerRefusesIsNoLogin() = runBlocking {
        val p = passkeys { instance.error(409, "Already registered") }
        created = { credential(withPrf) }
        val r = runCatching { p.register(activity, null, authenticated = false) }
        assertEquals("server" to "Already registered", kindOf(r) to r.exceptionOrNull()?.message)
        instance.offline = true
        requests.clear()
        assertEquals("server", kindOf(runCatching { p.register(activity, null, authenticated = false) }))
        assertTrue(requests.isEmpty()) // no challenge, so the provider isn't even opened
    }

    private companion object { const val CHALLENGE = "Y2hhbGxlbmdl" }
}
