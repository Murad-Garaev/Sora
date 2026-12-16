package io.github.sadami3066.sora.ui.superagent

import io.github.sadami3066.sora.conversation.ConversationStrings
import io.github.sadami3066.sora.data.AttachmentImport
import io.github.sadami3066.sora.data.AttachmentRef
import io.github.sadami3066.sora.data.AttachmentStore
import io.github.sadami3066.sora.runtime.AssistantMessage
import io.github.sadami3066.sora.runtime.AssistantRole
import io.github.sadami3066.sora.runtime.AssistantStep
import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.BotDispatchProgressEvent
import io.github.sadami3066.sora.runtime.BotDispatchRecord
import io.github.sadami3066.sora.runtime.BotInspectResult
import io.github.sadami3066.sora.runtime.DispatchedCardRef
import io.github.sadami3066.sora.runtime.ImagePart
import io.github.sadami3066.sora.runtime.ModelConfig
import io.github.sadami3066.sora.runtime.ModelOption
import io.github.sadami3066.sora.runtime.PendingQuestion
import io.github.sadami3066.sora.runtime.ProviderDirectory
import io.github.sadami3066.sora.runtime.ProviderSummary
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.runtime.RuntimeEvent
import io.github.sadami3066.sora.runtime.SuperHostMode
import io.github.sadami3066.sora.runtime.SuperHostStatus
import io.github.sadami3066.sora.runtime.SuperModelCatalog
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.SuperThreadState
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.runtime.ToolActivityStatus
import io.github.sadami3066.sora.runtime.ToolTrace
import io.github.sadami3066.sora.sdk.ai.Model
import io.github.sadami3066.sora.ui.common.chat.PresentedCardRef
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SuperChatViewModelTest {
    @Test
    fun mergePresentedCardsHandlesSoraPayloadToolTraceAndDbLookup() {
        val payloadCard = DispatchedCardRef(
            cardId = "call-payload",
            botRef = "bot:local:home",
            toolName = "weather",
            title = "Forecast",
            argsJson = """{"city":"Tokyo"}""",
            outputText = "Sunny",
            detailsJson = """{"sora.card":{"customType":"weather.card","title":"Tokyo Weather","payload":{"temp":22}}}""",
            createdAt = 100L,
        )
        val fallbackCard = DispatchedCardRef(
            cardId = "call-tool",
            botRef = "bot:local:home",
            toolName = "lookup",
            title = "Lookup Result",
            argsJson = """{"query":"flights","limit":5}""",
            outputText = "3 matches",
            detailsJson = "{}",
            createdAt = 200L,
        )
        val archivedCard = DispatchedCardRef(
            cardId = "call-archived",
            botRef = "bot:local:home",
            toolName = "search",
            title = "Archived Hit",
            argsJson = """{"q":"notes"}""",
            outputText = "Found",
            detailsJson = "{}",
            createdAt = 300L,
        )
        val cardsById = mapOf(
            payloadCard.cardId to payloadCard,
            fallbackCard.cardId to fallbackCard,
            archivedCard.cardId to archivedCard,
        )

        val presentTrace = ToolTrace(
            id = 1L,
            name = "present",
            arguments = emptyMap(),
            status = ToolActivityStatus.DONE,
            output = """{"items":[{"type":"card","id":"call-payload"},{"type":"card","id":"call-tool"},{"type":"card","id":"call-archived","title":"Archived Hit"}]}""",
            toolCallId = "present-1",
        )
        val messages = listOf(
            AssistantMessage(
                id = 10L,
                role = AssistantRole.ASSISTANT,
                text = "Done",
                steps = listOf(AssistantStep.Tool(presentTrace)),
            ),
        )

        val cards = mergePresentedCards(
            messages = messages,
            lookupById = { id -> cardsById[id] },
        )

        val payload = cards["call-payload"] as PresentedCardRef.Payload
        assertEquals("weather.card", payload.customType)
        assertEquals("Tokyo Weather", payload.title)

        val toolRef = cards["call-tool"] as PresentedCardRef.Tool
        assertEquals("lookup", toolRef.trace.name)
        assertEquals("flights", toolRef.trace.arguments["query"])
        assertEquals("5", toolRef.trace.arguments["limit"])

        val archivedRef = cards["call-archived"] as PresentedCardRef.Tool
        assertEquals("search", archivedRef.trace.name)
    }

    @Test
    fun applyExpandedStepOverridesTogglesMatchingReasoningAndToolSteps() {
        val message = AssistantMessage(
            id = 1L,
            role = AssistantRole.ASSISTANT,
            text = "Result",
            steps = listOf(
                AssistantStep.Reasoning(id = 11L, text = "Thinking", expanded = false),
                AssistantStep.Tool(
                    ToolTrace(id = 12L, name = "bot", arguments = emptyMap(), expanded = false),
                ),
                AssistantStep.Text(id = 13L, text = "Done"),
            ),
        )

        val toggled = applyExpandedStepOverrides(listOf(message), setOf(11L))
        val steps = toggled.single().steps
        assertTrue((steps[0] as AssistantStep.Reasoning).expanded)
        assertFalse((steps[1] as AssistantStep.Tool).trace.expanded)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun remoteClientConfiguredProvidersUsesRemoteCatalogAndCompactDelegates() = runTest {
        val tempRoot = Files.createTempDirectory("super-vm-test").toFile()
        try {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val remoteProvider = ProviderSummary("anthropic", "Anthropic", 2, null, hasOAuth = false, supportsApiKey = true)
            val localProvider = ProviderSummary("openai", "OpenAI", 1, null, hasOAuth = false, supportsApiKey = true)
            var compactCalls = 0
            val runtime = object : SuperRuntime {
                override val threadState = MutableStateFlow(
                    SuperThreadState(ready = true, busy = false, providerId = "anthropic", modelId = "claude-sonnet"),
                )
                override val activeDispatches = MutableStateFlow<List<BotDispatchRecord>>(emptyList())
                override val blueprints = MutableStateFlow<List<BotBlueprint>>(emptyList())
                override val pendingBotQuestions = MutableStateFlow<List<PendingQuestion>>(emptyList())
                override val dispatchProgress = MutableSharedFlow<BotDispatchProgressEvent>().asSharedFlow()
                override val superThreadEvents = MutableSharedFlow<RuntimeEvent>().asSharedFlow()
                override val hostStatus = MutableStateFlow(
                    SuperHostStatus(
                        mode = SuperHostMode.REMOTE_CLIENT,
                        selfDeviceId = "dev-phone",
                        hostDeviceId = "dev-pc",
                        hostOnline = true,
                    ),
                )
                override fun bindTimerHandler() = Unit
                override suspend fun ensureStarted() = Unit
                override suspend fun send(text: String, images: List<ImagePart>) = Unit
                override suspend fun steer(text: String, images: List<ImagePart>) = Unit
                override fun abortSuper() = Unit
                override suspend fun compactSuper() {
                    compactCalls += 1
                }
                override suspend fun archiveAndResetSuper() = Unit
                override suspend fun answerSuperQuestion(requestId: String, answers: List<QuestionAnswer>) = Unit
                override suspend fun cancelSuperQuestion(requestId: String) = Unit
                override suspend fun answerBotQuestion(botRef: String, requestId: String, answers: List<QuestionAnswer>) = Unit
                override suspend fun dismissBotQuestion(botRef: String, requestId: String) = Unit
                override suspend fun stopDispatchedBot(botRef: String) = Unit
                override suspend fun inspectBot(botRef: String, tail: Int): BotInspectResult? = null
                override suspend fun setBotEnabledInSuper(botRef: String, enabled: Boolean) = Unit
                override suspend fun refreshBlueprints() = Unit
                override suspend fun changeSuperModel(providerId: String, modelId: String, thinkingLevel: ThinkingLevel) = Unit
                override suspend fun changeSuperThinking(thinkingLevel: ThinkingLevel) = Unit
                override suspend fun resolveArtifactFile(refOrPath: String): File? = null
                override fun cardById(cardId: String): DispatchedCardRef? = null
                override fun dismissError() = Unit
                override suspend fun listSuperModels(): SuperModelCatalog = SuperModelCatalog(
                    providers = listOf(remoteProvider),
                    modelsByProvider = mapOf(
                        "anthropic" to listOf(
                            ModelOption("anthropic", "claude-sonnet", "Claude Sonnet", listOf(ThinkingLevel.OFF, ThinkingLevel.HIGH)),
                        ),
                    ),
                )
            }
            val directory = object : ProviderDirectory {
                override val summaries = listOf(localProvider)
                override fun summary(providerId: String) = summaries.firstOrNull { it.id == providerId }
                override fun models(providerId: String) = emptyList<ModelOption>()
                override fun resolveConfig(config: ModelConfig) = config
                override fun sdkModel(providerId: String, modelId: String): Model? = null
                override fun modelReference(providerId: String, modelId: String) = "$providerId/$modelId"
            }
            val attachments = object : AttachmentStore {
                override suspend fun import(uri: android.net.Uri, root: File) = AttachmentImport.Failed
                override fun file(ref: AttachmentRef, root: File) = File(root, ref.path)
                override suspend fun materialize(ref: AttachmentRef, root: File): File? = null
                override suspend fun delete(ref: AttachmentRef, root: File) = false
                override suspend fun shareIntent(ref: AttachmentRef, root: File): android.content.Intent? = null
                override suspend fun resolve(raw: String, root: File): AttachmentRef? = null
                override fun available() = false
            }

            val vm = SuperChatViewModel(
                superRuntime = runtime,
                providers = directory,
                configuredProviderIds = { emptySet() },
                attachmentStore = attachments,
                superDir = tempRoot,
                routerWorkspaceDir = File(tempRoot, "workspace").apply { mkdirs() },
                scope = backgroundScope,
                strings = ConversationStrings.fallback(),
                ioDispatcher = dispatcher,
            )
            runCurrent()
            var attempts = 0
            while (
                (vm.state.value.hostStatus.mode != SuperHostMode.REMOTE_CLIENT ||
                    !vm.state.value.thread.ready ||
                    vm.state.value.models.isEmpty()) &&
                attempts++ < 200
            ) {
                withContext(Dispatchers.Default) { Thread.sleep(10) }
                runCurrent()
            }

            val configured = vm.configuredProviders()
            assertEquals(listOf("anthropic"), configured.map { it.id })

            vm.compact()
            runCurrent()
            assertEquals(1, compactCalls)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
