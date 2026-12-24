package io.lawallet.wallet.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import io.lawallet.wallet.BuildConfig
import io.lawallet.wallet.core.diag.Perf
import io.lawallet.wallet.core.diag.Scrubber
import io.lawallet.wallet.core.diag.Trail
import io.lawallet.wallet.core.store.Prefs
import io.lawallet.wallet.service.PaymentListenerService
import io.sentry.Attachment
import io.sentry.Breadcrumb
import io.sentry.Hint
import io.sentry.ITransaction
import io.sentry.TransactionOptions
import io.sentry.Sentry
import io.sentry.SentryEvent
import io.sentry.SentryAttribute
import io.sentry.SentryAttributes
import io.sentry.SentryLevel
import io.sentry.SentryLogLevel
import io.sentry.android.core.SentryAndroid
import io.sentry.logger.SentryLogParameters
import io.sentry.protocol.Message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.util.Date

/**
 * Why the process died, and (opt-in) crash reports — docs/monitoring-plan.md.
 *
 * Always, on device: each launch records new ApplicationExitInfo entries (API 30+) into a short
 * log the Diagnostics screen shows and copies, and keeps a 128-byte process-state summary current
 * so the next exit record says what the process was doing, and a [Trail] of what the app did
 * (screens, wallet requests, relay, memory, network, crashes) that outlives the process. With
 * consent and a DSN (CI release builds): the same exits — carrying the dead run's trail — plus
 * crashes, ANRs and sampled performance traces go to Sentry, through [Scrubber].
 */
object Diagnostics {
    private const val TAG = "Diagnostics"

    /** False in builds without a DSN (local, F-Droid): the consent UI is hidden there. */
    val available = BuildConfig.SENTRY_DSN.isNotEmpty()

    @Volatile private var sentryOn = false
    private lateinit var container: AppContainer
    /** The newest exit record and the trail of the run it ended, when the two match by pid. */
    @Volatile private var deadRunTrail: Pair<Long, List<String>>? = null

    /** New abnormal exits found at launch while reports are off: the UI offers to send them. */
    private val _prompt = MutableStateFlow<List<ExitRecord>>(emptyList())
    val prompt: StateFlow<List<ExitRecord>> = _prompt

    data class ExitRecord(val at: Long, val reason: String, val importance: Int, val pssKb: Long, val rssKb: Long, val state: String, val description: String) {
        /** A cached (backgrounded, no service) process killed for memory is Android working as designed, not a bug. */
        val abnormal get() = reason in ABNORMAL && !(reason == "low_memory" && cached)
        /** IMPORTANCE_CACHED and above: nothing of ours was running or visible. */
        val cached get() = importance >= 400
        fun line() = listOf(at, reason, importance, pssKb, rssKb, state, description).joinToString("|") { it.toString().replace('|', '/').replace('\n', ' ') }

        companion object {
            fun parse(line: String) = line.split('|').takeIf { it.size == 7 }?.let {
                ExitRecord(it[0].toLongOrNull() ?: 0, it[1], it[2].toIntOrNull() ?: 0, it[3].toLongOrNull() ?: 0, it[4].toLongOrNull() ?: 0, it[5], it[6])
            }
        }
    }

    fun start(context: Context, c: AppContainer) {
        container = c
        Trail.sink = { category, message, error ->
            Log.println(if (error) Log.WARN else Log.INFO, "Trail", "$category: $message")
            if (sentryOn) Sentry.addBreadcrumb(Breadcrumb().apply {
                this.category = category; this.message = message; origin = Scrubber.TRAIL
                if (error) level = SentryLevel.ERROR
            })
        }
        Trail.open(File(context.filesDir, "diag"), "start pid=${Process.myPid()} v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) api=${Build.VERSION.SDK_INT}")
        Perf.open(File(context.filesDir, "perf"), if (BuildConfig.DEBUG) "debug" else "release", BuildConfig.VERSION_CODE)
        // Ours first in line, so the trail gets the crash even with reports off; Sentry, when it
        // starts, wraps this handler and still reports first.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> runCatching { Trail.crash(t, e) }; previous?.uncaughtException(t, e) }
        if (c.prefs.crashReports.value) initSentry(context)
        c.scope.launch { c.prefs.crashReports.drop(1).collect { on -> if (on) initSentry(context) else closeSentry() } }
        c.scope.launch(Dispatchers.IO) { runCatching { recordExits(context, c.prefs) }.onFailure { Log.w(TAG, "exit history ${it.javaClass.name}") } }
        watch(context, c)
        trackState(context, c)
        samplePerf(c)
    }

