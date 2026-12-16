package io.github.sadami3066.sora.runtime.superagent

import io.github.sadami3066.sora.runtime.AssistantMessage
import io.github.sadami3066.sora.runtime.AssistantRole
import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.BotDispatchMilestone
import io.github.sadami3066.sora.runtime.BotDispatchProgressEvent
import io.github.sadami3066.sora.runtime.BotDispatchRecord
import io.github.sadami3066.sora.runtime.BotDispatchStatus
import io.github.sadami3066.sora.runtime.BotDispatchTurnResult
import io.github.sadami3066.sora.runtime.BotInspectResult
import io.github.sadami3066.sora.runtime.DispatchAccepted
import io.github.sadami3066.sora.runtime.DispatchedArtifactRef
import io.github.sadami3066.sora.runtime.DispatchedCardRef
import io.github.sadami3066.sora.runtime.ImagePart
import io.github.sadami3066.sora.runtime.ModelConfig
import io.github.sadami3066.sora.runtime.ModelOption
import io.github.sadami3066.sora.runtime.PendingQuestion
import io.github.sadami3066.sora.runtime.ProviderDirectory
import io.github.sadami3066.sora.runtime.ProviderSummary
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.runtime.QuestionCenter
import io.github.sadami3066.sora.runtime.QuestionOption
import io.github.sadami3066.sora.runtime.QuestionOutcome
import io.github.sadami3066.sora.runtime.RunStatus
import io.github.sadami3066.sora.runtime.RuntimeEvent
import io.github.sadami3066.sora.runtime.RuntimeWorkspace
import io.github.sadami3066.sora.runtime.SessionRuntimeEvent
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.SuperRuntimeSettings
import io.github.sadami3066.sora.runtime.SuperTimerSaveRequest
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.runtime.TimerService
import io.github.sadami3066.sora.runtime.TimerStore
import io.github.sadami3066.sora.runtime.TurnSource
import io.github.sadami3066.sora.runtime.UserQuestion
import io.github.sadami3066.sora.runtime.testing.FakeAgentRuntime
import io.github.sadami3066.sora.runtime.testing.FakeSessionHandle
import io.github.sadami3066.sora.runtime.testing.fakeModel
import io.github.sadami3066.sora.sdk.ai.Model
import io.github.sadami3066.sora.sdk.ai.PlainTextContent
import io.github.sadami3066.sora.sdk.ai.UserMessage
import io.github.sadami3066.sora.sdk.coding.session.QueueBehavior
import java.io.File
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SuperOrchestratorTest {
    private lateinit var root: File
    private lateinit var superDir: File
    private var nowMs = 1_760_000_000_000L

    @Before
    fun setUp() {
        root = Files.createTempDirectory("super-orchestrator-test").toFile()
        superDir = File(root, "super")
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun enforcesEnabledBotsCoalescesMilestonesResolvesArtifactsAndArchivesSuperOnly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runtime = FakeAgentRuntime()
        runtime.workspaceList += listOf(
            RuntimeWorkspace("home", "Sora", File(root, "bots/home/workspace").apply { mkdirs() }.absolutePath, isHome = true),
            RuntimeWorkspace("coding", "Coder", File(root, "bots/coding/workspace").apply { mkdirs() }.absolutePath),
        )
        val tracker = BotDispatchTracker(superDir, ioDispatcher = dispatcher, clock = { nowMs })
        val routerHandles = mutableListOf<FakeSessionHandle>()
        val remoteFile = File(root, "remote-report.html").apply { writeText("<html>ok</html>") }
        val localFile = File(root, "local-out.txt").apply { writeText("local content") }
        val fakeRemote = FakeRemoteBotGateway(remoteFile)
        lateinit var capturedGateway: BotOrchestrationGateway

        val orchestrator = SuperOrchestrator(
            dispatchTracker = tracker,
            runtimeHost = runtime,
            remoteDispatchGateway = fakeRemote,
            localBotsProvider = {
                runtime.workspaces().map { ws ->
                    BotBlueprint(
                        ref = SuperRuntime.localBotRef(ws.id),
                        botId = ws.id,
                        name = ws.name,
                        cwdPlaceholderOrName = ws.name,
                    )
                }
            },
            scope = backgroundScope,
            coalesceWindowMs = 200L,
            watchdogIntervalMs = 0L,
            clock = { nowMs },
            threadEngineFactory = { gateway, _, _ ->
                capturedGateway = gateway
                newThreadEngine(dispatcher, routerHandles)
            },
        )
        orchestrator.ensureStarted()

        // Default whitelist enabled = true for all bots; disabling blocks dispatch.
        assertTrue(orchestrator.blueprints.value.all { it.enabledInSuper })
        orchestrator.setBotEnabledInSuper(SuperRuntime.localBotRef("coding"), false)
        assertFalse(orchestrator.blueprints.value.first { it.botId == "coding" }.enabledInSuper)
        assertFalse(runtime.workspaces().first { it.id == "coding" }.enabledInSuper)

        val rejected = runCatching { capturedGateway.sendToBot("coding", "Refactor app") }.exceptionOrNull()
        assertTrue(rejected is IllegalArgumentException)

        orchestrator.setBotEnabledInSuper(SuperRuntime.localBotRef("coding"), true)
        val d1 = capturedGateway.sendToBot("home", "Task A")
        val d2 = capturedGateway.sendToBot("coding", "Task B")
        assertEquals(2, orchestrator.activeDispatches.value.size)

        // Emit completions from both local bots -> coalesced into one [Bot update]
        val routerHandle = routerHandles.single()
        routerHandle.busy = true
        val artLocal = DispatchedArtifactRef(
            artifactId = "art_local",
            botRef = d1.botRef,
            kind = "file",
            path = localFile.absolutePath,
            name = "local-out.txt",
        )
        val card1 = DispatchedCardRef(
            cardId = "card-1",
            botRef = d2.botRef,
            toolName = "weather",
            title = "Beijing",
        )
        runtime.dispatchResults.tryEmit(
            BotDispatchTurnResult(
                dispatchId = d1.dispatchId,
                botId = "home",
                sessionId = "bot:home",
                runId = "r1",
                status = RunStatus.DONE,
                summaryText = "Home completed",
                artifacts = listOf(artLocal),
                finishedAt = nowMs + 10L,
            ),
        )
        runtime.dispatchResults.tryEmit(
            BotDispatchTurnResult(
                dispatchId = d2.dispatchId,
                botId = "coding",
                sessionId = "bot:coding",
                runId = "r2",
                status = RunStatus.DONE,
                summaryText = "Coding completed",
                cards = listOf(card1),
                finishedAt = nowMs + 20L,
            ),
        )
        runCurrent()
        advanceTimeBy(300L)
        runCurrent()

        val receipt = routerHandle.prompts.lastOrNull()?.text.orEmpty()
        assertTrue(receipt.startsWith("[Bot update]"))
        assertTrue(receipt.contains(d1.dispatchId))
        assertTrue(receipt.contains(d2.dispatchId))
        assertTrue(receipt.contains("bot-artifact://${d1.botRef}/art_local"))
        assertTrue(receipt.contains("card-1"))
        assertEquals(localFile, orchestrator.resolveArtifactFile("bot-artifact://${d1.botRef}/art_local"))
        assertEquals("Beijing", orchestrator.cardById("card-1")?.title)

        // Archive Sora only: Bots and whitelist untouched
        routerHandle.busy = false
        orchestrator.archiveAndResetSuper()
        runCurrent()
        assertTrue(orchestrator.blueprints.value.first { it.botId == "coding" }.enabledInSuper)
    }

    @Test
    fun bidirectionalQuestionSyncsAcrossBotUiAndSoraUi() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runtime = FakeAgentRuntime()
        runtime.workspaceList += RuntimeWorkspace("home", "Sora", File(root, "bots/home/workspace").apply { mkdirs() }.absolutePath, isHome = true)
        runtime.bindBotSession("home", "bot:home")
        val questionCenter = QuestionCenter()
        val tracker = BotDispatchTracker(superDir, ioDispatcher = dispatcher, clock = { nowMs })
        val routerHandles = mutableListOf<FakeSessionHandle>()
        lateinit var capturedGateway: BotOrchestrationGateway

        val orchestrator = SuperOrchestrator(
            dispatchTracker = tracker,
            runtimeHost = runtime,
            localQuestionCenter = questionCenter,
            localBotsProvider = {
                listOf(BotBlueprint(SuperRuntime.localBotRef("home"), "home", "Sora"))
            },
            scope = backgroundScope,
            watchdogIntervalMs = 0L,
            clock = { nowMs },
            threadEngineFactory = { gateway, _, _ ->
                capturedGateway = gateway
                newThreadEngine(dispatcher, routerHandles)
            },
        )
        orchestrator.ensureStarted()

        val record = capturedGateway.sendToBot("home", "Deploy build")
        runCurrent()

        val askResultDeferred = CompletableDeferred<QuestionOutcome>()
        val askJob = backgroundScope.launch {
            askResultDeferred.complete(
                questionCenter.ask(
                    sessionId = "bot:home",
                    toolCallId = "tc-deploy",
                    questions = listOf(
                        UserQuestion(
                            id = "env",
                            header = "Environment",
                            question = "Deploy target?",
                            options = listOf(QuestionOption("Staging"), QuestionOption("Prod")),
                        ),
                    ),
                ),
            )
        }
        runCurrent()

        assertEquals(1, orchestrator.pendingBotQuestions.value.size)
        val pending = orchestrator.pendingBotQuestions.value.single()
        assertEquals(BotDispatchStatus.WAITING_INPUT, tracker.activeDispatchById(record.dispatchId)?.status)

        // User answers from Sora UI -> unlocks QuestionCenter AND updates dispatch status back to RUNNING
        orchestrator.answerBotQuestion(
            botRef = record.botRef,
            requestId = pending.requestId,
            answers = listOf(QuestionAnswer(questionId = "env", selected = listOf("Staging"))),
        )
        runCurrent()
        val outcome = askResultDeferred.await()
        assertTrue(outcome is QuestionOutcome.Answered)
        assertTrue(orchestrator.pendingBotQuestions.value.isEmpty())
        assertEquals(BotDispatchStatus.RUNNING, tracker.activeDispatchById(record.dispatchId)?.status)
        askJob.cancel()

        // Now ask again and answer directly on Bot's QuestionCenter -> Sora syncs and clears pending
        val secondOutcomeDeferred = CompletableDeferred<QuestionOutcome>()
        val secondJob = backgroundScope.launch {
            secondOutcomeDeferred.complete(
                questionCenter.ask(
                    sessionId = "bot:home",
                    toolCallId = "tc-2",
                    questions = listOf(UserQuestion("confirm", "Confirm", "Continue?")),
                ),
            )
        }
        runCurrent()
        assertEquals(1, orchestrator.pendingBotQuestions.value.size)
        val q2 = orchestrator.pendingBotQuestions.value.single()
        questionCenter.answer(q2.requestId, listOf(QuestionAnswer("confirm", custom = "Yes")))
        runCurrent()
        assertTrue(orchestrator.pendingBotQuestions.value.isEmpty())
        assertEquals(BotDispatchStatus.RUNNING, tracker.activeDispatchById(record.dispatchId)?.status)
        secondJob.cancel()
    }

    @Test
    fun busyBotQueuesDispatchesAndPromotesFifoWithoutClobbering() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runtime = FakeAgentRuntime()
        runtime.workspaceList += RuntimeWorkspace("coder", "Coder", File(root, "bots/coder/workspace").apply { mkdirs() }.absolutePath)
        runtime.bindBotSession("coder", "bot:coder")
        runtime.setBusy(setOf("bot:coder"))
        val tracker = BotDispatchTracker(superDir, ioDispatcher = dispatcher, clock = { nowMs })
        val routerHandles = mutableListOf<FakeSessionHandle>()
        lateinit var capturedGateway: BotOrchestrationGateway

        val orchestrator = SuperOrchestrator(
            dispatchTracker = tracker,
            runtimeHost = runtime,
            localBotsProvider = {
                listOf(BotBlueprint(SuperRuntime.localBotRef("coder"), "coder", "Coder"))
            },
            scope = backgroundScope,
            watchdogIntervalMs = 0L,
            clock = { nowMs },
            threadEngineFactory = { gateway, _, _ ->
                capturedGateway = gateway
                newThreadEngine(dispatcher, routerHandles)
            },
        )
        orchestrator.ensureStarted()

        val first = capturedGateway.sendToBot("coder", "Queued one")
        nowMs += 10L
        val second = capturedGateway.sendToBot("coder", "Queued two")
        assertEquals(BotDispatchStatus.QUEUED, first.status)
        assertEquals(BotDispatchStatus.QUEUED, second.status)
        assertEquals(2, orchestrator.activeDispatches.value.size)

        // When user chat finishes and RuntimeRuns injects the oldest queued Sora dispatch,
        // SuperOrchestrator promotes first (QUEUED -> RUNNING) while second stays QUEUED.
        runtime.events.tryEmit(
            SessionRuntimeEvent("bot:coder", RuntimeEvent.TurnInjected("r-q1", "Queued one", null, TurnSource.SORA_DISPATCH)),
        )
        runCurrent()
        assertEquals(BotDispatchStatus.RUNNING, tracker.activeDispatchById(first.dispatchId)?.status)
        assertEquals(BotDispatchStatus.QUEUED, tracker.activeDispatchById(second.dispatchId)?.status)

        // Stopping dispatched bot cancels both active and queued dispatches
        orchestrator.stopDispatchedBot(first.botRef)
        runCurrent()
        assertTrue(orchestrator.activeDispatches.value.isEmpty())
        assertEquals(listOf("coder" to true), runtime.stoppedBots)
    }

    @Test
    fun stagesAttachmentsAndHandlesRemoteBotsAndOfflineRejection() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runtime = FakeAgentRuntime()
        val localWs = File(root, "bots/home/workspace").apply { mkdirs() }
        runtime.workspaceList += RuntimeWorkspace("home", "Sora", localWs.absolutePath, isHome = true)
        val tracker = BotDispatchTracker(superDir, ioDispatcher = dispatcher, clock = { nowMs })
        val routerHandles = mutableListOf<FakeSessionHandle>()
        val remoteArtifact = File(root, "remote-log.txt").apply { writeText("remote logs") }
        val localNote = File(root, "notes.md").apply { writeText("# Note") }
        val localImg = File(root, "shot.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val fakeRemote = FakeRemoteBotGateway(remoteArtifact) { nowMs }
        var remoteOnline = true
        lateinit var capturedGateway: BotOrchestrationGateway

        val orchestrator = SuperOrchestrator(
            dispatchTracker = tracker,
            runtimeHost = runtime,
            localBotWorkspaceDirProvider = { localWs },
            remoteDispatchGateway = fakeRemote,
            localBotsProvider = {
                listOf(BotBlueprint(SuperRuntime.localBotRef("home"), "home", "Sora"))
            },
            remoteBotsProvider = {
                listOf(
                    BotBlueprint(
                        ref = SuperRuntime.remoteBotRef("dev-mac", "builder"),
                        botId = "builder",
                        name = "Mac Builder",
                        deviceId = "dev-mac",
                        deviceName = "Mac",
                        online = remoteOnline,
                    ),
                )
            },
            imageNormalizer = { file -> if (file.extension == "png") ImagePart("base64", "image/png") else null },
            scope = backgroundScope,
            watchdogIntervalMs = 0L,
            clock = { nowMs },
            threadEngineFactory = { gateway, _, _ ->
                capturedGateway = gateway
                newThreadEngine(dispatcher, routerHandles)
            },
        )
        orchestrator.ensureStarted()

        val localRecord = capturedGateway.sendToBot(
            botQuery = "home",
            message = "Inspect note and screenshot",
            attachmentPaths = listOf(localNote.absolutePath, localImg.absolutePath),
        )
        assertEquals(1, runtime.dispatches.size)
        val sent = runtime.dispatches.single()
        assertEquals(1, sent.images.size)
        assertEquals("image/png", sent.images.single().mimeType)
        assertTrue(sent.text.contains("inbox/${localRecord.dispatchId}"))

        val remoteRecord = capturedGateway.sendToBot("builder", "Run tests", listOf(localNote.absolutePath))
        assertEquals("dev-mac", remoteRecord.deviceId)
        assertEquals(1, fakeRemote.dispatches.size)
        capturedGateway.steerBot("builder", "Focus on unit tests")
        capturedGateway.compactBot("builder")
        val inspect = capturedGateway.inspectBot("builder", tail = 10)
        assertEquals("builder", inspect.botId)

        fakeRemote.emitMilestone(
            BotDispatchMilestone.Completed(
                dispatchId = remoteRecord.dispatchId,
                botRef = remoteRecord.botRef,
                botName = "Mac Builder",
                summary = "Tests passed",
                artifacts = listOf(
                    DispatchedArtifactRef(
                        artifactId = "r-log",
                        botRef = remoteRecord.botRef,
                        kind = "file",
                        path = "",
                        name = "remote-log.txt",
                        remoteDeviceId = "dev-mac",
                        remoteBotId = "builder",
                        remoteArtifactId = "r-log",
                    ),
                ),
            ),
        )
        runCurrent()
        assertEquals(remoteArtifact, orchestrator.resolveArtifactFile("bot-artifact://${remoteRecord.botRef}/r-log"))

        remoteOnline = false
        orchestrator.refreshBlueprints()
        val offlineError = runCatching { capturedGateway.sendToBot("builder", "Should fail") }.exceptionOrNull()
        assertTrue(offlineError is IllegalStateException)
    }

    @Test
    fun handoverAndSuperTimersUseTargetBotIdWithoutWorkers() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val zone = ZoneOffset.UTC
        val runtime = FakeAgentRuntime()
        runtime.workspaceList += RuntimeWorkspace("home", "Sora", File(root, "bots/home/workspace").apply { mkdirs() }.absolutePath, isHome = true)
        val timerStore = TimerStore(File(root, "timers"), Clock.fixed(Instant.ofEpochMilli(nowMs), zone)) { zone }
        val timerService = TimerService(runtime, timerStore, backgroundScope, Clock.fixed(Instant.ofEpochMilli(nowMs), zone), ioDispatcher = dispatcher)
        val tracker = BotDispatchTracker(File(root, "super-a"), ioDispatcher = dispatcher, clock = { nowMs })
        val routerHandles = mutableListOf<FakeSessionHandle>()

        val source = SuperOrchestrator(
            dispatchTracker = tracker,
            runtimeHost = runtime,
            localBotsProvider = { listOf(BotBlueprint("bot:dev-a:home", "home", "Sora", deviceId = "dev-a", deviceName = "Phone")) },
            timerService = { timerService },
            scope = backgroundScope,
            coalesceWindowMs = 0L,
            watchdogIntervalMs = 0L,
            selfDeviceIdProvider = { "dev-a" },
            clock = { nowMs },
            threadEngineFactory = { _, _, _ -> newThreadEngine(dispatcher, routerHandles, dir = File(root, "super-a")) },
        )
        source.ensureStarted()
        source.saveSuperTimer(
            id = null,
            request = SuperTimerSaveRequest(
                name = "Standup",
                prompt = "Morning sync",
                triggerType = "daily",
                time = "09:00",
                targetBotId = SuperRuntime.SORA_TIMER_TARGET,
            ),
        )
        source.saveSuperTimer(
            id = null,
            request = SuperTimerSaveRequest(
                name = "Team Release",
                prompt = "Ship build",
                triggerType = "daily",
                time = "11:00",
                targetBotId = SuperRuntime.groupTimerTarget("grp_release"),
                targetMemberBotRefs = listOf("bot:dev-a:home"),
            ),
        )
        timerService.create(
            io.github.sadami3066.sora.runtime.NewTimer(
                name = "Bot Clean",
                prompt = "Cleanup",
                trigger = io.github.sadami3066.sora.runtime.TimerTrigger.Daily(java.time.LocalTime.of(10, 0)),
                targetBotId = "home",
            ),
        )
        assertEquals(listOf("Standup", "Team Release"), source.listSuperTimers().map { it.name })
        source.setBotEnabledInSuper("bot:dev-a:home", false)

        val snapshot = source.pauseAndExportForHandover("dev-a", "Phone", epoch = 2L, abortIfBusy = false)
        assertFalse(source.isHostActive())
        assertEquals(2, snapshot.timers.size)
        assertEquals(SuperRuntime.SORA_TIMER_TARGET, snapshot.timers[0].targetBotId)
        assertEquals(SuperRuntime.groupTimerTarget("grp_release"), snapshot.timers[1].targetBotId)
        assertEquals(listOf("bot:dev-a:home"), snapshot.timers[1].targetMemberBotRefs)
        assertEquals(false, snapshot.canonicalWhitelist["bot:dev-a:home"])

        // Import onto target device
        val targetTracker = BotDispatchTracker(File(root, "super-b"), ioDispatcher = dispatcher, clock = { nowMs })
        val targetTimerStore = TimerStore(File(root, "timers-b"), Clock.fixed(Instant.ofEpochMilli(nowMs), zone)) { zone }
        val targetTimerService = TimerService(runtime, targetTimerStore, backgroundScope, Clock.fixed(Instant.ofEpochMilli(nowMs), zone), ioDispatcher = dispatcher)
        val target = SuperOrchestrator(
            dispatchTracker = targetTracker,
            runtimeHost = runtime,
            localBotsProvider = { listOf(BotBlueprint("bot:dev-b:home", "home", "Sora", deviceId = "dev-b", deviceName = "Desktop")) },
            timerService = { targetTimerService },
            scope = backgroundScope,
            coalesceWindowMs = 0L,
            watchdogIntervalMs = 0L,
            selfDeviceIdProvider = { "dev-b" },
            clock = { nowMs },
            threadEngineFactory = { _, _, _ -> newThreadEngine(dispatcher, routerHandles, dir = File(root, "super-b")) },
        )
        target.importHostSnapshot(snapshot, selfDeviceId = "dev-b", archiveExistingLocal = true)
        assertTrue(target.isHostActive())
        val importedTimers = target.listSuperTimers()
        assertEquals(2, importedTimers.size)
        assertEquals(listOf("Standup", "Team Release"), importedTimers.map { it.name })
        assertEquals(listOf("bot:dev-a:home"), importedTimers[1].targetMemberBotRefs)
        assertFalse(targetTracker.isBotEnabled("bot:dev-a:home", "dev-b"))
    }

    @Test
    fun watchdogEscalatesWaitingInputTimeoutIntoBotUpdateReceipt() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runtime = FakeAgentRuntime()
        runtime.workspaceList += RuntimeWorkspace("home", "Sora", File(root, "bots/home/workspace").apply { mkdirs() }.absolutePath, isHome = true)
        runtime.bindBotSession("home", "bot:home")
        val questionCenter = QuestionCenter()
        val tracker = BotDispatchTracker(superDir, ioDispatcher = dispatcher, clock = { nowMs })
        val routerHandles = mutableListOf<FakeSessionHandle>()
        var settings = SuperRuntimeSettings(questionTimeoutMs = 60_000L, coalesceWindowMs = 0L)
        lateinit var capturedGateway: BotOrchestrationGateway

        val orchestrator = SuperOrchestrator(
            dispatchTracker = tracker,
            runtimeHost = runtime,
            localQuestionCenter = questionCenter,
            localBotsProvider = { listOf(BotBlueprint(SuperRuntime.localBotRef("home"), "home", "Sora")) },
            scope = backgroundScope,
            coalesceWindowMs = 0L,
            watchdogIntervalMs = 1_000L,
            settingsProvider = { settings },
            clock = { nowMs },
            threadEngineFactory = { gateway, _, _ ->
                capturedGateway = gateway
                newThreadEngine(dispatcher, routerHandles)
            },
        )
        orchestrator.ensureStarted()
        val record = capturedGateway.sendToBot("home", "Confirm action")
        val routerHandle = routerHandles.single()
        routerHandle.busy = true

        val job = backgroundScope.launch {
            questionCenter.ask(
                sessionId = "bot:home",
                toolCallId = "tc-ask",
                questions = listOf(UserQuestion("q1", "Confirm", "Proceed?")),
            )
        }
        runCurrent()
        assertNotNull(tracker.activeDispatchById(record.dispatchId)?.pendingQuestion)

        nowMs += 65_000L
        advanceTimeBy(1_500L)
        runCurrent()

        val receipt = routerHandle.prompts.lastOrNull()?.text.orEmpty()
        assertTrue(receipt.contains("[Bot waiting-input timeout]"))
        assertTrue(receipt.contains("bot(action=answer|dismiss)"))
        job.cancel()
    }

    @Test
    fun availableBotsOmitsVolatileStatusAndTurnInjectsAndStripsBotsStatus() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val capturedSections = mutableListOf<Map<String, String>>()
        val capturedHandles = mutableListOf<FakeSessionHandle>()
        val engine = SuperThreadEngine(
            superDir = File(root, "super-bots-status"),
            providers = EmptyProviderDirectory,
            initialModelConfig = { ModelConfig("fake", fakeModel.id, ThinkingLevel.OFF) },
            sessionFactory = SuperEngineFactory { _, sessionFile, _, _, extraSectionsProvider ->
                sessionFile.parentFile?.mkdirs()
                if (!sessionFile.exists()) sessionFile.writeText("{}\n")
                capturedSections += extraSectionsProvider()
                FakeSessionHandle("super-bots-status", sessionFile.absolutePath).also { capturedHandles += it }
            },
            scope = backgroundScope,
            ioDispatcher = dispatcher,
            selfDeviceIdProvider = { "pc" },
        )
        engine.updateBlueprints(
            listOf(
                BotBlueprint(
                    ref = "bot:pc:api",
                    botId = "api",
                    name = "API",
                    deviceId = "pc",
                    deviceName = "WorkPC",
                    online = true,
                    busy = true,
                    capabilities = io.github.sadami3066.sora.runtime.BotCapabilitiesSummary(systemShell = "adb"),
                ),
            ),
        )
        engine.ensureLoaded()
        runCurrent()

        val availableBots = capturedSections.single()["available_bots"].orEmpty()
        assertTrue(availableBots.contains("bot:pc:api"))
        assertTrue(availableBots.contains("system_shell=adb"))
        assertFalse(availableBots.contains("online="))
        assertFalse(availableBots.contains("state="))

        engine.send(
            "Check build",
            caller = io.github.sadami3066.sora.runtime.SuperCallerContext("phone-1", "Pixel", "android"),
        )
        runCurrent()

        val wirePrompt = capturedHandles.single().prompts.single().text
        assertTrue(wirePrompt.contains("[super_caller device=\"Pixel\" platform=\"android\" id=\"phone-1\"]"))
        assertTrue(wirePrompt.contains("[bots_status API(bot:pc:api):busy]"))
        assertTrue(wirePrompt.endsWith("\nCheck build"))

        val sanitized = SuperThreadEngine.sanitizeHistory(
            listOf(AssistantMessage(1L, AssistantRole.USER, wirePrompt)),
        )
        assertEquals("Check build", sanitized.single().text)
    }

    private fun BotBlueprint(
        ref: String,
        botId: String,
        name: String,
        cwdPlaceholderOrName: String,
    ) = BotBlueprint(
        ref = ref,
        botId = botId,
        name = name,
        deviceId = SuperRuntime.DEFAULT_LOCAL_DEVICE_ID,
        deviceName = "Local ($cwdPlaceholderOrName)",
        online = true,
        enabledInSuper = true,
    )

    private fun newThreadEngine(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        handlesOut: MutableList<FakeSessionHandle>,
        dir: File = superDir,
        groupGateway: GroupSuperGateway? = null,
    ): SuperThreadEngine = SuperThreadEngine(
        superDir = dir,
        providers = EmptyProviderDirectory,
        initialModelConfig = { ModelConfig("fake", fakeModel.id, ThinkingLevel.OFF) },
        sessionFactory = SuperEngineFactory { _, sessionFile, _, _, _ ->
            sessionFile.parentFile?.mkdirs()
            if (!sessionFile.exists()) sessionFile.writeText("{}\n")
            FakeSessionHandle("super-sdk-${handlesOut.size + 1}", sessionFile.absolutePath).also {
                handlesOut += it
            }
        },
        scope = kotlinx.coroutines.CoroutineScope(dispatcher),
        idleDebounceMs = 60_000L,
        clock = { nowMs },
        ioDispatcher = dispatcher,
        groupGateway = groupGateway,
    )

    private class FakeRemoteBotGateway(
        private val remoteArtifactFile: File,
        private val clock: () -> Long = { 0L },
    ) : RemoteBotDispatchGateway {
        private val _progress = MutableSharedFlow<BotDispatchProgressEvent>(extraBufferCapacity = 16)
        override val progressEvents: SharedFlow<BotDispatchProgressEvent> = _progress.asSharedFlow()
        private val _milestones = MutableSharedFlow<BotDispatchMilestone>(extraBufferCapacity = 16)
        override val milestones: SharedFlow<BotDispatchMilestone> = _milestones.asSharedFlow()

        val dispatches = mutableListOf<Pair<BotBlueprint, String>>()

        suspend fun emitMilestone(milestone: BotDispatchMilestone) {
            _milestones.emit(milestone)
        }

        suspend fun emitProgress(event: BotDispatchProgressEvent) {
            _progress.emit(event)
        }

        override suspend fun dispatch(
            blueprint: BotBlueprint,
            dispatchId: String,
            message: String,
            images: List<ImagePart>,
            attachmentPaths: List<String>,
        ): BotDispatchRecord {
            dispatches += blueprint to message
            val now = clock()
            return BotDispatchRecord(
                dispatchId = dispatchId,
                botRef = blueprint.ref,
                botId = blueprint.botId,
                botName = blueprint.name,
                deviceId = blueprint.deviceId,
                deviceName = blueprint.deviceName,
                status = BotDispatchStatus.RUNNING,
                promptPreview = message,
                startedAt = now,
                updatedAt = now,
                lastProgressAt = now,
            )
        }

        override suspend fun steer(blueprint: BotBlueprint, message: String) = Unit

        override suspend fun stop(blueprint: BotBlueprint) = Unit

        override suspend fun inspect(blueprint: BotBlueprint, tail: Int): BotInspectResult = BotInspectResult(
            botRef = blueprint.ref,
            botId = blueprint.botId,
            botName = blueprint.name,
            deviceId = blueprint.deviceId,
            busy = false,
            historyMessages = listOf(AssistantMessage(1L, AssistantRole.ASSISTANT, "ok")),
        )

        override suspend fun compact(blueprint: BotBlueprint) = Unit

        override suspend fun answerQuestion(
            blueprint: BotBlueprint,
            requestId: String,
            answers: List<QuestionAnswer>,
            bySuper: Boolean,
        ) = Unit

        override suspend fun dismissQuestion(
            blueprint: BotBlueprint,
            requestId: String,
            bySuper: Boolean,
        ) = Unit

        override suspend fun stageInputFile(
            deviceId: String,
            botId: String,
            relativePath: String,
            file: File,
        ): String = "/remote/$relativePath"

        override suspend fun resolveArtifactFile(artifact: DispatchedArtifactRef): File = remoteArtifactFile
    }

    private object EmptyProviderDirectory : ProviderDirectory {
        override val summaries: List<ProviderSummary> = emptyList()
        override fun summary(providerId: String): ProviderSummary? = null
        override fun models(providerId: String): List<ModelOption> = emptyList()
        override fun resolveConfig(config: ModelConfig): ModelConfig = config
        override fun sdkModel(providerId: String, modelId: String): Model? = null
        override fun modelReference(providerId: String, modelId: String): String = "$providerId/$modelId"
    }

    @Test
    fun enforcesHeartbeatNonProgressHardTimeoutAttachmentFailFastGroupedExclusionAndInstructionsDelete() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runtime = FakeAgentRuntime()
        val localWs = File(root, "bots/solo/workspace").apply { mkdirs() }
        runtime.workspaceList += listOf(
            RuntimeWorkspace("solo", "Solo", localWs.absolutePath),
            RuntimeWorkspace("grouped_on", "GroupedOn", File(root, "bots/gon/workspace").apply { mkdirs() }.absolutePath),
            RuntimeWorkspace("grouped_off", "GroupedOff", File(root, "bots/goff/workspace").apply { mkdirs() }.absolutePath),
        )
        runtime.bindBotSession("solo", "bot:solo")
        val tracker = BotDispatchTracker(File(root, "super-p1"), ioDispatcher = dispatcher, clock = { nowMs })
        val routerHandles = mutableListOf<FakeSessionHandle>()
        val remoteArtifact = File(root, "r.txt").apply { writeText("ok") }
        val fakeRemote = FakeRemoteBotGateway(remoteArtifact) { nowMs }
        val testGroupGateway = object : GroupSuperGateway {
            override fun currentGroups() = listOf(
                io.github.sadami3066.sora.runtime.ProjectGroup(
                    id = "g-on",
                    name = "Team On",
                    memberBotRefs = listOf("bot:${SuperRuntime.DEFAULT_LOCAL_DEVICE_ID}:grouped_on"),
                    enabledInSuper = true,
                ),
                io.github.sadami3066.sora.runtime.ProjectGroup(
                    id = "g-off",
                    name = "Team Off",
                    memberBotRefs = listOf("bot:${SuperRuntime.DEFAULT_LOCAL_DEVICE_ID}:grouped_off"),
                    enabledInSuper = false,
                ),
            )
            override suspend fun sendToGroup(groupQuery: String, message: String, mentionBotQueries: List<String>, attachmentPaths: List<String>) = error("unused")
            override suspend fun inspectGroup(groupQuery: String, tail: Int) = error("unused")
            override suspend fun stopGroup(groupQuery: String) = 0
        }
        lateinit var capturedGateway: BotOrchestrationGateway
        lateinit var capturedEngine: SuperThreadEngine
        var currentSettings = SuperRuntimeSettings(stallTimeoutMs = 5 * 60_000L, coalesceWindowMs = 0L)

        val orchestrator = SuperOrchestrator(
            dispatchTracker = tracker,
            runtimeHost = runtime,
            localBotWorkspaceDirProvider = { localWs },
            remoteDispatchGateway = fakeRemote,
            localBotsProvider = {
                listOf(
                    BotBlueprint(SuperRuntime.localBotRef("solo"), "solo", "Solo"),
                    BotBlueprint(SuperRuntime.localBotRef("grouped_on"), "grouped_on", "GroupedOn"),
                    BotBlueprint(SuperRuntime.localBotRef("grouped_off"), "grouped_off", "GroupedOff"),
                )
            },
            remoteBotsProvider = {
                listOf(
                    BotBlueprint(
                        ref = SuperRuntime.remoteBotRef("dev-mac", "worker"),
                        botId = "worker",
                        name = "Mac Worker",
                        deviceId = "dev-mac",
                        deviceName = "Mac",
                        online = true,
                    ),
                )
            },
            settingsProvider = { currentSettings },
            groupGateway = testGroupGateway,
            scope = backgroundScope,
            coalesceWindowMs = 0L,
            watchdogIntervalMs = 100L,
            clock = { nowMs },
            threadEngineFactory = { gateway, _, _ ->
                capturedGateway = gateway
                newThreadEngine(dispatcher, routerHandles, File(root, "super-p1"), groupGateway = testGroupGateway).also { capturedEngine = it }
            },
        )
        orchestrator.ensureStarted()
        runCurrent()

        // 1. Grouped bots (both enabled & disabled groups) are excluded from listBots, sendToBot, and [bots_status]
        val visibleBots = capturedGateway.listBots().map { it.botId }.toSet()
        assertTrue("solo" in visibleBots)
        assertFalse("grouped_on" in visibleBots)
        assertFalse("grouped_off" in visibleBots)
        val blockedGroupedSend = runCatching { capturedGateway.sendToBot("grouped_off", "hello") }.exceptionOrNull()
        assertNotNull(blockedGroupedSend)
        capturedEngine.send("Ping", caller = null)
        runCurrent()
        val soloWirePrompt = routerHandles.single().prompts.first().text
        assertTrue(soloWirePrompt.contains("solo"))
        assertFalse(soloWirePrompt.contains("grouped_on"))
        assertFalse(soloWirePrompt.contains("grouped_off"))

        // 2. writeInstructions("") deletes BOTH AGENTS.md and AGENTS.override.md
        val wsDir = capturedEngine.workspaceDir.apply { mkdirs() }
        File(wsDir, "AGENTS.md").writeText("legacy")
        File(wsDir, "AGENTS.override.md").writeText("override")
        capturedEngine.writeInstructions("")
        assertFalse(File(wsDir, "AGENTS.md").exists())
        assertFalse(File(wsDir, "AGENTS.override.md").exists())

        // 3. Attachment fail-fast: missing local file rejects before dispatching
        val missingAttachErr = runCatching {
            capturedGateway.sendToBot("solo", "Check file", attachmentPaths = listOf("/nonexistent/missing.bin"))
        }.exceptionOrNull()
        assertNotNull(missingAttachErr)
        assertTrue(runtime.dispatches.none { it.text.contains("Check file") })

        // 4. Non-progress remote heartbeat does not reset lastProgressAt (still goes STALLED) + hard timeout aborts local runaway
        val remoteRec = capturedGateway.sendToBot("bot:dev-mac:worker", "Long remote job")
        val initialRemoteProgressAt = tracker.activeDispatchById(remoteRec.dispatchId)!!.lastProgressAt
        nowMs += 4 * 60_000L
        fakeRemote.emitProgress(
            BotDispatchProgressEvent.StatusChanged(
                botRef = remoteRec.botRef,
                dispatchId = remoteRec.dispatchId,
                status = BotDispatchStatus.RUNNING,
                activeStepText = "heartbeat ping",
                isProgress = false,
            ),
        )
        runCurrent()
        assertEquals(initialRemoteProgressAt, tracker.activeDispatchById(remoteRec.dispatchId)!!.lastProgressAt)
        nowMs += 2 * 60_000L
        advanceTimeBy(150L)
        runCurrent()
        assertEquals(BotDispatchStatus.STALLED, tracker.activeDispatchById(remoteRec.dispatchId)?.status)

        val localRec = capturedGateway.sendToBot("solo", "Runaway local")
        nowMs += 31 * 60_000L
        advanceTimeBy(150L)
        runCurrent()
        assertNull("Expected hard timeout to abort and remove active local dispatch", tracker.activeDispatchById(localRec.dispatchId))
        assertTrue(runtime.stoppedBots.any { it.first == "solo" })
    }
}
