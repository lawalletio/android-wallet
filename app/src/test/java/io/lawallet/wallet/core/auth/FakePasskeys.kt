package io.lawallet.wallet.core.auth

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
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import io.lawallet.wallet.core.nostr.NostrEvent
import io.lawallet.wallet.core.nostr.hexToBytes
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.util.Base64
import java.util.concurrent.Executor

/** Stands in for the system's passkeys: keeps what it was asked, and answers with [created] and [found] (cancelled, until set). */
class FakePasskeys : CredentialManager {
    val requests = mutableListOf<JsonObject>()
    var created: () -> String = { throw CreateCredentialCancellationException("x") }
    var found: () -> String = { throw GetCredentialCancellationException("x") }
    private fun json(s: String) = NostrEvent.json.parseToJsonElement(s).jsonObject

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

    companion object {
        /** What a passkey's PRF answers for the app's salt; never a real one's. */
        val PRF = "11".repeat(32).hexToBytes()
        val WITH_PRF = """{"prf":{"enabled":true,"results":{"first":"${Base64.getUrlEncoder().withoutPadding().encodeToString(PRF)}"}}}"""
        /** [handle] is the user handle as the provider sends it, base64url. */
        fun credential(ext: String = WITH_PRF, handle: String? = null) =
            """{"id":"cred-1","type":"public-key","response":{${handle?.let { "\"userHandle\":\"$it\"" }.orEmpty()}},"clientExtensionResults":$ext}"""
    }
}
