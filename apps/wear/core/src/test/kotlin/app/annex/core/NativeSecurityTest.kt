package app.annex.core

import org.junit.Test
import org.junit.Assert.*
import org.junit.Assume.assumeTrue

class NativeSecurityTest {
    @Test fun jniAuthenticatedRoundtripAndReplay() {
        // Skipped, visibly in the report, when the host native library cannot be built.
        if(System.getProperty("annex.requireNative") == "true") assertTrue("Native library required for this verification run",NativeNoise.available)
        assumeTrue("Native library not built",NativeNoise.available)
        val secret = ByteArray(32) { 7 }; val pairing = "0123456789abcdef0123456789abcdef"
        PeerAuthenticator(true,secret,pairing).use { phone -> PeerAuthenticator(false,secret,pairing).use { watch ->
            watch.readHandshake(phone.writeHandshake()); phone.readHandshake(watch.writeHandshake())
            val ready = "{\"type\":\"SESSION_READY\",\"payload\":{\"deviceId\":\"synthetic\"}}".toByteArray()
            val p = phone.seal(ready); watch.open(0,p)
            phone.open(0,watch.seal(ready))
            val message = phone.seal("{\"type\":\"RESUME_QUERY\",\"payload\":{}}".toByteArray())
            assertTrue(watch.open(1,message).toString(Charsets.UTF_8).contains("RESUME_QUERY"))
            assertThrows(IllegalStateException::class.java) { watch.open(1,message) }
        } }
    }
}
