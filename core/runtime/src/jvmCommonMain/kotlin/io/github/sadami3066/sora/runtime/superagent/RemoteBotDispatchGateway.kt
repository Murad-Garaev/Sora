package io.github.sadami3066.sora.runtime.superagent

import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.BotDispatchMilestone
import io.github.sadami3066.sora.runtime.BotDispatchProgressEvent
import io.github.sadami3066.sora.runtime.BotDispatchRecord
import io.github.sadami3066.sora.runtime.BotInspectResult
import io.github.sadami3066.sora.runtime.DispatchedArtifactRef
import io.github.sadami3066.sora.runtime.ImagePart
import io.github.sadami3066.sora.runtime.QuestionAnswer
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Bridge for Sora to dispatch and control remote paired-device Bots over Relay
 * without a separate Worker abstraction.
 */
interface RemoteBotDispatchGateway {
    val progressEvents: SharedFlow<BotDispatchProgressEvent>
    val milestones: SharedFlow<BotDispatchMilestone>
    val deviceLinkEvents: Flow<Pair<String, Boolean>>
        get() = emptyFlow()

    suspend fun dispatch(
        blueprint: BotBlueprint,
        dispatchId: String,
        message: String,
        images: List<ImagePart> = emptyList(),
        attachmentPaths: List<String> = emptyList(),
    ): BotDispatchRecord

    suspend fun steer(blueprint: BotBlueprint, message: String)

    suspend fun stop(blueprint: BotBlueprint)

    suspend fun inspect(blueprint: BotBlueprint, tail: Int = 30): BotInspectResult

    suspend fun compact(blueprint: BotBlueprint)

    suspend fun answerQuestion(
        blueprint: BotBlueprint,
        requestId: String,
        answers: List<QuestionAnswer>,
        bySuper: Boolean = true,
    )

    suspend fun dismissQuestion(
        blueprint: BotBlueprint,
        requestId: String,
        bySuper: Boolean = true,
    )

    suspend fun stageInputFile(
        deviceId: String,
        botId: String,
        relativePath: String,
        file: File,
    ): String? = null

    suspend fun resolveArtifactFile(artifact: DispatchedArtifactRef): File? = null

    suspend fun reattachActiveDispatches(dispatches: List<BotDispatchRecord>) {}

    suspend fun probeDispatchState(record: BotDispatchRecord) {}

    fun markDeviceOffline(deviceId: String) {}

    fun markDeviceOnline(deviceId: String) {}

    suspend fun setBotEnabledInSuper(blueprint: BotBlueprint, enabled: Boolean) {}
}
