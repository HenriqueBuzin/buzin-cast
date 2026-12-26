package io.github.jqssun.airplay

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jqssun.airplay.bridge.LogListener
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/** Real Oboe streams on the emulator, with explicit post-close callback delivery. */
@RunWith(AndroidJUnit4::class)
class NativeOutputContractTest {
    private fun scenario(number: Int, log: LogListener? = null) {
        assumeTrue("Requires coverage JNI fixture", runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess)
        System.loadLibrary("airplay_native")
        try {
            assertEquals("output contracts passed", DebugCoverage.nativeOutputContracts(number, log))
        } finally { DebugCoverage.dump(InstrumentationRegistry.getInstrumentation().targetContext) }
    }
    @Test fun lateCallbacksDoNotReopenStoppedOrDestroyedOwners() = scenario(0)
    @Test fun postCloseRecoveryOpensAndStartsADifferentStream() = scenario(1)
    @Test fun invalidOutputFormatFailsStartupAndRecoveryWithoutLeavingAStream() = scenario(2)
    @Test fun debugPollingReturnsCachedUnderrunsWhileOutputIsLocked() = scenario(3)
    @Test fun losingTheStreamBeforeStartAllowsTheNextAutomaticBufferStartup() = scenario(4)
    @Test fun dataCallbackAppliesAttenuationAndMuteToSignedStereoSamples() = scenario(6)
    @Test fun diagnosticLogDescribesUnknownAndMmapBackendsAndKeepsCachedUnderruns() {
        val messages = CopyOnWriteArrayList<String>()
        scenario(5, object : LogListener {
            override fun onLog(msg: String) { messages.add(msg) }
        })
        val backends = messages.filter { it.startsWith("Oboe out:") }
            .map { it.substringBefore(", buffer=") }
        assertEquals(listOf(
            "Oboe out: ?, mmap=no",
            "Oboe out: AAudio, mmap=yes",
            "Oboe out: AAudio, mmap=no",
            "Oboe out: AAudio (low-latency), mmap=yes",
            "Oboe out: AAudio (low-latency), mmap=no",
        ), backends)
    }
}
