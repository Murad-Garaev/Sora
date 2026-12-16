package io.github.sadami3066.sora.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.sadami3066.sora.MainActivity
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.SoraApplication
import io.github.sadami3066.sora.conversation.ActiveRunView
import io.github.sadami3066.sora.data.FloatingWindowPreferences
import io.github.sadami3066.sora.data.ProcessDetail
import io.github.sadami3066.sora.data.relay.RelayLiveState
import io.github.sadami3066.sora.floating.FloatingWindowController
import io.github.sadami3066.sora.ui.common.BotAvatarPresets
import io.github.sadami3066.sora.runtime.BotDispatchProgressEvent
import io.github.sadami3066.sora.runtime.GoalPhase
import io.github.sadami3066.sora.runtime.JobStatus
import io.github.sadami3066.sora.runtime.RuntimeActivity
import io.github.sadami3066.sora.runtime.RuntimeEvent
import io.github.sadami3066.sora.runtime.SessionRuntimeEvent
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.isActive
import io.github.sadami3066.sora.vscreen.VirtualScreenRuntime
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

class AgentService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val graph by lazy { (application as SoraApplication).graph }
    private var floatingWindow: FloatingWindowController? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var activeNetworkHandle: Long? = null
    @Volatile
    private var activeNetworkValidated: Boolean = false
    private var turnWakeLock: PowerManager.WakeLock? = null
    private var turnWifiLock: WifiManager.WifiLock? = null
    private var wakeLockRenewJob: Job? = null
    private val wakeLockGuard = Any()
    private val clockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                -> scope.launch { graph.timerService.recomputeTargets() }

                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT,
                -> graph.relayLive.reconnectNow()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        graph.notificationCenter.start()
        runCatching { graph.superRuntime.bindTimerHandler() }
        try {
            graph.relayLive.start()
        } catch (error: Exception) {
            Diagnostics.log(this@AgentService, "service: relay start failed", error)
        }
        try {
            graph.relayMemorySync.start()
        } catch (error: Exception) {
            Diagnostics.log(this@AgentService, "service: memory sync start failed", error)
        }
        startForeground(NOTIFICATION_ID, graph.notificationCenter.foregroundNotification())
        graph.notificationCenter.onForegroundStarted()
        registerClockReceiver()
        registerNetworkCallback()
        startFloatingWindow()
        scope.launch {
            combine(
                graph.relayLive.allowRemote,
                graph.relayLive.state,
                graph.superRuntime.hostStatus,
            ) { allow, state, host ->
                state == RelayLiveState.Online &&
                    (allow || host.mode == io.github.sadami3066.sora.runtime.SuperHostMode.LOCAL_HOST)
            }.collect { standby ->
                graph.notificationCenter.setRemoteStandby(standby)
            }
        }
        scope.launch {
            combine(
                graph.host.busySessionIds,
                graph.superRuntime.threadState.map { it.busy }.distinctUntilChanged(),
                graph.superRuntime.activeDispatches.map { list -> list.any { it.status.isActive } }.distinctUntilChanged(),
                graph.jobRegistry.jobs.map { jobs -> jobs.any { it.status == JobStatus.RUNNING } }.distinctUntilChanged(),
                graph.goalService.goals.map { goals -> goals.values.any { it.goal.phase == GoalPhase.ACTIVE && it.armed } }.distinctUntilChanged(),
            ) { _, _, _, _, _ -> hasActiveTurns() }
                .distinctUntilChanged()
                .collect { active -> updateTurnWakeLock(active) }
        }
        scope.launch {
            graph.timerService.timers.collect { timers ->
                TimerAlarmScheduler.syncNextAlarm(this@AgentService, timers)
            }
        }
        scope.launch {
            ProcessExitLog.record(this@AgentService)
            try {
                graph.processRuntime.start()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Diagnostics.log(this@AgentService, "service: process start failed", error)
            }
            try {
                graph.superRuntime.bindTimerHandler()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Diagnostics.log(this@AgentService, "service: bindTimerHandler failed", error)
            }
            try {
                graph.timerService.start()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Diagnostics.log(this@AgentService, "service: timer start failed", error)
            }
            try {
                graph.superRuntime.ensureStarted()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Diagnostics.log(this@AgentService, "service: superRuntime start failed", error)
            }
        }
        scope.launch {
            delay(ACCESSIBILITY_CHECK_DELAY_MS)
            if (!AppVisibility.foreground &&
                GuiAccessibilityState.isEnabled(this@AgentService) &&
                GuiAccessibilityState.service == null
            ) {
                graph.notificationCenter.notifyAccessibilityLost()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_STOP_SESSION -> {
                val sessionId = intent.getStringExtra(NotificationCenter.EXTRA_SESSION_ID)
                if (!sessionId.isNullOrBlank()) {
                    if (sessionId == SuperRuntime.SUPER_THREAD_SESSION_ID) {
                        graph.superRuntime.abortSuper()
                    } else {
                        scope.launch {
                            try {
                                val selfDeviceId = graph.superRuntime.selfDeviceId
                                val dispatch = graph.superRuntime.activeDispatches.value.firstOrNull {
                                    it.botRef == sessionId || dispatchTargetSessionId(it, selfDeviceId) == sessionId
                                }
                                if (dispatch != null) {
                                    graph.superRuntime.stopDispatchedBot(dispatch.botRef)
                                }
                                if (dispatch == null || dispatch.isOnDevice(selfDeviceId)) {
                                    graph.host.stop(sessionId)
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                Diagnostics.log(this@AgentService, "service: stop session failed", error)
                            }
                        }
                    }
                }
            }

            ACTION_PAIRING_CODE -> {
                val code = intent.getStringExtra(EXTRA_PAIRING_CODE)
                scope.launch { graph.adbBridge.handlePairingReply(code) }
            }

            ACTION_TIMER_WAKE -> {
                scope.launch {
                    runCatching { graph.processRuntime.start() }
                    runCatching { graph.timerService.start() }
                    runCatching { graph.timerService.onSystemWake() }
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        unregisterNetworkCallback()
        runCatching { unregisterReceiver(clockReceiver) }
        wakeLockRenewJob?.cancel()
        wakeLockRenewJob = null
        releaseTurnWakeLock()
        floatingWindow?.stop()
        floatingWindow = null
        graph.timerService.stop()
        graph.relayMemorySync.stop()
        graph.relayLive.stop()
        graph.notificationCenter.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun startFloatingWindow() {
        val processDetailRef = AtomicReference(ProcessDetail.DETAILED)
        scope.launch {
            graph.appPreferences.preferences
                .map { it.processDetail }
                .distinctUntilChanged()
                .collect { processDetailRef.set(it) }
        }

        val superThreadStatusFlow = graph.superRuntime.threadState
            .map { Triple(it.busy, it.activeToolText, it.messages.lastOrNull()?.startedAt) }
            .distinctUntilChanged()

        val unifiedActiveRuns = combine(
            graph.conversationStore.activeRuns,
            superThreadStatusFlow,
            graph.superRuntime.activeDispatches,
        ) { botRuns, _, dispatches ->
            LinkedHashMap<String, ActiveRunView>(botRuns).apply {
                putAll(
                    buildSuperActiveRuns(
                        graph.superRuntime.threadState.value,
                        dispatches,
                        graph.superRuntime.selfDeviceId,
                    ),
                )
            }
        }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

        val superThreadQuestionFlow = graph.superRuntime.threadState
            .map { it.pendingQuestion }
            .distinctUntilChanged()

        val unifiedQuestions = combine(
            graph.questionCenter.pending,
            superThreadQuestionFlow,
            graph.superRuntime.pendingBotQuestions,
        ) { localQuestions, _, botQuestions ->
            val combined = localQuestions + buildSuperPendingQuestions(
                graph.superRuntime.threadState.value,
                botQuestions,
            )
            val seen = HashSet<String>(combined.size)
            combined.filter { seen.add(it.requestId) }
        }.stateIn(scope, SharingStarted.Eagerly, emptyList())

        val unifiedEvents = MutableSharedFlow<SessionRuntimeEvent>(extraBufferCapacity = 64)
        scope.launch {
            graph.conversationStore.events.collect { ev ->
                unifiedEvents.emit(ev)
            }
        }
        scope.launch {
            graph.superRuntime.superThreadEvents.collect { ev ->
                unifiedEvents.emit(SessionRuntimeEvent(SuperRuntime.SUPER_THREAD_SESSION_ID, ev))
            }
        }
        scope.launch {
            graph.superRuntime.dispatchProgress.collect { progress ->
                if (progress !is BotDispatchProgressEvent.StatusChanged) return@collect
                val selfId = graph.superRuntime.selfDeviceId
                val dispatch = graph.superRuntime.activeDispatches.value.firstOrNull { it.botRef == progress.botRef }
                if (dispatch != null && dispatch.isOnDevice(selfId)) return@collect
                val targetId = dispatch?.let { dispatchTargetSessionId(it, selfId) } ?: progress.botRef
                val step = progress.activeStepText?.takeIf { it.isNotBlank() }
                val activity = if (step != null) RuntimeActivity.RunningTool(step) else RuntimeActivity.Thinking
                unifiedEvents.emit(SessionRuntimeEvent(targetId, RuntimeEvent.ActivityChanged("dsp", activity)))
            }
        }

        val controller = FloatingWindowController(
            context = this,
            runtime = graph.host,
            activeRuns = unifiedActiveRuns,
            events = unifiedEvents,
            questionCenter = graph.questionCenter,
            pendingQuestions = unifiedQuestions,
            onAnswerQuestion = { pending, answers ->
                when {
                    pending.sessionId == SuperRuntime.SUPER_THREAD_SESSION_ID -> {
                        scope.launch {
                            try {
                                graph.superRuntime.answerSuperQuestion(pending.requestId, answers)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                Diagnostics.log(this@AgentService, "service: answer super question failed", error)
                            }
                        }
                    }

                    graph.questionCenter.pending.value.any { it.requestId == pending.requestId } ->
                        graph.questionCenter.answer(pending.requestId, answers)

                    else -> {
                        val selfId = graph.superRuntime.selfDeviceId
                        val dispatch = graph.superRuntime.activeDispatches.value.firstOrNull {
                            it.pendingQuestion?.requestId == pending.requestId ||
                                it.botRef == pending.sessionId ||
                                dispatchTargetSessionId(it, selfId) == pending.sessionId
                        }
                        if (dispatch != null) {
                            scope.launch {
                                try {
                                    graph.superRuntime.answerBotQuestion(dispatch.botRef, pending.requestId, answers)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    Diagnostics.log(this@AgentService, "service: answer bot question failed", error)
                                }
                            }
                        } else {
                            graph.questionCenter.answer(pending.requestId, answers)
                        }
                    }
                }
            },
            preferences = FloatingWindowPreferences(this),
            themeController = graph.themeController,
            virtualScreenProvider = { VirtualScreenRuntime.engine() },
            onOpenApp = { AppVisibility.bringToFront(this) },
            processDetail = { processDetailRef.get() },
            captureGate = graph.floatingWindowCaptureGate,
            groups = graph.groupCoordinator?.groups ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList()),
            selfDeviceId = { graph.superRuntime.selfDeviceId },
            soraAvatarPresetId = graph.appPreferences.preferences
                .map { BotAvatarPresets.normalizeSoraPresetId(it.soraAvatarPresetId) }
                .distinctUntilChanged()
                .stateIn(scope, SharingStarted.Eagerly, BotAvatarPresets.DEFAULT_SORA_PRESET_ID),
        )
        floatingWindow = controller
        controller.start()
    }

    private fun registerClockReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(this, clockReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun hasActiveTurns(): Boolean =
        graph.host.busySessionIds.value.isNotEmpty() ||
            graph.superRuntime.threadState.value.busy ||
            graph.superRuntime.activeDispatches.value.any { it.status.isActive } ||
            graph.jobRegistry.jobs.value.any { it.status == JobStatus.RUNNING } ||
            graph.goalService.goals.value.values.any { it.goal.phase == GoalPhase.ACTIVE && it.armed }

    private fun updateTurnWakeLock(active: Boolean) {
        if (active) {
            acquireOrRenewTurnWakeLock()
            if (wakeLockRenewJob?.isActive != true) {
                wakeLockRenewJob = scope.launch {
                    while (isActive && hasActiveTurns()) {
                        delay(TURN_WAKELOCK_RENEW_INTERVAL_MS)
                        if (hasActiveTurns()) {
                            acquireOrRenewTurnWakeLock()
                        }
                    }
                }
            }
        } else {
            wakeLockRenewJob?.cancel()
            wakeLockRenewJob = null
            releaseTurnWakeLock()
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireOrRenewTurnWakeLock() {
        synchronized(wakeLockGuard) {
            val lock = turnWakeLock ?: getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Sora:AgentTurn")
                ?.apply { setReferenceCounted(false) }
                .also { turnWakeLock = it }
            if (lock != null) {
                runCatching { lock.acquire(TURN_WAKELOCK_TIMEOUT_MS) }
            }
            val wifiLock = turnWifiLock ?: applicationContext.getSystemService(WifiManager::class.java)
                ?.let { wifi ->
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    wifi.createWifiLock(mode, "Sora:AgentWifi").apply { setReferenceCounted(false) }
                }
                .also { turnWifiLock = it }
            if (wifiLock != null && !wifiLock.isHeld) {
                runCatching { wifiLock.acquire() }
            }
        }
    }

    private fun releaseTurnWakeLock() {
        synchronized(wakeLockGuard) {
            val lock = turnWakeLock
            if (lock != null && lock.isHeld) {
                runCatching { lock.release() }
            }
            val wifiLock = turnWifiLock
            if (wifiLock != null && wifiLock.isHeld) {
                runCatching { wifiLock.release() }
            }
        }
    }

    private fun registerNetworkCallback() {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val handle = network.networkHandle
                val previous = activeNetworkHandle
                activeNetworkHandle = handle
                activeNetworkValidated = false
                graph.relayLive.reconnectNow(forceCycle = previous != null && previous != handle)
                scope.launch { runCatching { graph.linuxEnvironment.refreshDns() } }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val validated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val handle = network.networkHandle
                val handleChanged = activeNetworkHandle != null && activeNetworkHandle != handle
                val becameValidated = validated && (!activeNetworkValidated || handleChanged)
                activeNetworkHandle = handle
                activeNetworkValidated = validated
                if (becameValidated) {
                    graph.relayLive.reconnectNow(forceCycle = handleChanged)
                    scope.launch { runCatching { graph.linuxEnvironment.refreshDns() } }
                    graph.updateManager.onNetworkValidated()
                }
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                scope.launch { runCatching { graph.linuxEnvironment.refreshDns() } }
            }

            override fun onLost(network: Network) {
                if (activeNetworkHandle == network.networkHandle) {
                    activeNetworkHandle = null
                    activeNetworkValidated = false
                }
            }
        }
        runCatching {
            manager.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        }
    }

    private fun unregisterNetworkCallback() {
        val callback = networkCallback ?: return
        networkCallback = null
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { manager.unregisterNetworkCallback(callback) }
    }

    companion object {
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, AgentService::class.java))
        }

        fun startSafely(context: Context, reason: String) {
            val appContext = context.applicationContext ?: context
            runCatching {
                ContextCompat.startForegroundService(appContext, Intent(appContext, AgentService::class.java))
            }.onFailure { error ->
                Diagnostics.log(appContext, "service: background start blocked ($reason)", error)
                postWakeFallbackNotification(appContext)
            }
        }

        fun wakeForTimers(context: Context) {
            val appContext = context.applicationContext ?: context
            val intent = Intent(appContext, AgentService::class.java).setAction(ACTION_TIMER_WAKE)
            runCatching {
                ContextCompat.startForegroundService(appContext, intent)
            }.onFailure { error ->
                Diagnostics.log(appContext, "service: timer wake start blocked", error)
                postWakeFallbackNotification(appContext)
            }
        }

        @SuppressLint("MissingPermission")
        private fun postWakeFallbackNotification(context: Context) {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            val nm = NotificationManagerCompat.from(context)
            if (!nm.areNotificationsEnabled()) return
            runCatching {
                val sysNm = context.getSystemService(NotificationManager::class.java)
                if (sysNm != null && sysNm.getNotificationChannel(FALLBACK_CHANNEL_ID) == null) {
                    sysNm.createNotificationChannel(
                        NotificationChannel(
                            FALLBACK_CHANNEL_ID,
                            context.getString(R.string.notification_channel_results),
                            NotificationManager.IMPORTANCE_HIGH,
                        ),
                    )
                }
                val openIntent = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                val pi = PendingIntent.getActivity(
                    context,
                    WAKE_FALLBACK_NOTIFICATION_ID,
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val notification = NotificationCompat.Builder(context, FALLBACK_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(context.getString(R.string.notification_wake_fallback_title))
                    .setContentText(context.getString(R.string.notification_wake_fallback_text))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .build()
                nm.notify(WAKE_FALLBACK_NOTIFICATION_ID, notification)
            }
        }

        fun applyPairingCode(context: Context, code: String?) {
            val intent = Intent(context, AgentService::class.java)
                .setAction(ACTION_PAIRING_CODE)
                .putExtra(EXTRA_PAIRING_CODE, code)
            ContextCompat.startForegroundService(context, intent)
        }

        const val ACTION_STOP = "io.github.sadami3066.sora.action.STOP"
        const val ACTION_STOP_SESSION = "io.github.sadami3066.sora.action.STOP_SESSION"
        const val ACTION_PAIRING_CODE = "io.github.sadami3066.sora.action.PAIRING_CODE"
        const val ACTION_TIMER_WAKE = "io.github.sadami3066.sora.action.TIMER_WAKE"
        const val EXTRA_PAIRING_CODE = "io.github.sadami3066.sora.extra.PAIRING_CODE"
        private const val NOTIFICATION_ID = 1
        private const val WAKE_FALLBACK_NOTIFICATION_ID = 401
        private const val FALLBACK_CHANNEL_ID = "session_results"
        private const val ACCESSIBILITY_CHECK_DELAY_MS = 4_000L
        private const val TURN_WAKELOCK_TIMEOUT_MS = 10 * 60_000L
        private const val TURN_WAKELOCK_RENEW_INTERVAL_MS = 8 * 60_000L
    }
}
