package io.github.sadami3066.sora.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import io.github.sadami3066.sora.MainActivity
import io.github.sadami3066.sora.R
import io.github.sadami3066.sora.conversation.ActiveRunView
import io.github.sadami3066.sora.conversation.ConversationStore
import io.github.sadami3066.sora.conversation.RunCompletion
import io.github.sadami3066.sora.runtime.AgentRuntime
import io.github.sadami3066.sora.runtime.ConversationQueries
import io.github.sadami3066.sora.runtime.GoalService
import io.github.sadami3066.sora.runtime.GoalTerminalEvent
import io.github.sadami3066.sora.runtime.InterruptedQuestion
import io.github.sadami3066.sora.runtime.InterruptedRun
import io.github.sadami3066.sora.runtime.PendingQuestion
import io.github.sadami3066.sora.runtime.RunStatus
import io.github.sadami3066.sora.runtime.RuntimeActivity
import io.github.sadami3066.sora.runtime.RuntimeEvent
import io.github.sadami3066.sora.runtime.SuperRuntime
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

enum class NotificationHealthStatus {
    HEALTHY,
    PERMISSION_MISSING,
    APP_DISABLED,
    CHANNELS_MUTED,
}

data class NotificationHealth(
    val status: NotificationHealthStatus,
    val mutedChannelId: String? = null,
)

