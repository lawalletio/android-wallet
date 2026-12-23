package io.lawallet.wallet.ui.screens

import android.app.Application
import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.lawallet.wallet.app.AppContainer
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.ui.LocalContainer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A payment that outlives the screen that started it. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class AppSendTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val rule = createAndroidComposeRule<FragmentActivity>()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() { shadowOf(context.packageManager).addActivityIfNotPresent(android.content.ComponentName(context, FragmentActivity::class.java)) }
    }).around(rule)
    private val instance = FakeInstance().start()
    private val c: AppContainer = TestContainer.create(context, instance)
    @After fun stop() { c.scope.cancel(); instance.close() }

    // regression: 31c765c fix(send): finish onchain and USDT sends on the app's scope and keep their result
    // A screen recreated mid-send forgot the payment: it offered to pay again, and never said how the first one ended.
    @Test fun regression_31c765c_aRecreatedScreenFindsItsPaymentAndItsResult() {
        val answer = CompletableDeferred<String>()
        val ends = mutableListOf<Result<String>>()
        lateinit var send: AppSend<String>
        val tester = StateRestorationTester(rule)
        tester.setContent {
            CompositionLocalProvider(LocalContainer provides c, LocalActivity provides rule.activity) { send = rememberAppSend { ends += it } }
        }
        rule.runOnIdle { send.start(1) { answer.await() } }
        rule.waitUntil { send.busy }
        tester.emulateSavedInstanceStateRestore()
        rule.waitForIdle()
        assertTrue("still paying", send.busy)
        assertTrue(ends.isEmpty())
        answer.complete("txid")
        rule.waitUntil { ends.isNotEmpty() }
        rule.waitForIdle()
        assertEquals(listOf(Result.success("txid")), ends)
        assertTrue(!send.busy && c.flow.sends.value.isEmpty())
    }
}
