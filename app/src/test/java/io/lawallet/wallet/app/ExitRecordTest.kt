package io.lawallet.wallet.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExitRecordTest {
    private fun exit(reason: String, importance: Int) = Diagnostics.ExitRecord(0, reason, importance, 0, 0, "", "")

    @Test
    fun `a cached app killed for memory is not a problem, a running one is`() {
        assertFalse(exit("low_memory", 400).abnormal)
        assertTrue(exit("low_memory", 125).abnormal) // payment listener running
        assertTrue(exit("low_memory", 300).abnormal)
        assertTrue(exit("other", 400).abnormal)
        assertFalse(exit("user_requested", 100).abnormal)
    }
}
