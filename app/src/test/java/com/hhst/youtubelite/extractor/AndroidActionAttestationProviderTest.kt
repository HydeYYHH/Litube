package com.hhst.youtubelite.extractor

import com.liskovsoft.youtubeapi.videoinfo.V2.ActionAttestationChallenge
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AndroidActionAttestationProviderTest {
    @Test fun theSnapshotReceivesOnlyTheOperationBindingAndCannotUseTransport() {
        val binding = "operation-\"binding\\with\nline"
        var evaluated = 0
        val runtime = RecordingRuntime { code, context ->
            evaluated++
            assertEquals("", context.session.cookies(YoutubeSessionProvider.ORIGIN))
            assertFalse(context.session.requestContext?.signedIn == true)
            try {
                context.get(YoutubeSessionProvider.ORIGIN, emptyMap())
                fail("Javascript tasks must not have HTTP transport")
            } catch (expected: IOException) {
                assertEquals("ACTION_ATTESTATION_TRANSPORT_FORBIDDEN", expected.message)
            }
            if (code.startsWith("WebAction.snapshot(")) {
                val input = Json.parseToJsonElement(code.removePrefix("WebAction.snapshot(").removeSuffix(")")).jsonObject
                assertEquals(binding, input.getValue("contentBinding").jsonObject.getValue("atr_challenge").jsonPrimitive.content)
                assertEquals("trayride", input.getValue("globalName").jsonPrimitive.content)
                "bound-proof"
            } else "loaded"
        }
        val provider = AndroidActionAttestationProvider(HeavyJsGate(), { it == 7L }, {
            assertEquals("operation-UA", it)
            runtime
        }, { "bundled-runtime" })
        assertEquals("bound-proof", provider.snapshot(challenge(binding)))
        assertEquals(3, evaluated)
        assertTrue(runtime.closed)
    }

    @Test fun anObsoleteOperationDoesNotCreateARenderer() {
        var created = false
        val provider = AndroidActionAttestationProvider(HeavyJsGate(), { false }, {
            created = true
            RecordingRuntime { _, _ -> "unexpected" }
        }, { "bundled-runtime" })
        expectCancelled { provider.snapshot(challenge()) }
        assertFalse(created)
    }

    @Test fun aSessionChangeDuringInitializationClosesTheRendererBeforeSnapshot() {
        val generation = AtomicLong(7)
        var calls = 0
        val runtime = RecordingRuntime { _, _ -> calls++; generation.incrementAndGet(); "loaded" }
        val provider = AndroidActionAttestationProvider(HeavyJsGate(), { it == generation.get() }, { runtime }, { "bundled-runtime" })
        expectCancelled { provider.snapshot(challenge()) }
        assertEquals(1, calls)
        assertTrue(runtime.closed)
    }

    @Test fun aLateProofCannotEscapeAfterAnAccountChangeAndFailureClosesTheRenderer() {
        val generation = AtomicLong(7)
        val runtime = RecordingRuntime { code, _ ->
            if (code.startsWith("WebAction.snapshot(")) { generation.incrementAndGet(); "late-proof" } else "loaded"
        }
        val provider = AndroidActionAttestationProvider(HeavyJsGate(), { it == generation.get() }, { runtime }, { "bundled-runtime" })
        expectCancelled { provider.snapshot(challenge()) }
        assertTrue(runtime.closed)

        val broken = RecordingRuntime { _, _ -> throw IOException("JS_RUNTIME_FAILURE") }
        val failing = AndroidActionAttestationProvider(HeavyJsGate(), { true }, { broken }, { "bundled-runtime" })
        try { failing.snapshot(challenge()); fail("Runtime failure must be visible") }
        catch (expected: IOException) { assertEquals("JS_RUNTIME_FAILURE", expected.message) }
        assertTrue(broken.closed)
    }

    @Test fun reusableRuntimeCachesBundleAndSkipsRedundantEvaluationsAcrossActions() {
        var created = 0
        var bundleReads = 0
        var evals = 0
        val runtimes = mutableListOf<RecordingRuntime>()
        val provider = AndroidActionAttestationProvider(
            HeavyJsGate(),
            { true },
            {
                created++
                RecordingRuntime { code, _ ->
                    evals++
                    if (code.startsWith("WebAction.snapshot(")) "proof-$evals" else "loaded"
                }.also(runtimes::add)
            },
            { bundleReads++; "bundled-runtime" },
            reuseRuntime = true,
        )
        assertEquals("proof-3", provider.snapshot(challenge("a")))
        assertEquals("proof-4", provider.snapshot(challenge("b")))
        assertEquals("proof-5", provider.snapshot(challenge("c")))
        assertEquals(1, created)
        assertEquals(1, bundleReads)
        assertEquals(5, evals) // 1 bundle + 1 interpreter + 3 snapshots
        assertFalse(runtimes.single().closed)
    }

    @Test fun asyncCompletionRunsDeferredTaskOnlyForCurrentGeneration() {
        val generation = AtomicLong(7)
        val latch = CountDownLatch(1)
        val provider = AndroidActionAttestationProvider(
            HeavyJsGate(),
            { it == generation.get() },
            { RecordingRuntime { _, _ -> "ok" } },
            { "bundled-runtime" },
            asyncCompletion = true,
        )
        assertFalse(provider.scheduleAsync(6L) { fail("Stale generation must not schedule") })
        assertTrue(provider.scheduleAsync(7L) { latch.countDown() })
        assertTrue(latch.await(5, TimeUnit.SECONDS))
    }

    private fun challenge(binding: String = "operation-binding") = ActionAttestationChallenge(
        "operation-program", "trayride", "operation-interpreter", mapOf("atr_challenge" to binding), "operation-UA", 7,
    )

    private fun expectCancelled(action: () -> Unit) {
        try { action(); fail("An obsolete operation must be cancelled") }
        catch (expected: IOException) { assertEquals("SESSION_CHANGED_OR_CANCELLED", expected.message) }
    }

    private class RecordingRuntime(private val evaluate: (String, ExtractionContext) -> String) : JavascriptRuntime {
        override val version = "controlled"
        var closed = false
        override fun evaluate(code: String, timeoutMs: Long, context: ExtractionContext) = evaluate(code, context)
        override fun close() { closed = true }
    }
}
