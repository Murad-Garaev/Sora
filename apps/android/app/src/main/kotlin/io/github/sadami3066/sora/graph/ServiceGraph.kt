package io.github.sadami3066.sora.graph

import io.github.sadami3066.sora.data.DevPackageManager
import io.github.sadami3066.sora.data.DevPackageNotifier
import io.github.sadami3066.sora.data.DevPackageStrings
import io.github.sadami3066.sora.runtime.JobRegistry
import io.github.sadami3066.sora.runtime.TimerService
import io.github.sadami3066.sora.service.LinuxJobRunner
import io.github.sadami3066.sora.service.NotificationCenter
import io.github.sadami3066.sora.service.ProcessRuntime
import java.io.File

internal class ServiceGraph(private val deps: ServiceGraphDeps) {
    val notificationCenter: NotificationCenter by lazy {
        NotificationCenter(
            context = deps.uiContext,
            runtime = deps.host(),
            store = deps.conversationStore(),
            pendingQuestions = deps.questionCenter.pending,
            superRuntime = deps.superRuntime(),
            goalTerminalEvents = deps.goalTerminalEvents,
        )
    }

    val timerService: TimerService by lazy {
        TimerService(
            deps.host(),
            deps.timerStore,
            deps.scope,
            intentsFile = File(deps.appContext.filesDir, "timers/delivery-intents.json"),
        )
    }

    val jobRegistry: JobRegistry by lazy {
        JobRegistry(
            scope = deps.scope,
            notifier = { sessionId, notice, prompt ->
                deps.host().deliverBackgroundTurn(sessionId, notice, prompt, io.github.sadami3066.sora.runtime.TurnSource.JOB)
            },
            wakeEnabled = { deps.jobWake.value },
            runnerFactory = { cwd -> LinuxJobRunner(deps.hostEnvironment, cwd) },
            maxRunningPerSession = { 10 },
            directory = File(deps.appContext.filesDir, "state/jobs"),
        )
    }

    val devPackageManager: DevPackageManager by lazy {
        DevPackageManager(
            strings = DevPackageStrings { resId, args -> deps.uiContext.getString(resId, *args) },
            hostEnvironment = deps.hostEnvironment,
            cwd = deps.devPackagesCwd,
            ready = deps.devPackagesReady,
            notifier = object : DevPackageNotifier {
                override fun clearInstallNotification() = notificationCenter.clearInstallNotification()

                override fun notifyInstall(label: String, stage: String?, progress: Int?) =
                    notificationCenter.notifyInstall(label, stage, progress)

                override fun notifyInstallFinished(label: String, success: Boolean, error: String?) =
                    notificationCenter.notifyInstallFinished(label, success, error)
            },
            routeSelector = deps.downloadRouteSelector,
        )
    }

    val processRuntime: ProcessRuntime by lazy {
        ProcessRuntime(
            scope = deps.scope,
            prepare = deps.prepare,
            installBundledSkills = deps.installBundledSkills,
            startPlugins = { deps.pluginManager().start() },
            refreshPluginsIfStale = { deps.pluginManager().refreshIfStale(it) },
            reconfigureHost = { deps.host().reconfigure() },
            ensureHostStarted = { deps.host().ensureStarted() },
            syncSkills = { deps.skillRepository.syncIfChanged() },
            diagnosticsDir = File(deps.appContext.filesDir, "diagnostics"),
        )
    }
}