    /** A [Perf] resource sample every minute while the app is in foreground (it stops in background). */
    private fun samplePerf(c: AppContainer) {
        c.scope.launch(Dispatchers.Default) {
            c.wallet.active.collectLatest { foreground ->
                while (foreground) { runCatching { Perf.sample() }; delay(60_000) }
            }
        }
    }

    fun exits(prefs: Prefs): List<ExitRecord> = prefs.exitLog.mapNotNull(ExitRecord::parse)

    /** One line under each exit on the Diagnostics screen. */
    fun summary(r: ExitRecord) = listOfNotNull(
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(r.at)),
        "importance ${r.importance}",
        maxOf(r.pssKb, r.rssKb).takeIf { it > 0 }?.let { "${it shr 10} MB" },
        r.state.takeIf { it.isNotEmpty() },
    ).joinToString(" · ")

    /** What "Copy report" puts on the clipboard: already redacted, safe to paste in an issue. */
    fun report(prefs: Prefs) = buildString {
        appendLine("LaWallet ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("listener=${prefs.backgroundListener.value} running=${PaymentListenerService.running}")
        exits(prefs).asReversed().forEach { appendLine("${Date(it.at)} ${it.reason} importance=${it.importance} pss=${it.pssKb shr 10}MB rss=${it.rssKb shr 10}MB [${it.state}] ${it.description}") }
        prefs.lastAnrTrace?.let { appendLine(); appendLine("Last ANR, main thread:"); appendLine(it) }
        Trail.tail(previous = true, 80).takeIf { it.isNotEmpty() }?.let { appendLine(); appendLine("Previous run:"); it.forEach(::appendLine) }
        appendLine(); appendLine("This run:"); Trail.tail(previous = false, 40).forEach(::appendLine)
    }

    /** Prompt answered "Send": turn reports on and send what the prompt was about. */
    fun accept(context: Context) {
        container.prefs.setCrashReports(true)
        initSentry(context)
        _prompt.value.forEach { send(it, sdkWasOn = false) }
        _prompt.value = emptyList()
    }

    fun decline() {
        container.prefs.crashPromptDeclined = true
        _prompt.value = emptyList()
    }

    fun nonFatal(e: Throwable) {
        Log.e(TAG, "non-fatal ${e.javaClass.name}\n${Trail.frames(e)}") // never its message
        Trail.add("error", "${e.javaClass.name} at ${e.stackTrace.firstOrNull()}", error = true)
        if (sentryOn) Sentry.captureException(e)
    }

    private var navigations = 0

    /**
     * A transaction over a screen's opening (transition + first load), named by route pattern;
     * the SDK adds its slow/frozen frames and frame delay, NWC requests add `nwc.request` spans.
     * The measurements show whether jank grows with session age. Null with reports off.
     */
    fun screen(route: String): ITransaction? {
        navigations++
        if (!sentryOn) return null
        return Sentry.startTransaction(route, "ui.load", TransactionOptions().apply {
            isBindToScope = true
            // finish() waits for nwc.request children (60s timeout); the deadline cuts off any left over.
            isWaitForChildren = true
            deadlineTimeout = 65_000
        }).apply {
            setMeasurement("nav_count", navigations)
            setMeasurement("uptime_min", (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()) / 60_000)
            setMeasurement("heap_mb", (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) shr 20)
            setMeasurement("native_mb", Debug.getNativeHeapAllocatedSize() shr 20)
            setMeasurement("recent_txs", container.wallet.recent.value.size)
        }
    }

    /** One of our own named events ("fgs.start_denied"); the name is all it carries. */
    fun event(name: String) {
        Trail.add("event", name, error = true)
        if (sentryOn) Sentry.captureMessage(name, SentryLevel.WARNING)
    }

    private fun initSentry(context: Context) {
        if (sentryOn || !available) return
        SentryAndroid.init(context) { o ->
            o.dsn = BuildConfig.SENTRY_DSN
            o.environment = if (BuildConfig.DEBUG) "debug" else "production"
            o.isSendDefaultPii = false
            o.isAttachScreenshot = false // would show the balance
            o.isAttachViewHierarchy = false
            o.isEnableUserInteractionBreadcrumbs = false
            o.isEnableAutoSessionTracking = true // crash-free rate per release
            o.isAnrEnabled = true
            // The raw thread dump is an attachment beforeSend can't scrub (OkHttp thread names are
            // URLs); the ANR event's own threads are scrubbed and are enough.
            o.isAttachAnrThreadDump = false
            // Native crashes (secp256k1 JNI): frames and registers only, through the same Scrubber.event.
            o.isTombstoneEnabled = true
            o.logs.isEnabled = true
            o.logs.setBeforeSend { l -> Scrubber.log(l) }
            // App start, screen loads and slow/frozen frames. No network spans: OkHttp isn't instrumented.
            // Development builds (a DSN passed by hand, docs/performance.md): every screen, with a profile of each.
            o.tracesSampleRate = if (BuildConfig.DEBUG) 1.0 else 0.2
            if (BuildConfig.DEBUG) { o.profileSessionSampleRate = 1.0; o.profileLifecycle = io.sentry.ProfileLifecycle.TRACE }
            o.setBeforeSendTransaction { t, _ -> Scrubber.transaction(t) }
            o.setBeforeBreadcrumb { b, _ -> Scrubber.breadcrumb(b) }
            o.setBeforeSend { e, _ ->
                Scrubber.event(e).also {
                    // Ours are built off the main thread long after the exit: the SDK's current-thread stack is noise.
                    if (it.message?.formatted?.startsWith("exit.") == true) it.threads = null
                    if (!describesDeadProcess(it)) liveTags(it)
                }
            }
        }
        sentryOn = true
    }

    private fun closeSentry() {
        if (!sentryOn) return
        Sentry.close()
        sentryOn = false
    }

    /** Our exit records and the SDK's ANR/tombstone reports (read from exit history on the next launch). */
    private fun describesDeadProcess(e: SentryEvent) =
        e.message?.formatted?.startsWith("exit.") == true || e.exceptions?.any { it.mechanism?.type.let { t -> t == "AppExitInfo" || t.equals("tombstone", ignoreCase = true) } } == true

    /** What the process looks like right now — not added to events about a dead one. */
    private fun liveTags(e: SentryEvent) {
        e.setTag("fgs_running", PaymentListenerService.running.toString())
        e.setTag("relay_connected", (container.wallet.client.value?.connected?.value == true).toString())
        e.setTag("uptime_min", ((SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()) / 60_000).toString())
        e.setTag("heap_mb", ((Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) shr 20).toString())
        e.setTag("native_mb", (Debug.getNativeHeapAllocatedSize() shr 20).toString())
    }

    /**
     * Abnormal exits become events; normal ones (user_requested, package_updated…) a log line.
     * The SDK already reports ANRs and native crashes from exit history with real stacks, and JVM
     * crashes when it was running at the time ([sdkWasOn]): those are skipped. Exits older than
     * [MAX_AGE_MS] are dropped (Sentry rejects old timestamps).
     */
    private fun send(r: ExitRecord, sdkWasOn: Boolean = true) {
        if (!sentryOn) return
        if (!r.abnormal) {
            Sentry.logger().log(SentryLogLevel.INFO, SentryLogParameters.create(SentryAttributes.of(
                SentryAttribute.stringAttribute("reason", r.reason),
                SentryAttribute.integerAttribute("importance", r.importance),
                SentryAttribute.stringAttribute("state", r.state),
                SentryAttribute.stringAttribute("description", r.description),
            )), "exit.%s", r.reason)
            return
        }
        if (r.reason == "anr" || r.reason == "crash_native" || (sdkWasOn && r.reason == "crash")) return
        if (System.currentTimeMillis() - r.at > MAX_AGE_MS) return
        // Freezer / resource kills often follow a stuck main thread: the last ANR's stack (already redacted) helps.
        val hint = container.prefs.lastAnrTrace?.takeIf { r.reason == "freezer" || r.reason == "excessive_resource_usage" }
            ?.let { Hint.withAttachment(Attachment(it.toByteArray(), "last-anr-main-thread.txt", "text/plain")) }
        Sentry.captureEvent(SentryEvent(Date(r.at)).apply {
            message = Message().apply { formatted = "exit.${r.reason}" }
            level = if (r.abnormal) SentryLevel.WARNING else SentryLevel.INFO
            // Kills of a backgrounded app and of a running one (listener, open screen) are separate problems.
            fingerprints = listOf("exit", r.reason, if (r.cached) "cached" else "active")
            setTag("reason", r.reason)
            setTag("importance", r.importance.toString())
            setTag("pss_mb", (r.pssKb shr 10).toString())
            setTag("rss_mb", (r.rssKb shr 10).toString())
            setTag("state", r.state)
            // The system's own words (e.g. "remove task", "excessive cpu"): the only detail an "other" kill has. Redacted on record.
            r.description.takeIf { it.isNotEmpty() }?.let { setTag("description", it) }
            // The run that ended here, as it recorded itself (already redacted on the device).
            deadRunTrail?.takeIf { it.first == r.at }?.second?.let { lines ->
                breadcrumbs = lines.map { Breadcrumb().apply { category = "trail"; message = it; origin = Scrubber.TRAIL } }
            }
        }, hint)
    }

    private fun recordExits(context: Context, prefs: Prefs) {
        if (Build.VERSION.SDK_INT < 30) return
        val am = context.getSystemService(ActivityManager::class.java)
        val since = prefs.lastExitTs
        val infos = am.getHistoricalProcessExitReasons(context.packageName, 0, 16)
            .filter { it.timestamp > since && it.reason != ApplicationExitInfo.REASON_EXIT_SELF }
            .sortedBy { it.timestamp }
        if (infos.isEmpty()) return
        val fresh = infos.map {
            ExitRecord(
                it.timestamp, reasonName(it.reason), it.importance, it.pss, it.rss,
                it.processStateSummary?.decodeToString().orEmpty(),
                Scrubber.redact(it.description.orEmpty()).take(160),
            )
        }
        val prevPid = Trail.previousHeader()?.let { Regex("""pid=(\d+)""").find(it)?.groupValues?.get(1)?.toIntOrNull() }
        if (prevPid == infos.last().pid) deadRunTrail = fresh.last().at to Trail.tail(previous = true, 60)
        prefs.lastExitTs = fresh.last().at
        prefs.exitLog = prefs.exitLog + fresh.map(ExitRecord::line)
        infos.lastOrNull { it.reason == ApplicationExitInfo.REASON_ANR }?.let { anr -> mainThread(anr)?.let { prefs.lastAnrTrace = it } }
        when {
            sentryOn -> fresh.forEach(::send)
            available && !prefs.crashPromptDeclined && fresh.any { it.abnormal } -> _prompt.value = fresh
        }
    }

    /** The "main" thread block of an ANR trace, redacted — the stack that was blocked. */
    @RequiresApi(30)
    private fun mainThread(info: ApplicationExitInfo): String? = runCatching {
        val trace = info.traceInputStream?.bufferedReader()?.use { it.readText() } ?: return null
        val start = trace.indexOf("\n\"main\"").takeIf { it >= 0 } ?: return null
        val end = trace.indexOf("\n\n", start + 1).takeIf { it > 0 } ?: trace.length
        Scrubber.redact(trace.substring(start + 1, end)).take(4000)
    }.getOrNull()

    /** Every 15 min and on each relay change: a trail line, and on API 30+ setProcessStateSummary (≤128 bytes, returned with the next exit record). */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun trackState(context: Context, c: AppContainer) {
        c.scope.launch {
            c.wallet.client.flatMapLatest { it?.connected ?: flowOf(false) }.collectLatest { connected ->
                while (true) {
                    Trail.add("state", writeState(context, connected))
                    delay(15 * 60_000L)
                }
            }
        }
    }

    /**
     * The summary the next exit record carries (≤128 bytes). Also rewritten on trim-memory and
     * foreground/background, so a kill reports the memory and visibility it died with, not the last 15-min tick.
     */
    private fun writeState(context: Context, connected: Boolean = container.wallet.client.value?.connected?.value == true): String {
        val ui = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        val summary = "fgs=${if (PaymentListenerService.running) 1 else 0};relay=${if (connected) 1 else 0};ui=${if (ui) 1 else 0}" +
            ";up=${(SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()) / 60_000}m;${memory()}"
        if (Build.VERSION.SDK_INT >= 30) runCatching { context.getSystemService(ActivityManager::class.java).setProcessStateSummary(summary.toByteArray()) }
        return summary
    }

    private fun memory(): String {
        val rt = Runtime.getRuntime()
        return "heap=${(rt.totalMemory() - rt.freeMemory()) shr 20}M;native=${Debug.getNativeHeapAllocatedSize() shr 20}M"
    }

    /** The rest of the trail: session, wallet, payments, foreground/background, memory pressure, network. */
    private fun watch(context: Context, c: AppContainer) {
        c.scope.launch { c.session.auth.collect { Trail.add("session", "auth=${it.name.lowercase()}" + if (it == AuthState.LoggedIn) " method=${c.session.loginMethod}" else "") } }
        c.scope.launch { c.wallet.client.map { it != null }.distinctUntilChanged().collect { Trail.add("wallet", if (it) "client ready" else "no client") } }
        c.scope.launch { c.wallet.relayError.filterNotNull().map(::errorKind).distinctUntilChanged().collect { Trail.add("wallet", "error: $it", error = true) } }
        c.scope.launch { c.wallet.notices.collect { Trail.add("payment", it.type) } } // the type only — never the amount
        c.scope.launch { c.prefs.backgroundListener.collect { Trail.add("app", "listener ${if (it) "on" else "off"}") } }
        ProcessLifecycleOwner.get().lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) { Trail.add("app", "foreground"); writeState(context) }
            if (event == Lifecycle.Event.ON_STOP) { Trail.add("app", "background"); Perf.background(); writeState(context) }
        })
        context.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) { Trail.add("memory", "trim level=$level ${memory()}"); writeState(context) }
            override fun onConfigurationChanged(newConfig: Configuration) {}
            @Deprecated("Deprecated in Java") override fun onLowMemory() {}
        })
        runCatching {
            context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = Trail.add("network", "available")
                override fun onLost(network: Network) = Trail.add("network", "lost")
            })
        }
    }

    // Literal values: several constants postdate API 30 (minSdk 28 reads them only on 30+).
    private fun reasonName(r: Int) = when (r) {
        1 -> "exit_self"; 2 -> "signaled"; 3 -> "low_memory"; 4 -> "crash"; 5 -> "crash_native"; 6 -> "anr"
        7 -> "initialization_failure"; 8 -> "permission_change"; 9 -> "excessive_resource_usage"; 10 -> "user_requested"
        11 -> "user_stopped"; 12 -> "dependency_died"; 13 -> "other"; 14 -> "freezer"; 15 -> "package_state_change"
        16 -> "package_updated"; else -> "unknown_$r"
    }

    private const val MAX_AGE_MS = 25 * 24 * 3600_000L

    private val ABNORMAL = setOf("signaled", "low_memory", "crash", "crash_native", "anr", "initialization_failure", "excessive_resource_usage", "freezer", "other")
}

/** A connection error as a category: its text can name a host, or be whatever the wallet service wrote. */
internal fun errorKind(message: String): String = when {
    Regex("resolve host|no address associated", RegexOption.IGNORE_CASE) in message -> "dns"
    Regex("timed? ?out|timeout|in time", RegexOption.IGNORE_CASE) in message -> "timeout"
    Regex("ssl|certif|handshake|trust anchor", RegexOption.IGNORE_CASE) in message -> "tls"
    Regex("connect|reset|abort|closed|unreachable|broken pipe|unavailable", RegexOption.IGNORE_CASE) in message -> "connection"
    else -> "other"
}
