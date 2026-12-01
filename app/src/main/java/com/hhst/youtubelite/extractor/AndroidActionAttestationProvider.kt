package com.hhst.youtubelite.extractor

import android.app.ActivityManager
import android.content.Context
import com.hhst.youtubelite.core.WebViewTimerOccupancy
import com.hhst.youtubelite.core.WebViewTimerOwner
import com.liskovsoft.youtubeapi.videoinfo.V2.ActionAttestationChallenge
import com.liskovsoft.youtubeapi.videoinfo.V2.ActionAttestationProvider
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Runs one operation-bound BotGuard snapshot; the core owns challenge and proof transport. */
class AndroidActionAttestationProvider internal constructor(
    private val gate: HeavyJsGate,
    private val isCurrent: (Long) -> Boolean,
    private val runtimeFactory: (String) -> JavascriptRuntime,
    private val bundle: () -> String,
    private val reuseRuntime: Boolean = false,
    private val lowRam: Boolean = false,
    private val asyncCompletion: Boolean = false,
    private val asyncTransportProvider: ((Long) -> HttpClient?)? = null,
) : ActionAttestationProvider {
    constructor(
        context: Context,
        gate: HeavyJsGate,
        isCurrent: (Long) -> Boolean,
        timers: WebViewTimerOccupancy = WebViewTimerOccupancy.NOOP,
        asyncTransportProvider: ((Long) -> HttpClient?)? = null,
    ) : this(
        gate,
        isCurrent,
        { userAgent -> HiddenJavascriptRuntime(context.applicationContext, timers, WebViewTimerOwner.POTOKEN, userAgent) },
        { context.applicationContext.assets.open("potoken/bgutils.js").bufferedReader().use { it.readText() } },
        reuseRuntime = true,
        lowRam = context.applicationContext.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true,
        asyncCompletion = true,
        asyncTransportProvider = asyncTransportProvider,
    )

    private val stateLock = Any()
    @Volatile private var cachedBundle: String? = null
    private var warmRuntime: JavascriptRuntime? = null
    private var warmUserAgent: String? = null
    private var warmGeneration: Long = Long.MIN_VALUE
    private var warmInterpreter: String? = null
    private var lastUsedMs: Long = 0L
    private val reaper by lazy {
        Executors.newSingleThreadScheduledExecutor {
            Thread(it, "youtube-attest-idle").apply { isDaemon = true }
        }.also { exec ->
            exec.scheduleWithFixedDelay({
                val expired = synchronized(stateLock) {
                    if (warmRuntime != null && System.currentTimeMillis() - lastUsedMs >= RUNTIME_IDLE_MS) {
                        clearWarmLocked()
                    } else null
                }
                expired?.let { runCatching { it.close() } }
            }, 60, 60, TimeUnit.SECONDS)
        }
    }

    private fun bundleSource(): String = cachedBundle ?: synchronized(stateLock) {
        cachedBundle ?: bundle().also { cachedBundle = it }
    }

    private fun clearWarmLocked(): JavascriptRuntime? {
        val old = warmRuntime
        warmRuntime = null
        warmUserAgent = null
        warmGeneration = Long.MIN_VALUE
        warmInterpreter = null
        return old
    }

    private val prewarmExecutor by lazy {
        Executors.newSingleThreadExecutor {
            Thread(it, "youtube-attest-prewarm").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        }
    }

    private val asyncExecutor by lazy {
        Executors.newSingleThreadExecutor {
            Thread(it, "youtube-attest-async").apply { isDaemon = true }
        }
    }

    override fun scheduleAsync(generation: Long, task: () -> Unit): Boolean {
        if (!asyncCompletion || !isCurrent(generation)) return false
        return runCatching {
            asyncExecutor.execute {
                if (!isCurrent(generation)) return@execute
                runCatching { task() }
            }
            true
        }.getOrDefault(false)
    }

    override fun asyncTransport(generation: Long): HttpClient? =
        if (isCurrent(generation)) asyncTransportProvider?.invoke(generation) else null

    /** Speculatively boots the isolated WebView and evaluates `bgutils.js` during Watch idle time so the first signed-in write avoids 700-1500 ms cold WebView startup. */
    fun prewarm(userAgent: String, generation: Long) {
        if (!reuseRuntime || lowRam || userAgent.isBlank() || !isCurrent(generation)) return
        val alreadyWarm = synchronized(stateLock) {
            warmRuntime != null && warmUserAgent == userAgent && warmGeneration == generation
        }
        if (alreadyWarm) return
        prewarmExecutor.execute {
            runCatching {
                if (!isCurrent(generation)) return@execute
                val alreadyReady = synchronized(stateLock) {
                    warmRuntime != null && warmUserAgent == userAgent && warmGeneration == generation
                }
                if (alreadyReady) return@execute
                val session = YoutubeWebSession(
                    "action-attestation-prewarm", WebAccount.ANONYMOUS, 0, null, null, null, null,
                    userAgent, generation, null, "action-attestation",
                    JsonObject(emptyMap()), SessionCredentials { "" },
                )
                val context = ExtractionContext(
                    session, NO_TRANSPORT, live = false, catalog = false, playbackPriority = false,
                    deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(12),
                    current = { isCurrent(generation) }, diagnostics = NO_DIAGNOSTICS,
                )
                gate.run(context) {
                    context.check()
                    val stillNeeded = synchronized(stateLock) {
                        warmRuntime == null || warmUserAgent != userAgent || warmGeneration != generation
                    }
                    if (!stillNeeded) return@run
                    reaper
                    val runtime = runtimeFactory(userAgent)
                    try {
                        runtime.evaluate(bundleSource() + "\n'loaded'", context.remainingMillis(), context)
                        context.check()
                        val previous = synchronized(stateLock) {
                            if (!isCurrent(generation)) return@synchronized runtime
                            val replaced = clearWarmLocked()
                            warmRuntime = runtime
                            warmUserAgent = userAgent
                            warmGeneration = generation
                            warmInterpreter = null
                            lastUsedMs = System.currentTimeMillis()
                            replaced
                        }
                        previous?.let { runCatching { it.close() } }
                    } catch (_: Throwable) {
                        runCatching { runtime.close() }
                    }
                }
            }
        }
    }

    override fun snapshot(challenge: ActionAttestationChallenge): String {
        val context = javascriptContext(challenge)
        return gate.run(context) {
            context.check()
            if (!reuseRuntime || lowRam) {
                return@run evaluateFresh(challenge, context)
            }
            reaper
            var runtime: JavascriptRuntime? = null
            var needBundle = false
            var needInterpreter = false
            var toClose: JavascriptRuntime? = null
            synchronized(stateLock) {
                if (warmRuntime != null && warmUserAgent == challenge.userAgent && warmGeneration == challenge.generation) {
                    runtime = warmRuntime
                    needInterpreter = warmInterpreter != challenge.interpreterJavascript
                } else {
                    toClose = clearWarmLocked()
                    needBundle = true
                    needInterpreter = true
                }
            }
            toClose?.let { runCatching { it.close() } }
            val active = runtime ?: runtimeFactory(challenge.userAgent)
            try {
                if (needBundle) {
                    active.evaluate(bundleSource() + "\n'loaded'", context.remainingMillis(), context)
                    context.check()
                }
                if (needInterpreter) {
                    active.evaluate(challenge.interpreterJavascript + "\n'loaded'", context.remainingMillis(), context)
                    context.check()
                }
                val response = evaluateSnapshot(active, challenge, context)
                synchronized(stateLock) {
                    warmRuntime = active
                    warmUserAgent = challenge.userAgent
                    warmGeneration = challenge.generation
                    warmInterpreter = challenge.interpreterJavascript
                    lastUsedMs = System.currentTimeMillis()
                }
                response
            } catch (failure: Throwable) {
                val evicted = synchronized(stateLock) {
                    if (warmRuntime === active) clearWarmLocked() else null
                }
                runCatching { (evicted ?: active).close() }
                throw failure
            }
        }
    }

    private fun evaluateFresh(challenge: ActionAttestationChallenge, context: ExtractionContext): String =
        runtimeFactory(challenge.userAgent).use { runtime ->
            runtime.evaluate(bundleSource() + "\n'loaded'", context.remainingMillis(), context)
            context.check()
            runtime.evaluate(challenge.interpreterJavascript + "\n'loaded'", context.remainingMillis(), context)
            context.check()
            evaluateSnapshot(runtime, challenge, context)
        }

    private fun evaluateSnapshot(
        runtime: JavascriptRuntime,
        challenge: ActionAttestationChallenge,
        context: ExtractionContext,
    ): String {
        val input = JsonObject(mapOf(
            "program" to JsonPrimitive(challenge.program),
            "globalName" to JsonPrimitive(challenge.globalName),
            "contentBinding" to JsonObject(challenge.contentBinding.mapValues { JsonPrimitive(it.value) }),
        ))
        val response = runtime.evaluate("WebAction.snapshot($input)", context.remainingMillis(), context)
        context.check()
        if (response.isBlank() || response.length > MAX_RESPONSE_LENGTH) throw IOException("ACTION_ATTESTATION_INVALID_RESPONSE")
        return response
    }

    private fun javascriptContext(challenge: ActionAttestationChallenge): ExtractionContext {
        // JavascriptRuntime needs only a task budget and cancellation fence; this snapshot grants no credentials or transport to the isolated renderer.
        val session = YoutubeWebSession(
            "action-attestation", WebAccount.ANONYMOUS, 0, null, null, null, null,
            challenge.userAgent, challenge.generation, null, "action-attestation",
            JsonObject(emptyMap()), SessionCredentials { "" },
        )
        return ExtractionContext(session, NO_TRANSPORT, live = false, catalog = false, playbackPriority = true,
            deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(15),
            current = { isCurrent(challenge.generation) }, diagnostics = NO_DIAGNOSTICS)
    }

    private companion object {
        const val MAX_RESPONSE_LENGTH = 1_048_576
        const val RUNTIME_IDLE_MS = 180_000L
        val NO_TRANSPORT = object : ExtractionTransport {
            override fun get(context: ExtractionContext, url: String, headers: Map<String, List<String>>): PageResponse =
                throw IOException("ACTION_ATTESTATION_TRANSPORT_FORBIDDEN")
            override fun post(context: ExtractionContext, url: String, headers: Map<String, List<String>>, body: ByteArray): PageResponse =
                throw IOException("ACTION_ATTESTATION_TRANSPORT_FORBIDDEN")
        }
        val NO_DIAGNOSTICS = object : EngineDiagnostics {
            override fun event(stage: String, profile: String, detail: String, elapsedMillis: Long, httpStatus: Int) = Unit
        }
    }
}
