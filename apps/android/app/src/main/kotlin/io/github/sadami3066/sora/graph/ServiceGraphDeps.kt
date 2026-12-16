package io.github.sadami3066.sora.graph

import android.content.Context
import io.github.sadami3066.sora.conversation.ConversationStore
import io.github.sadami3066.sora.data.DownloadRouteSelector
import io.github.sadami3066.sora.data.SkillRepository
import io.github.sadami3066.sora.plugin.manager.PluginManagerFacade
import io.github.sadami3066.sora.runtime.AgentRuntimeHost
import io.github.sadami3066.sora.runtime.GoalTerminalEvent
import io.github.sadami3066.sora.runtime.host.HostEnvironmentProvider
import io.github.sadami3066.sora.runtime.QuestionCenter
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.TimerStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

internal class ServiceGraphDeps(
    val appContext: Context,
    val uiContext: Context,
    val scope: CoroutineScope,
    val host: () -> AgentRuntimeHost,
    val conversationStore: () -> ConversationStore,
    val superRuntime: () -> SuperRuntime,
    val questionCenter: QuestionCenter,
    val goalTerminalEvents: SharedFlow<GoalTerminalEvent>? = null,
    val timerStore: TimerStore,
    val pluginManager: () -> PluginManagerFacade,
    val skillRepository: SkillRepository,
    val installBundledSkills: suspend () -> Unit,
    val prepare: suspend () -> Unit,
    val jobWake: StateFlow<Boolean>,
    val hostEnvironment: HostEnvironmentProvider,
    val devPackagesCwd: () -> String,
    val devPackagesReady: () -> Boolean,
    val downloadRouteSelector: DownloadRouteSelector,
)
