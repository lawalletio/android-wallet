package io.lawallet.wallet.core.auth

import android.app.Activity
import android.app.Application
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

    private val provider = FakePasskeys()
    private val requests get() = provider.requests
    private var created by provider::created
    private var found by provider::found

    private fun json(s: String) = NostrEvent.json.parseToJsonElement(s).jsonObject
    private operator fun JsonElement.get(vararg path: String): JsonElement? = path.fold(this as JsonElement?) { e, k -> (e as? JsonObject)?.get(k) }

    private val activity = Robolectric.buildActivity(Activity::class.java).get()
    private val prf64 = Base64.getUrlEncoder().withoutPadding().encodeToString(FakePasskeys.PRF)
    private fun credential(ext: String) = FakePasskeys.credential(ext)
    private val withPrf = FakePasskeys.WITH_PRF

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
        assertEquals(PasskeyPrf.deriveSecretHex(FakePasskeys.PRF) to "cred-1", id.secretHex to id.credentialId)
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
        val keys = Keys.fromHex(PasskeyPrf.deriveSecretHex(FakePasskeys.PRF))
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

    // regression: b340a1d fix(auth): say what a new passkey's proof is for
    @Test fun regression_b340a1d_theProofSaysWhatItsFor() = runBlocking {
        created = { credential(withPrf) }
        passkeys().register(activity, null, authenticated = false)
        val proof = NostrEvent.json.decodeFromString(NostrEvent.serializer(), json(verified().single().body)["proof"].toString())
        assertEquals("lawallet:register-passkey", proof.content)
        assertEquals(listOf(listOf("challenge", CHALLENGE)), proof.tags) // no relay tag: a relay could have collected that one
    }

    // regression: 6046492 fix(auth): refuse passkeys that do not derive a LaWallet key
    // The handles of lawallet-nwc's passkey-key-mode-vectors.json. Deriving from any of the refused ones opens an empty account.
    @Test fun regression_6046492_onlyAPasskeyThatDerivesOurKeyLogsIn() = runBlocking {
        val p = passkeys()
        suspend fun login() = runCatching { p.authenticate(activity) }.let { it.getOrNull()?.secretHex ?: kindOf(it) }
        fun b64(hex: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(hex.hexToBytes())
        val key = PasskeyPrf.deriveSecretHex(FakePasskeys.PRF)
        listOf(
            null,
            "4e504b010102ffeeddccbbaa99887766554433221100", // LaWallet's own
            "33663262386331652d396434612d346537622d623563322d316136663065386437633934", // from before handles were tagged: a UUID
        ).forEach { h ->
            found = { FakePasskeys.credential(handle = h?.let(::b64)) }
            assertEquals(h, key, login())
        }
        listOf(
            "4e504b01010100112233445566778899aabbccddeeff", // another way of deriving
            "4e504b01010500000000000000000000000000000000",
            "4e504b010279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798", // an imported key
            "79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798",
            "4e504b1111111111111111111111111111111111111111111111111111111111",
            "03abababababababababababababababababababababababababababababababab",
            "4e504b02010000000000000000000000000000000000", // versions and sizes nobody defined
            "4e504b02000000000000000000000000000000000000",
            "4e504b010101000000000000000000000000000000",
            "4e504b010279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f817",
        ).forEach { h ->
            found = { FakePasskeys.credential(handle = b64(h)) }
            assertEquals(h, "foreign", login())
        }
        found = { FakePasskeys.credential(handle = "not base64!") }
        assertEquals("foreign", login())
        // Said as what it is, even by a provider that derives nothing.
        found = { FakePasskeys.credential("{}", b64("79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")) }
        assertEquals("foreign", login())
    }

    // Many providers only say "enabled" when creating: the key comes from asking the same passkey again.
    @Test fun aProviderThatDerivesNothingWhileCreatingIsAskedAgain() = runBlocking {
        created = { credential("""{"prf":{"enabled":true}}""") }
        found = { credential(withPrf) }
        assertEquals(PasskeyPrf.deriveSecretHex(FakePasskeys.PRF), passkeys().register(activity, null, authenticated = false).secretHex)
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