class NotificationCenter(
    private val context: Context,
    private val runtime: ConversationQueries,
    private val store: ConversationStore,
    private val pendingQuestions: StateFlow<List<PendingQuestion>>,
    private val superRuntime: SuperRuntime? = null,
    private val goalTerminalEvents: SharedFlow<GoalTerminalEvent>? = null,
) {
    private val manager = NotificationManagerCompat.from(context)
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val postedQuestionSessions = ConcurrentHashMap.newKeySet<String>()
    private val postedResultSessions = ConcurrentHashMap.newKeySet<String>()
    private val groupedSummaries = ConcurrentHashMap<Int, String>()
    private var collector: Job? = null
    private var activeRunsCollector: Job? = null
    private var questionCollector: Job? = null
    private var goalTerminalCollector: Job? = null
    private var superThreadCollector: Job? = null
    private var superDispatchesCollector: Job? = null
    private var superQuestionsCollector: Job? = null
    private var superEventsCollector: Job? = null
    private var visibilityCollector: Job? = null
    private var floatingSurfaceCollector: Job? = null
    @Volatile
    private var foregroundStarted = false
    @Volatile
    private var remoteStandbyActive = false

    fun start() {
        if (collector != null) return
        createChannels()
        collector = scope.launch {
            store.runCompletions.collect(::onRunCompletion)
        }
        activeRunsCollector = scope.launch {
            store.activeRuns
                .map { runs ->
                    runs.entries.map { (sessionId, view) ->
                        Triple(sessionId, view.title, view.activity)
                    }
                }
                .distinctUntilChanged()
                .collect { updateForeground() }
        }
        questionCollector = scope.launch {
            pendingQuestions.collect { refreshAllQuestions() }
        }
        goalTerminalEvents?.let { flow ->
            goalTerminalCollector = scope.launch {
                flow.collect { evt ->
                    if (AppVisibility.shouldSuppressCompletionNotifications()) return@collect
                    val title = resolveNotificationTitle(evt.sessionId)
                    val summary = when {
                        evt.completed -> context.getString(R.string.chat_notice_goal_completed)
                        evt.blockedReason == GoalService.ROUND_LIMIT_REASON ->
                            context.getString(R.string.goal_blocked_round_limit)
                        !evt.blockedReason.isNullOrBlank() ->
                            "${context.getString(R.string.chat_notice_goal_blocked)}: ${evt.blockedReason}"
                        else -> context.getString(R.string.chat_notice_goal_blocked)
                    }
                    postResult(
                        sessionId = evt.sessionId,
                        title = title,
                        status = if (evt.completed) RunStatus.DONE else RunStatus.STOPPED,
                        text = "$summary\n${evt.objective}".trim(),
                        error = null,
                    )
                }
            }
        }
        val superRt = superRuntime
        if (superRt != null) {
            superThreadCollector = scope.launch {
                var previousBusyAndTool: Pair<Boolean, String?>? = null
                var previousQuestionId: String? = null
                var initialized = false
                superRt.threadState
                    .map { Triple(it.busy, it.activeToolText, it.pendingQuestion?.requestId) }
                    .distinctUntilChanged()
                    .collect { (busy, activeToolText, questionId) ->
                        val busyAndTool = busy to activeToolText
                        if (!initialized || busyAndTool != previousBusyAndTool) {
                            previousBusyAndTool = busyAndTool
                            updateForeground()
                        }
                        if (!initialized || questionId != previousQuestionId) {
                            previousQuestionId = questionId
                            refreshAllQuestions()
                        }
                        initialized = true
                    }
            }
            superDispatchesCollector = scope.launch {
                superRt.activeDispatches.collect {
                    updateForeground()
                }
            }
            superQuestionsCollector = scope.launch {
                superRt.pendingBotQuestions.collect {
                    refreshAllQuestions()
                }
            }
            superEventsCollector = scope.launch {
                superRt.superThreadEvents.collect(::onSuperThreadEvent)
            }
        }
        visibilityCollector = scope.launch {
            AppVisibility.foregroundFlow.collect { foreground ->
                if (foreground) onAppForegrounded()
            }
        }
        floatingSurfaceCollector = scope.launch {
            AppVisibility.floatingSurfaceVisibleFlow.collect { visible ->
                if (visible) onAppForegrounded()
            }
        }
    }

    fun stop() {
        collector?.cancel()
        collector = null
        activeRunsCollector?.cancel()
        activeRunsCollector = null
        questionCollector?.cancel()
        questionCollector = null
        goalTerminalCollector?.cancel()
        goalTerminalCollector = null
        superThreadCollector?.cancel()
        superThreadCollector = null
        superDispatchesCollector?.cancel()
        superDispatchesCollector = null
        superQuestionsCollector?.cancel()
        superQuestionsCollector = null
        superEventsCollector?.cancel()
        superEventsCollector = null
        visibilityCollector?.cancel()
        visibilityCollector = null
        floatingSurfaceCollector?.cancel()
        floatingSurfaceCollector = null
        clearQuestionNotifications()
        clearResultNotifications()
        scope.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        foregroundStarted = false
        manager.cancel(FOREGROUND_ID)
        manager.cancel(SUMMARY_SESSIONS_ID)
        groupedSummaries.clear()
    }

    fun onForegroundStarted() {
        foregroundStarted = true
        updateForeground()
    }

    fun setRemoteStandby(active: Boolean) {
        if (remoteStandbyActive == active) return
        remoteStandbyActive = active
        updateForeground()
    }

    fun onAppForegrounded() {
        clearQuestionNotifications()
        clearResultNotifications()
    }

    fun refreshBackgroundAlerts() {
        scope.launch {
            refreshAllQuestions()
        }
    }

    fun refreshQuestionNotifications() {
        refreshBackgroundAlerts()
    }

    fun clearQuestionNotifications() {
        postedQuestionSessions.toList().forEach { sessionId ->
            cancelGrouped(notificationQuestionId(sessionId))
        }
        postedQuestionSessions.clear()
        updateGroupSummary()
    }

    fun clearQuestionNotification(sessionId: String) {
        postedQuestionSessions.remove(sessionId)
        cancelGrouped(notificationQuestionId(sessionId))
        updateGroupSummary()
    }

    fun clearResultNotifications() {
        postedResultSessions.toList().forEach { sessionId ->
            cancelGrouped(notificationResultId(sessionId))
        }
        postedResultSessions.clear()
        updateGroupSummary()
    }

    fun clearSessionNotifications(sessionId: String) {
        if (sessionId.isBlank()) return
        postedResultSessions.remove(sessionId)
        postedQuestionSessions.remove(sessionId)
        cancelGrouped(notificationResultId(sessionId))
        cancelGrouped(notificationQuestionId(sessionId))
        updateGroupSummary()
    }

    private suspend fun refreshAllQuestions() {
        onPendingQuestions(mergedPendingQuestions())
    }

    private fun mergedPendingQuestions(): List<PendingQuestion> {
        val superRt = superRuntime ?: return pendingQuestions.value
        val combined = pendingQuestions.value + buildSuperPendingQuestions(
            superRt.threadState.value,
            superRt.pendingBotQuestions.value,
        )
        val seen = HashSet<String>(combined.size)
        return combined.filter { seen.add(it.requestId) }
    }

    private suspend fun onPendingQuestions(pending: List<PendingQuestion>) {
        if (AppVisibility.shouldSuppressBlockingQuestionNotifications() || pending.isEmpty()) {
            clearQuestionNotifications()
            return
        }
        val grouped = pending.groupBy { it.sessionId }
        val stale = postedQuestionSessions - grouped.keys
        stale.forEach { sessionId ->
            cancelGrouped(notificationQuestionId(sessionId))
            postedQuestionSessions -= sessionId
        }
        grouped.forEach { (sessionId, questions) ->
            postQuestion(sessionId, questions)
        }
        updateGroupSummary()
    }

    private suspend fun postQuestion(sessionId: String, questions: List<PendingQuestion>) {
        val title = resolveNotificationTitle(sessionId)
        val first = questions.first()
        val body = questionNotificationBody(first)
        val fullTitle = context.getString(R.string.notification_question_title, title)
        val builder = NotificationCompat.Builder(context, CHANNEL_QUESTIONS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(fullTitle)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openAppIntent(sessionId))
            .setAutoCancel(true)
            .setGroup(GROUP_SESSIONS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .addAction(
                0,
                context.getString(R.string.notification_question_action),
                openAppIntent(sessionId),
            )
        if (questions.size == 1 && first.questions.size == 1) {
            val singleQuestion = first.questions.first()
            val remoteInput = RemoteInput.Builder(NotificationActionReceiver.KEY_REPLY_TEXT)
                .setLabel(context.getString(R.string.notification_question_reply_hint))
                .build()
            val replyAction = NotificationCompat.Action.Builder(
                0,
                context.getString(R.string.notification_question_reply_action),
                replyQuestionIntent(sessionId, first.requestId, singleQuestion.id),
            )
                .addRemoteInput(remoteInput)
                .setAllowGeneratedReplies(false)
                .setAuthenticationRequired(true)
                .build()
            builder.addAction(replyAction)
        }
        builder.addAction(
            0,
            context.getString(R.string.notification_action_stop),
            stopSessionIntent(sessionId),
        )
        val id = notificationQuestionId(sessionId)
        postGrouped(id, "$fullTitle: $body", builder.build())
        postedQuestionSessions += sessionId
    }

    private suspend fun resolveNotificationTitle(sessionId: String): String {
        if (sessionId == SuperRuntime.SUPER_THREAD_SESSION_ID) {
            return SUPER_DISPLAY_TITLE
        }
        val superRt = superRuntime
        if (superRt != null) {
            val dispatch = superRt.activeDispatches.value.firstOrNull {
                it.botRef == sessionId || dispatchTargetSessionId(it, superRt.selfDeviceId) == sessionId
            }
            if (dispatch != null) {
                val deviceLabel = if (dispatch.isOnDevice(superRt.selfDeviceId)) "" else dispatch.deviceName
                return formatDispatchedBotTitle(dispatch.botName, deviceLabel)
            }
        }
        val botId = runtime.botIdForSession(sessionId) ?: AgentRuntime.parseBotSessionId(sessionId)
        if (botId != null) {
            val botName = runCatching { runtime.workspaces() }.getOrNull()
                ?.firstOrNull { it.id == botId }
                ?.name
                ?.takeIf { it.isNotBlank() }
            if (botName != null) return botName
        }
        return context.getString(R.string.app_name)
    }

    fun foregroundNotification(): Notification {
        val active = mergedActiveRuns()
        val latest = active.values.maxByOrNull { it.startedAt }
        val title = when {
            active.isEmpty() -> context.getString(R.string.app_name)
            active.size == 1 -> latest?.title.orEmpty().ifBlank { context.getString(R.string.app_name) }
            else -> context.getString(R.string.notification_sessions_running, active.size)
        }
        val content = when {
            active.isEmpty() -> if (remoteStandbyActive) {
                context.getString(R.string.notification_service_remote_standby)
            } else {
                context.getString(R.string.notification_service_idle)
            }
            latest == null -> context.getString(R.string.notification_activity_thinking)
            else -> activityText(latest.activity)
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_RUNTIME)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(content)
            .setContentIntent(openAppIntent(latest?.sessionId))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (latest != null) {
            builder.addAction(
                0,
                context.getString(R.string.notification_action_stop),
                stopSessionIntent(latest.sessionId),
            )
        }
        return builder.build()
    }

    fun notifyInstall(label: String, stage: String?, progress: Int?) {
        val builder = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.notification_download_title))
            .setContentText(stage ?: label)
            .setContentIntent(openAppIntent(null))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(100, progress ?: 0, progress == null)
        post(INSTALL_ID, builder.build())
    }

    fun notifyInstallFinished(label: String, success: Boolean, error: String? = null) {
        manager.cancel(INSTALL_ID)
        val text = if (success) {
            context.getString(R.string.notification_download_done, label)
        } else {
            context.getString(R.string.notification_download_failed, error?.take(160).orEmpty())
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.notification_download_title))
            .setContentText(text)
            .setContentIntent(openAppIntent(null))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        post(INSTALL_RESULT_ID, builder.build())
    }

    fun clearInstallNotification() {
        manager.cancel(INSTALL_ID)
        manager.cancel(INSTALL_RESULT_ID)
    }

    fun notifyAccessibilityLost() {
        val text = context.getString(R.string.notification_accessibility_lost_text)
        val builder = NotificationCompat.Builder(context, CHANNEL_RESULTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.notification_accessibility_lost_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(accessibilitySettingsIntent())
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        post(ACCESSIBILITY_ID, builder.build())
    }

    fun notifyInterruptedWork(questions: List<InterruptedQuestion>, runs: List<InterruptedRun>) {
        if (AppVisibility.shouldSuppressCompletionNotifications()) return
        val sessionId = interruptedNotificationTarget(questions, runs) ?: return
        val title = context.getString(R.string.notification_interrupted_title)
        val text = context.getString(R.string.notification_interrupted_text, interruptedNotificationCount(questions, runs))
        val builder = NotificationCompat.Builder(context, CHANNEL_RESULTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openAppIntent(sessionId))
            .setAutoCancel(true)
            .setGroup(GROUP_SESSIONS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        postGrouped(INTERRUPTED_ID, "$title: $text", builder.build())
        updateGroupSummary()
    }

    private fun accessibilitySettingsIntent(): PendingIntent {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(
            context,
            REQUEST_CODE_ACCESSIBILITY,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private suspend fun onRunCompletion(change: RunCompletion) {
        updateForeground()
        postResult(
            sessionId = change.sessionId,
            title = change.title,
            status = change.status,
            text = change.text,
            error = change.error,
        )
    }

    private fun onSuperThreadEvent(event: RuntimeEvent) {
        when (event) {
            is RuntimeEvent.RunFinished -> {
                updateForeground()
                postResult(
                    sessionId = SuperRuntime.SUPER_THREAD_SESSION_ID,
                    title = SUPER_DISPLAY_TITLE,
                    status = event.status,
                    text = event.text,
                    error = null,
                )
            }

            is RuntimeEvent.RunFailed -> {
                updateForeground()
                postResult(
                    sessionId = SuperRuntime.SUPER_THREAD_SESSION_ID,
                    title = SUPER_DISPLAY_TITLE,
                    status = RunStatus.FAILED,
                    text = "",
                    error = event.message,
                )
            }

            else -> Unit
        }
    }

    private fun mergedActiveRuns(): Map<String, ActiveRunView> {
        val superRt = superRuntime ?: return store.activeRuns.value
        val merged = LinkedHashMap<String, ActiveRunView>(store.activeRuns.value)
        merged.putAll(
            buildSuperActiveRuns(
                superRt.threadState.value,
                superRt.activeDispatches.value,
                superRt.selfDeviceId,
            ),
        )
        return merged
    }

    private fun updateForeground() {
        if (!foregroundStarted) return
        post(FOREGROUND_ID, foregroundNotification())
    }

    private fun postResult(
        sessionId: String,
        title: String,
        status: RunStatus,
        text: String,
        error: String?,
    ) {
        if (AppVisibility.shouldSuppressCompletionNotifications()) return
        val line = when (status) {
            RunStatus.DONE -> context.getString(R.string.notification_result_done)
            RunStatus.STOPPED -> context.getString(R.string.notification_result_stopped)
            RunStatus.FAILED -> context.getString(R.string.notification_result_failed, error?.take(160).orEmpty())
        }
        val displayTitle = title.ifBlank { context.getString(R.string.app_name) }
        val preview = text.trim().take(600)
        val builder = NotificationCompat.Builder(context, CHANNEL_RESULTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(displayTitle)
            .setContentText(line)
            .setContentIntent(openAppIntent(sessionId))
            .setAutoCancel(true)
            .setGroup(GROUP_SESSIONS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        if (preview.isNotEmpty()) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText("$line\n$preview"))
        }
        val id = notificationResultId(sessionId)
        postGrouped(id, "$displayTitle: $line", builder.build())
        postedResultSessions += sessionId
        updateGroupSummary()
    }

    private fun postGrouped(id: Int, summaryLine: String, notification: Notification) {
        groupedSummaries[id] = summaryLine.take(120)
        post(id, notification)
    }

    private fun cancelGrouped(id: Int) {
        groupedSummaries.remove(id)
        manager.cancel(id)
    }

    private fun updateGroupSummary() {
        val lines = groupedSummaries.values.toList()
        if (lines.size < 2) {
            manager.cancel(SUMMARY_SESSIONS_ID)
            return
        }
        val summaryTitle = context.getString(R.string.notification_group_summary_title, lines.size)
        val style = NotificationCompat.InboxStyle().setBigContentTitle(summaryTitle)
        lines.takeLast(5).forEach { style.addLine(it) }
        val summary = NotificationCompat.Builder(context, CHANNEL_RESULTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(summaryTitle)
            .setContentText(lines.last())
            .setStyle(style)
            .setContentIntent(openAppIntent(null))
            .setGroup(GROUP_SESSIONS)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setAutoCancel(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        post(SUMMARY_SESSIONS_ID, summary)
    }

    private fun activityText(activity: RuntimeActivity?): String = when (activity) {
        null -> context.getString(R.string.notification_activity_thinking)
        is RuntimeActivity.Thinking -> context.getString(R.string.notification_activity_thinking)
        is RuntimeActivity.Retrying -> context.getString(R.string.notification_activity_retrying, activity.attempt)
        is RuntimeActivity.Compacting -> context.getString(R.string.notification_activity_compacting)
        is RuntimeActivity.CompactionFailed -> context.getString(R.string.notification_activity_compacting)
        is RuntimeActivity.RunningTool -> context.getString(R.string.notification_activity_tool, activity.name)
    }

    private fun openAppIntent(sessionId: String?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (!sessionId.isNullOrBlank()) putExtra(EXTRA_SESSION_ID, sessionId)
        }
        return PendingIntent.getActivity(
            context,
            requestCode(REQUEST_BASE_OPEN, sessionId.orEmpty()),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun stopSessionIntent(sessionId: String): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_STOP_SESSION
            putExtra(EXTRA_SESSION_ID, sessionId)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode(REQUEST_BASE_STOP, sessionId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun replyQuestionIntent(sessionId: String, requestId: String, questionId: String): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_REPLY_QUESTION
            putExtra(EXTRA_SESSION_ID, sessionId)
            putExtra(NotificationActionReceiver.EXTRA_REQUEST_ID, requestId)
            putExtra(NotificationActionReceiver.EXTRA_QUESTION_ID, questionId)
        }
        val mutability = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode(REQUEST_BASE_REPLY, "$sessionId:$requestId"),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or mutability,
        )
    }

    @SuppressLint("MissingPermission")
    private fun post(id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        if (!manager.areNotificationsEnabled()) return
        runCatching { manager.notify(id, notification) }
    }

    private fun createChannels() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_RUNTIME,
                context.getString(R.string.notification_channel_runtime),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.notification_channel_runtime_desc)
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_RESULTS,
                context.getString(R.string.notification_channel_results),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.notification_channel_results_desc)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_QUESTIONS,
                context.getString(R.string.notification_channel_questions),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.notification_channel_questions_desc)
            },
        )
        manager.deleteNotificationChannel("agent_approvals")
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_DOWNLOADS,
                context.getString(R.string.notification_channel_downloads),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.notification_channel_downloads_desc)
                setShowBadge(false)
            },
        )
    }

    companion object {
        const val EXTRA_SESSION_ID = "io.github.sadami3066.sora.extra.SESSION_ID"
        const val SUPER_DISPLAY_TITLE = "N&M"

        internal const val CHANNEL_RUNTIME = "agent_runtime"
        internal const val CHANNEL_RESULTS = "session_results"
        internal const val CHANNEL_QUESTIONS = "agent_questions"
        internal const val CHANNEL_DOWNLOADS = "downloads"

        private val CRITICAL_ALERT_CHANNELS = listOf(
            CHANNEL_RESULTS,
            CHANNEL_QUESTIONS,
        )

        private const val FOREGROUND_ID = 1
        private const val SUMMARY_SESSIONS_ID = 2
        private const val INSTALL_ID = 200
        private const val INSTALL_RESULT_ID = 201
        private const val ACCESSIBILITY_ID = 300
        private const val INTERRUPTED_ID = 400
        private const val GROUP_SESSIONS = "sora_sessions"

        private const val REQUEST_CODE_ACCESSIBILITY = 1
        private const val REQUEST_BASE_OPEN = 0x100000
        private const val REQUEST_BASE_STOP = 0x200000
        private const val REQUEST_BASE_REPLY = 0x300000

        private fun requestCode(base: Int, key: String): Int = base or (key.hashCode() and 0x7FFFF)

        fun areNotificationsEnabled(context: Context): Boolean =
            inspectHealth(context).status == NotificationHealthStatus.HEALTHY

        fun inspectHealth(context: Context): NotificationHealth {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return NotificationHealth(NotificationHealthStatus.PERMISSION_MISSING)
            }
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                return NotificationHealth(NotificationHealthStatus.APP_DISABLED)
            }
            val sysManager = context.getSystemService(NotificationManager::class.java)
                ?: return NotificationHealth(NotificationHealthStatus.HEALTHY)
            for (channelId in CRITICAL_ALERT_CHANNELS) {
                val channel = sysManager.getNotificationChannel(channelId) ?: continue
                if (channel.importance == NotificationManager.IMPORTANCE_NONE) {
                    return NotificationHealth(NotificationHealthStatus.CHANNELS_MUTED, mutedChannelId = channelId)
                }
            }
            return NotificationHealth(NotificationHealthStatus.HEALTHY)
        }
    }
}

internal fun notificationResultId(sessionId: String): Int = 0x100000 or (sessionId.hashCode() and 0x7FFFF)

internal fun notificationQuestionId(sessionId: String): Int = 0x200000 or (sessionId.hashCode() and 0x7FFFF)

internal fun interruptedNotificationCount(
    questions: List<InterruptedQuestion>,
    runs: List<InterruptedRun>,
): Int = questions.size + runs.size

internal fun interruptedNotificationTarget(
    questions: List<InterruptedQuestion>,
    runs: List<InterruptedRun>,
): String? {
    val question = questions.minByOrNull { it.createdAt }
    val run = runs.minByOrNull { it.startedAt }
    return when {
        question == null -> run?.sessionId
        run == null -> question.sessionId
        question.createdAt <= run.startedAt -> question.sessionId
        else -> run.sessionId
    }
}

internal fun questionNotificationBody(question: PendingQuestion): String {
    val first = question.questions.firstOrNull() ?: return ""
    val header = first.header?.takeIf { it.isNotBlank() }
    val text = first.question.trim()
    val line = if (header == null) text else "$header · $text"
    return if (line.length <= 160) line else line.take(160).trimEnd() + "…"
}
