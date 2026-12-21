package io.lawallet.wallet.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ErrorKindTest {
    // regression: 57cf698 fix(diag): record the kind of a relay error, not its text
    @Test fun regression_57cf698_aRelayErrorIsRecordedByKindNeverByItsText() {
        mapOf(
            "Unable to resolve host \"relay.example\": No address associated with hostname" to "dns",
            "failed to connect to relay.example/192.0.2.1 (port 443) after 10000ms" to "connection",
            "relay closed (1012)" to "connection",
            "The wallet did not answer in time" to "timeout",
            "timeout" to "timeout",
            "Hostname relay.example not verified: certificate: sha256/x" to "tls",
            "whatever relay.example says" to "other",
        ).forEach { (text, kind) -> assertEquals(text, kind, errorKind(text)) }
    }
}
