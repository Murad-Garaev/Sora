package io.github.sadami3066.sora.host.server

import io.github.sadami3066.sora.host.core.SoraController
import io.github.sadami3066.sora.runtime.BackgroundTurnStarted
import io.github.sadami3066.sora.runtime.BotDispatchProgressEvent
import io.github.sadami3066.sora.runtime.NoticeEvent
import io.github.sadami3066.sora.runtime.RuntimeActivity
import io.github.sadami3066.sora.runtime.RuntimeEvent
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.UsageChanged
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal val LOW_PRIORITY_SSE_EVENTS = setOf(
    "text_delta",
    "reasoning_delta",
    "activity_changed",
    "usage_changed",
    "dispatch_progress",
    "super_text_delta",
    "super_reasoning_delta",
    "super_activity_changed",
    "super_usage_changed",
    "group_reply_delta",
    "group_attachment_progress",
)

internal data class SseReplayFrame(
    val seq: Long,
    val eventName: String,
    val lowPriority: Boolean,
    val wireFrame: String,
)

internal sealed interface SseReplayResult {
    data class NoReplayNeeded(val latestSeq: Long) : SseReplayResult

    data class Replay(val frames: List<SseReplayFrame>, val latestSeq: Long) : SseReplayResult

    data class ResyncRequired(val reason: String, val latestSeq: Long) : SseReplayResult
}

internal class SseReplayBuffer(
    val hostEpoch: Long,
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    private val lock = Any()
    private val ring = ArrayDeque<SseReplayFrame>(capacity.coerceAtLeast(16))
    private var nextSeq: Long = 1L
    private var evictedThroughSeq: Long = 0L

    fun latestSeq(): Long = synchronized(lock) { nextSeq - 1L }

    fun record(eventName: String, encodedJson: String, lowPriority: Boolean): SseReplayFrame {
        synchronized(lock) {
            val seq = nextSeq++
            val wire = "id: $hostEpoch:$seq\nevent: $eventName\ndata: $encodedJson\n\n"
            val frame = SseReplayFrame(
                seq = seq,
                eventName = eventName,
                lowPriority = lowPriority,
                wireFrame = wire,
            )
            ring.addLast(frame)
            while (ring.size > capacity) {
                val dropped = ring.removeFirst()
                if (dropped.seq > evictedThroughSeq) {
                    evictedThroughSeq = dropped.seq
                }
            }
            return frame
        }
    }

    fun replaySince(lastEventId: String?): SseReplayResult {
        val raw = lastEventId?.trim().orEmpty()
        synchronized(lock) {
            val latest = nextSeq - 1L
            if (raw.isEmpty()) {
                return SseReplayResult.NoReplayNeeded(latest)
            }
            val parsed = parseEventId(raw)
                ?: return SseReplayResult.ResyncRequired("invalid_id", latest)
            if (parsed.first != hostEpoch) {
                return SseReplayResult.ResyncRequired("epoch_mismatch", latest)
            }
            val requestedSeq = parsed.second
            if (requestedSeq < 0L || requestedSeq > latest) {
                return SseReplayResult.ResyncRequired("seq_reset", latest)
            }
            if (requestedSeq == latest) {
                return SseReplayResult.Replay(emptyList(), latest)
            }
            if (requestedSeq < evictedThroughSeq) {
                return SseReplayResult.ResyncRequired("evicted", latest)
            }
            val missed = ring.filter { it.seq > requestedSeq }
            return SseReplayResult.Replay(missed, latest)
        }
    }

    companion object {
        const val DEFAULT_CAPACITY = 1_000

        internal fun parseEventId(raw: String): Pair<Long, Long>? {
            val idx = raw.indexOf(':')
            if (idx <= 0 || idx >= raw.lastIndex) return null
            val epoch = raw.substring(0, idx).toLongOrNull() ?: return null
            val seq = raw.substring(idx + 1).toLongOrNull() ?: return null
            return epoch to seq
        }
    }
}

