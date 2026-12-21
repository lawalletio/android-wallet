package io.lawallet.wallet.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates baseline-prof.txt and startup-prof.txt in app/src/release/generated/baselineProfiles:
 *   ./gradlew :app:generateReleaseBaselineProfile
 * Ahead-of-time compiles startup, onboarding and the logged-in screens so first uses don't run in the
 * interpreter/JIT (less jank, faster cold start). Library profiles (Compose etc.) merge in too.
 * The login goes to [FakeInstance] with a throwaway key: no real instance or account is involved.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class BaselineProfileGenerator {
    @get:Rule val rule = BaselineProfileRule()
    @get:Rule val instance = FakeInstance()

    /**
     * Startup only: R8 lays these classes out first in the dex, so a profile of every screen would defeat it.
     * ponytail: covers the logged-out landing; add a cold start into Home (a kept session) to cover returning users.
     */
    @Test
    fun startup() = rule.collect(packageName = targetPackage, includeInStartupProfile = true) {
        startToLanding()
    }

    @Test
    fun generate() = rule.collect(packageName = targetPackage, includeInStartupProfile = false) {
        startToLanding()
        onboardingJourney()
        loggedInJourney()
    }
}
