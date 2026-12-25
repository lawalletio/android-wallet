package io.lawallet.wallet.app

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.Signature
import android.content.pm.SigningInfo
import androidx.test.core.app.ApplicationProvider
import io.lawallet.wallet.app.Updater.State
import io.lawallet.wallet.app.Updater.Via
import io.lawallet.wallet.core.nostr.toHex
import io.lawallet.wallet.testing.TestContainer.localOnlyHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSigningInfo
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

/** The in-app update: only our own, newer, untouched APK reaches Android's installer, and never on a Play install. */
@RunWith(RobolectricTestRunner::class)
class SelfUpdateTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val apk = "not a real apk, the package manager is a fake".toByteArray()
    private val apkName = "lawallet-999.0.0-universal.apk"
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).toHex()

    // What GitHub serves; a test changes what it's about.
    private var sums: String? = "${sha(apk)}  $apkName\n"
    private var tag = "v999.0.0"
    private var served = apk
    private var down = false
    private val asked = CopyOnWriteArrayList<String>()
    private val http = localOnlyHttp().newBuilder().apply {
        interceptors().add(0) { chain ->
            val url = chain.request().url
            asked += url.toString()
            if (down) throw IOException("offline")
            val asset = { name: String -> """{"name":"$name","size":${served.size},"browser_download_url":"https://github.com/download/$name"}""" }
            val body = when {
                url.host == "api.github.com" -> """{"tag_name":"$tag","html_url":"https://github.com/releases/$tag","assets":[${listOfNotNull(apkName, sums?.let { "SHA256SUMS.txt" }).joinToString { asset(it) }}]}""".toByteArray()
                url.encodedPath.endsWith("SHA256SUMS.txt") -> sums!!.toByteArray()
                else -> served
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body.toResponseBody("application/octet-stream".toMediaType())).build()
        }
    }.build()

    private val ours = Signature("aa01")
    private fun signed(by: Signature?) = Shadow.newInstanceOf(SigningInfo::class.java).also { if (by != null) Shadow.extract<ShadowSigningInfo>(it).setSignatures(arrayOf(by)) }
    private fun candidate(name: String = app.packageName, code: Long = 2_000, signer: Signature? = ours) = PackageInfo().apply {
        packageName = name; longVersionCode = code; signingInfo = signed(signer)
    }
    private fun downloaded(info: PackageInfo?) = info?.let { shadowOf(app.packageManager).setPackageArchiveInfo(File(app.cacheDir, "updates/$apkName").path, it) }
    private fun sessions() = app.packageManager.packageInstaller.mySessions.size

    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).create().get() }
    private lateinit var updater: Updater

    @Before fun installed() {
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).apply { longVersionCode = 1_000; signingInfo = signed(ours) }
        // Created on first use without a lock: made by the update and the test at once, each gets its own, with its own sessions.
        app.packageManager.packageInstaller
    }

    private fun check(selfUpdate: Boolean = true): State {
        updater = Updater(app, http, selfUpdate)
        runBlocking { updater.checkNow() }
        return updater.state.value
    }

    /** Taps "Download and install" and waits for how it ends. */
    private fun update(): State {
        assertEquals(State.Available("999.0.0", Via.DOWNLOAD), check())
        updater.start(activity, CoroutineScope(Dispatchers.Default))
        eventually { updater.state.value.let { it is State.Failed || it is State.Installing && sessions() > 0 } }
        return updater.state.value
    }

    private fun refused(why: String) {
        val s = update()
        assertTrue("$s", s is State.Failed && why in s.reason)
        assertEquals("nothing reaches the installer", 0, sessions())
        // Asked again, the update is still offered.
        runBlocking { updater.checkNow() }
        assertEquals(State.Available("999.0.0", Via.DOWNLOAD), updater.state.value)
    }

    @Test fun ourOwnNewerApkIsHandedToTheInstaller() {
        downloaded(candidate())
        assertEquals(State.Installing, update())
        assertEquals(1, sessions())
        assertEquals(app.packageName, app.packageManager.packageInstaller.mySessions.single().appPackageName)
    }

    @Test fun aDownloadThatWasChangedIsRefused() {
        downloaded(candidate())
        served = apk + 1
        refused("checksum mismatch")
    }

    @Test fun anApkTheReleaseDoesNotListIsRefused() {
        downloaded(candidate())
        sums = "${sha(apk)}  another.apk\n"
        refused("missing from SHA256SUMS.txt")
    }

    @Test fun anApkSignedBySomeoneElseIsRefused() {
        downloaded(candidate(signer = Signature("bb02")))
        refused("isn't signed by LaWallet's key")
    }

    @Test fun anUnsignedApkIsRefused() {
        downloaded(candidate(signer = null))
        refused("isn't signed by LaWallet's key")
    }

    @Test fun anotherAppIsRefused() {
        downloaded(candidate(name = "com.example.other"))
        refused("a different app")
    }

    @Test fun anOlderOrEqualBuildIsRefused() {
        downloaded(candidate(code = 1_000))
        refused("isn't newer")
    }

    @Test fun whatIsNoApkIsRefused() = refused("isn't a valid APK")

    @Test fun offlineItSaysSoAndCanTryAgain() {
        downloaded(candidate())
        assertEquals(State.Available("999.0.0", Via.DOWNLOAD), check())
        down = true
        updater.start(activity, CoroutineScope(Dispatchers.Default))
        eventually { updater.state.value is State.Failed }
        assertEquals(0, sessions())
        down = false
        runBlocking { updater.checkNow() }
        updater.start(activity, CoroutineScope(Dispatchers.Default))
        eventually { sessions() == 1 }
    }

    // ---------- the other ways an app gets here ----------

    // Play's rules forbid it: an app it installed must never fetch an APK, whatever the build.
    @Test fun anAppInstalledByPlayNeverAsksGithub() {
        shadowOf(app.packageManager).setInstallSourceInfo(app.packageName, "com.android.vending", "com.android.vending")
        updater = Updater(app, http, selfUpdate = true)
        assertTrue(updater.fromPlay)
        val check = Thread { runBlocking { updater.checkNow() } }.apply { isDaemon = true; start() }
        // Play isn't there to answer in a test: whether it fails or waits, nothing else is asked.
        check.join(2_000)
        updater.start(activity, CoroutineScope(Dispatchers.Default))
        assertFalse("${updater.state.value}", updater.state.value is State.Available)
        assertTrue("$asked", asked.isEmpty())
        assertEquals(0, sessions())
    }

    @Test fun aBuildThatMayNotInstallOpensTheReleasePage() {
        assertEquals(State.Available("999.0.0", Via.RELEASE_PAGE), check(selfUpdate = false))
        updater.start(activity, CoroutineScope(Dispatchers.Default))
        val opened = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW to "https://github.com/releases/v999.0.0", opened.action to opened.dataString)
        assertTrue("$asked", asked.none { "/download/" in it })
    }

    @Test fun anOlderReleaseIsNotOffered() {
        tag = "v0.0.0"
        assertEquals(State.UpToDate, check())
        updater.start(activity, CoroutineScope(Dispatchers.Default)) // nothing to start
        assertEquals(1, asked.size)
    }

    // ---------- Android's answer ----------

    @Test fun androidsAnswerDecidesWhatIsShown() {
        check()
        updater.onInstallStatus(PackageInstaller.STATUS_PENDING_USER_ACTION, null, Intent("confirm"))
        shadowOf(app).nextStartedActivity.let { assertTrue(it.action == "confirm" && it.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0) }
        // Turned down: offered again, not an error.
        updater.onInstallStatus(PackageInstaller.STATUS_FAILURE_ABORTED, "User rejected", null)
        assertEquals(State.Available("999.0.0", Via.DOWNLOAD), updater.state.value)
        updater.onInstallStatus(PackageInstaller.STATUS_FAILURE_STORAGE, "no space at https://10.0.0.7/x", null)
        assertEquals(State.Failed("no space at [redacted]"), updater.state.value)
        updater.onInstallStatus(PackageInstaller.STATUS_SUCCESS, null, null)
        assertEquals(State.UpToDate, updater.state.value)
        assertNull(shadowOf(app).nextStartedActivity)
    }
}
