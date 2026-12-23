package io.lawallet.wallet.core.store

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.lawallet.wallet.testing.FakeAndroidKeyStore
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.security.KeyStore
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class SecretStoreRaceTest {
    // regression: 9ac2b8f fix(store): create the device key only once
    @Test fun regression_9ac2b8f_firstUsesAtTheSameTimeShareOneKey() {
        FakeAndroidKeyStore.install()
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(50) {
                keys.deleteEntry("lawallet-signer-key") // as on a fresh install
                val start = CyclicBarrier(8)
                val blobs = (0 until 8).map { i -> pool.submit(Callable { start.await(); SecretStore.encrypt("s$i") }) }.map { it.get() }
                blobs.forEachIndexed { i, blob -> assertEquals("s$i", SecretStore.decrypt(blob)) }
            }
        } finally { pool.shutdownNow() }
    }
}