internal class SseEventHub(
    private val controller: SoraController,
    private val json: Json,
    private val serverScope: CoroutineScope,
    val hostEpoch: Long = System.currentTimeMillis(),
    capacity: Int = SseReplayBuffer.DEFAULT_CAPACITY,
) {
    private val buffer = SseReplayBuffer(hostEpoch = hostEpoch, capacity = capacity)
    private val _liveFrames = MutableSharedFlow<SseReplayFrame>(extraBufferCapacity = 512)
    val liveFrames: SharedFlow<SseReplayFrame> = _liveFrames.asSharedFlow()

    private val started = AtomicBoolean(false)
    private val collectorsReady = CompletableDeferred<Unit>()

    suspend fun ensureStarted() {
        if (started.compareAndSet(false, true)) {
            startCollectors()
            collectorsReady.complete(Unit)
        } else {
            collectorsReady.await()
        }
    }

    fun replaySince(lastEventId: String?): SseReplayResult = buffer.replaySince(lastEventId)

    fun latestSeq(): Long = buffer.latestSeq()

    fun hasActiveSubscribers(): Boolean = _liveFrames.subscriptionCount.value > 0

    internal fun publish(eventName: String, payload: SseEventPayload) {
        val encoded = json.encodeToString(SseEventPayload.serializer(), payload)
        val frame = buffer.record(
            eventName = eventName,
            encodedJson = encoded,
            lowPriority = eventName in LOW_PRIORITY_SSE_EVENTS,
        )
        _liveFrames.tryEmit(frame)
    }

    private fun startCollectors() {
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.runtimeHost.events.collect { sessionEvt ->
                val triggerPct = controller.settingsStore.current().compactionTriggerPercent
                val mapped = mapRuntimeEventToSse(sessionEvt.sessionId, sessionEvt.event, triggerPct)
                if (mapped != null) publish(mapped.type, mapped)
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.passiveRemoteEventsFlow.collect { sessionEvt ->
                val triggerPct = controller.settingsStore.current().compactionTriggerPercent
                val mapped = mapRuntimeEventToSse(sessionEvt.sessionId, sessionEvt.event, triggerPct)
                if (mapped != null) publish(mapped.type, mapped)
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.superThreadEventsFlow.collect { evt ->
                val triggerPct = controller.settingsStore.current().compactionTriggerPercent
                val mapped = mapRuntimeEventToSse(
                    SuperRuntime.SUPER_THREAD_SESSION_ID,
                    evt,
                    triggerPct,
                    prefix = "super_",
                )
                if (mapped != null) publish(mapped.type, mapped)
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.superQuestionChangedFlow.collect { tag ->
                publish(
                    "questions_changed",
                    SseEventPayload(type = "questions_changed", status = "super:$tag"),
                )
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.dispatchProgressFlow.collect { evt ->
                val mapped = mapDispatchProgressEventToSse(evt)
                publish(mapped.type, mapped)
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.questionCenter.pending.drop(1).collect { list ->
                publish(
                    "questions_changed",
                    SseEventPayload(type = "questions_changed", status = list.size.toString()),
                )
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.runtimeHost.interruptedRuns.drop(1).collect { list ->
                publish(
                    "interrupted_changed",
                    SseEventPayload(type = "interrupted_changed", status = list.size.toString()),
                )
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.relayDevicesChangedFlow.collect { tag ->
                publish(
                    "devices_changed",
                    SseEventPayload(type = "devices_changed", status = tag),
                )
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.relaySyncEventsFlow.collect { evt ->
                if (evt.kind == "model_changed" || evt.kind == "capabilities_changed") {
                    val botWorkspaceId = "remote:${evt.deviceId}:${evt.botId}"
                    val mirrorSessionId = controller.runtimeHost.botSessionId(botWorkspaceId)
                    publish(
                        "sync:${evt.kind}",
                        SseEventPayload(
                            type = "sync:${evt.kind}",
                            sessionId = mirrorSessionId,
                            botId = botWorkspaceId,
                            deviceId = evt.deviceId,
                            providerId = evt.provider,
                            modelId = evt.modelId,
                            thinkingLevel = evt.thinkingLevel,
                        ),
                    )
                }
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.superHostChangedFlow.collect { tag ->
                publish(
                    "super_host_changed",
                    SseEventPayload(type = "super_host_changed", status = tag),
                )
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.superStateChangedFlow.collect { tag ->
                publish(
                    "super_state_changed",
                    SseEventPayload(type = "super_state_changed", status = tag),
                )
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.goalService.goals.drop(1).collect { goalsMap ->
                publish(
                    "goal_changed",
                    SseEventPayload(type = "goal_changed", status = goalsMap.size.toString()),
                )
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.jobRegistry.jobs
                .map { list -> list.map { "${it.id}:${it.status}:${it.exitCode}:${it.detail}" } }
                .distinctUntilChanged()
                .drop(1)
                .collect { sig ->
                    publish(
                        "jobs_changed",
                        SseEventPayload(type = "jobs_changed", status = sig.size.toString()),
                    )
                }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.inboxStore.items.drop(1).collect { list ->
                publish(
                    "inbox_changed",
                    SseEventPayload(type = "inbox_changed", status = list.count { it.status == "unread" }.toString()),
                )
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.settingsChangedFlow.collect { tag ->
                publish(
                    "settings_changed",
                    SseEventPayload(type = "settings_changed", status = tag),
                )
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.botsChangedFlow.collect { tag ->
                publish(
                    "bots_changed",
                    SseEventPayload(type = "bots_changed", status = tag),
                )
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.groupCoordinator.events.collect { evt ->
                when (evt) {
                    is io.github.sadami3066.sora.runtime.GroupRuntimeEvent.GroupsChanged -> publish(
                        "groups_changed",
                        SseEventPayload(
                            type = "groups_changed",
                            payload = json.encodeToString(
                                kotlinx.serialization.builtins.ListSerializer(ProjectGroupDto.serializer()),
                                evt.groups.map { it.toDto() },
                            ),
                        ),
                    )
                    is io.github.sadami3066.sora.runtime.GroupRuntimeEvent.GroupPreviewUpdated -> publish(
                        "group_preview_updated",
                        SseEventPayload(
                            type = "group_preview_updated",
                            groupId = evt.groupId,
                            payload = buildJsonObject {
                                put("groupId", evt.groupId)
                                put("lastMessagePreview", evt.lastMessagePreview?.let(::JsonPrimitive) ?: JsonNull)
                                put("lastMessageAt", evt.lastMessageAt?.let(::JsonPrimitive) ?: JsonNull)
                            }.toString(),
                        ),
                    )
                    is io.github.sadami3066.sora.runtime.GroupRuntimeEvent.MessageAdded -> publish(
                        "group_message_added",
                        SseEventPayload(
                            type = "group_message_added",
                            groupId = evt.groupId,
                            messageId = evt.message.id,
                            payload = json.encodeToString(GroupMessageDto.serializer(), evt.message.toDto()),
                        ),
                    )
                    is io.github.sadami3066.sora.runtime.GroupRuntimeEvent.ReplyUpdated -> publish(
                        "group_reply_updated",
                        SseEventPayload(
                            type = "group_reply_updated",
                            groupId = evt.groupId,
                            messageId = evt.messageId,
                            botRef = evt.reply.botRef,
                            payload = json.encodeToString(GroupReplyDto.serializer(), evt.reply.toDto()),
                        ),
                    )
                    is io.github.sadami3066.sora.runtime.GroupRuntimeEvent.ReplyTextDelta -> publish(
                        "group_reply_delta",
                        SseEventPayload(
                            type = "group_reply_delta",
                            groupId = evt.groupId,
                            messageId = evt.messageId,
                            botRef = evt.botRef,
                            runId = evt.runId,
                            delta = evt.delta,
                        ),
                    )
                    is io.github.sadami3066.sora.runtime.GroupRuntimeEvent.AttachmentTransferProgress -> publish(
                        "group_attachment_progress",
                        SseEventPayload(
                            type = "group_attachment_progress",
                            groupId = evt.groupId,
                            messageId = evt.messageId,
                            deviceId = evt.targetDeviceId,
                            status = evt.status,
                            payload = buildJsonObject {
                                put("groupId", evt.groupId)
                                put("messageId", evt.messageId)
                                put("attachmentId", evt.attachmentId)
                                put("targetDeviceId", evt.targetDeviceId)
                                put("transferred", evt.transferred)
                                put("total", evt.total)
                                put("status", evt.status)
                                evt.error?.let { put("error", it) }
                            }.toString(),
                        ),
                    )
                }
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.sessionUpdatedFlow.collect { sid ->
                publish(
                    "session_updated",
                    SseEventPayload(type = "session_updated", sessionId = sid),
                )
            }
        }
        serverScope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.sessionListChangedFlow.collect { sid ->
                publish(
                    "session_list_changed",
                    SseEventPayload(type = "session_list_changed", sessionId = sid.takeIf { it.isNotBlank() }),
                )
            }
        }
    }
}

internal fun mapDispatchProgressEventToSse(event: BotDispatchProgressEvent): SseEventPayload = when (event) {
    is BotDispatchProgressEvent.StatusChanged -> SseEventPayload(
        type = "dispatch_progress",
        botRef = event.botRef,
        dispatchId = event.dispatchId,
        status = event.status.name.lowercase(),
        text = event.activeStepText,
    )
    is BotDispatchProgressEvent.ApprovalRequested -> SseEventPayload(
        type = "dispatch_question",
        botRef = event.botRef,
        dispatchId = event.dispatchId,
        sessionId = event.question.sessionId,
        status = "requested",
        text = event.question.requestId,
    )
    is BotDispatchProgressEvent.ApprovalResolved -> SseEventPayload(
        type = "dispatch_question",
        botRef = event.botRef,
        dispatchId = event.dispatchId,
        status = "resolved",
        text = event.requestId,
    )
}

internal fun mapRuntimeEventToSse(
    sessionId: String,
    event: RuntimeEvent,
    compactionTriggerPercent: Int = 80,
    prefix: String = "",
): SseEventPayload? = when (event) {
    is RuntimeEvent.RunStarted -> SseEventPayload(
        type = "${prefix}run_started",
        sessionId = sessionId,
        runId = event.runId,
        text = event.prompt,
    )
    is RuntimeEvent.ActivityChanged -> SseEventPayload(
        type = "${prefix}activity_changed",
        sessionId = sessionId,
        runId = event.runId,
        activity = formatRuntimeActivity(event.activity),
    )
    is RuntimeEvent.TextDelta -> SseEventPayload(
        type = "${prefix}text_delta",
        sessionId = sessionId,
        runId = event.runId,
        text = event.text,
    )
    is RuntimeEvent.ReasoningDelta -> SseEventPayload(
        type = "${prefix}reasoning_delta",
        sessionId = sessionId,
        runId = event.runId,
        text = event.text,
    )
    is RuntimeEvent.ToolCallStarted -> SseEventPayload(
        type = "${prefix}tool_call_started",
        sessionId = sessionId,
        runId = event.runId,
        callId = event.callId,
        toolName = event.name,
    )
    is RuntimeEvent.ToolStarted -> SseEventPayload(
        type = "${prefix}tool_started",
        sessionId = sessionId,
        runId = event.runId,
        callId = event.callId,
        toolName = event.name,
        arguments = event.arguments,
    )
    is RuntimeEvent.ToolFinished -> SseEventPayload(
        type = "${prefix}tool_finished",
        sessionId = sessionId,
        runId = event.runId,
        callId = event.callId,
        toolName = event.name,
        output = event.result,
        images = event.payload.toToolImageDtos().takeIf { it.isNotEmpty() },
        isError = event.isError,
        durationMs = event.durationMs,
    )
    is RuntimeEvent.RunFinished -> SseEventPayload(
        type = "${prefix}run_finished",
        sessionId = sessionId,
        runId = event.runId,
        text = event.text,
        status = event.status.name.lowercase(),
    )
    is RuntimeEvent.RunFailed -> SseEventPayload(
        type = "${prefix}run_failed",
        sessionId = sessionId,
        runId = event.runId,
        text = event.message,
    )
    is RuntimeEvent.PluginCustomMessage -> SseEventPayload(
        type = "${prefix}custom_card",
        sessionId = sessionId,
        runId = event.runId,
        customType = event.customType,
        payload = event.payload,
        text = event.text,
    )
    is RuntimeEvent.QueueChanged -> SseEventPayload(
        type = "${prefix}queue_changed",
        sessionId = sessionId,
        runId = event.runId,
        steering = event.steering,
        followUp = event.followUp,
    )
    is RuntimeEvent.QueuedInputsDropped -> SseEventPayload(
        type = "${prefix}queue_dropped",
        sessionId = sessionId,
        runId = event.runId,
        followUp = event.texts,
    )
    is RuntimeEvent.UserInputAdmitted -> SseEventPayload(
        type = "${prefix}user_input_admitted",
        sessionId = sessionId,
        runId = event.runId,
        text = event.text,
    )
    is RuntimeEvent.TurnInjected -> SseEventPayload(
        type = "${prefix}turn_injected",
        sessionId = sessionId,
        runId = event.runId,
        text = event.text,
    )
    is RuntimeEvent.SessionRemoved -> SseEventPayload(
        type = "${prefix}session_removed",
        sessionId = sessionId,
    )
    is RuntimeEvent.BotSessionReset -> SseEventPayload(
        type = "${prefix}bot_session_reset",
        sessionId = event.newSessionId,
        botId = event.botId,
    )
    is RuntimeEvent.SessionListChanged -> SseEventPayload(
        type = "${prefix}session_list_changed",
        sessionId = sessionId,
    )
    is RuntimeEvent.CapabilitiesChanged -> SseEventPayload(
        type = "${prefix}capabilities_changed",
        sessionId = sessionId,
        runId = event.runId,
        text = formatTurnNotice(io.github.sadami3066.sora.runtime.TurnNotice.CapabilitiesChanged(event.delta)),
        capabilitiesDelta = event.delta.toDto(),
    )
    is UsageChanged -> SseEventPayload(
        type = "${prefix}usage_changed",
        sessionId = sessionId,
        runId = event.runId,
        usage = event.usage.toDto(compactionTriggerPercent),
    )
    is NoticeEvent -> SseEventPayload(
        type = "${prefix}notice",
        sessionId = sessionId,
        runId = event.runId,
        text = formatTurnNotice(event.notice),
        capabilitiesDelta = (event.notice as? io.github.sadami3066.sora.runtime.TurnNotice.CapabilitiesChanged)?.delta?.toDto(),
    )
    is BackgroundTurnStarted -> SseEventPayload(
        type = "${prefix}run_started",
        sessionId = sessionId,
        runId = event.runId,
    )
}

internal fun formatRuntimeActivity(activity: RuntimeActivity?): String? = when (activity) {
    null -> null
    RuntimeActivity.Thinking -> "thinking"
    is RuntimeActivity.Retrying -> "retrying:${activity.attempt}"
    RuntimeActivity.Compacting -> "compacting"
    RuntimeActivity.CompactionFailed -> "compaction_failed"
    is RuntimeActivity.RunningTool -> "tool:${activity.name}"
}
