package io.github.sadami3066.sora.runtime.superagent

import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.GroupMessage
import io.github.sadami3066.sora.runtime.GroupReply
import io.github.sadami3066.sora.runtime.GroupReplyQuestion
import io.github.sadami3066.sora.runtime.GroupReplyQuestionOption
import io.github.sadami3066.sora.runtime.GroupReplyStatus
import io.github.sadami3066.sora.runtime.GroupReplyUserQuestion
import io.github.sadami3066.sora.runtime.ModelConfig
import io.github.sadami3066.sora.runtime.ModelOption
import io.github.sadami3066.sora.runtime.ProjectGroup
import io.github.sadami3066.sora.runtime.ProviderDirectory
import io.github.sadami3066.sora.runtime.ProviderSummary
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.runtime.testing.FakeSessionHandle
import io.github.sadami3066.sora.sdk.ai.Model
import io.github.sadami3066.sora.sdk.ai.TextContent
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GroupOrchestrationToolTest {
    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("group-orch-tool-test").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun groupToolListsDispatchesInspectsStopsAndBlocksDisabledTeams() = runTest {
        val enabledGroup = ProjectGroup(
            id = "grp_alpha",
            name = "Alpha Squad",
            projectBrief = "API refactor team",
            memberBotRefs = listOf("bot:pc:api", "bot:phone:qa"),
            enabledInSuper = true,
        )
        val disabledGroup = ProjectGroup(
            id = "grp_beta",
            name = "Beta Muted",
            memberBotRefs = listOf("bot:pc:docs"),
            enabledInSuper = false,
        )
        val sentCalls = mutableListOf<Triple<String, String, List<String>>>()
        var stopCount = 0

        val gateway = object : GroupSuperGateway {
            override fun currentGroups(): List<ProjectGroup> = listOf(enabledGroup, disabledGroup)

            override suspend fun sendToGroup(
                groupQuery: String,
                message: String,
                mentionBotQueries: List<String>,
                attachmentPaths: List<String>,
            ): GroupSuperSendResult {
                sentCalls += Triple(groupQuery, message, mentionBotQueries)
                val targets = if (mentionBotQueries.isEmpty()) enabledGroup.memberBotRefs else mentionBotQueries
                return GroupSuperSendResult(
                    group = enabledGroup,
                    messageId = "gmsg_100",
                    targetBotRefs = targets,
                    isBroadcast = mentionBotQueries.isEmpty(),
                )
            }

            override suspend fun inspectGroup(groupQuery: String, tail: Int): GroupSuperInspectResult =
                GroupSuperInspectResult(
                    group = enabledGroup,
                    recentMessages = listOf(
                        GroupMessage(
                            id = "gmsg_100",
                            groupId = "grp_alpha",
                            seq = 1L,
                            senderDeviceId = "pc",
                            text = "Run tests",
                            targetBotRefs = listOf("bot:pc:api"),
                            isBroadcast = false,
                            createdAt = 1_760_000_000_000L,
                            replies = listOf(
                                GroupReply(
                                    messageId = "gmsg_100",
                                    groupId = "grp_alpha",
                                    botRef = "bot:pc:api",
                                    botName = "API",
                                    deviceId = "pc",
                                    status = GroupReplyStatus.DONE,
                                    text = "All green",
                                ),
                            ),
                        ),
                    ),
                )

            override suspend fun stopGroup(groupQuery: String): Int {
                stopCount += 1
                return 2
            }
        }

        val tool = groupOrchestrationTool(
            gateway = gateway,
            blueprintsProvider = {
                listOf(
                    BotBlueprint(ref = "bot:pc:api", botId = "api", name = "API", deviceId = "pc", deviceName = "PC", online = true),
                    BotBlueprint(ref = "bot:phone:qa", botId = "qa", name = "QA", deviceId = "phone", deviceName = "Phone", online = true),
                )
            },
            selfDeviceIdProvider = { "pc" },
        )

        val listResult = tool.execute(
            "c1",
            buildJsonObject { put("action", "list") },
            null,
            null,
        )
        val listText = (listResult.content.first() as TextContent).text
        assertTrue(listText.contains("Alpha Squad"))
        assertFalse(listText.contains("Beta Muted"))

        val sendResult = tool.execute(
            "c2",
            buildJsonObject {
                put("action", "send")
                put("group", "Alpha Squad")
                put("message", "Verify endpoints")
                put("mentions", buildJsonArray { add(JsonPrimitive("API")) })
            },
            null,
            null,
        )
        val sendText = (sendResult.content.first() as TextContent).text
        assertTrue(sendText.contains("gmsg_100"))
        assertEquals(listOf(Triple("grp_alpha", "Verify endpoints", listOf("API"))), sentCalls)

        val blockedResult = tool.execute(
            "c3",
            buildJsonObject {
                put("action", "send")
                put("group", "Beta Muted")
                put("message", "Should fail")
            },
            null,
            null,
        )
        assertEquals(true, blockedResult.isError)
        val blockedText = (blockedResult.content.first() as TextContent).text
        assertTrue(blockedText.contains("disabled"))

        val inspectResult = tool.execute(
            "c4",
            buildJsonObject {
                put("action", "inspect")
                put("group", "grp_alpha")
            },
            null,
            null,
        )
        val inspectText = (inspectResult.content.first() as TextContent).text
        assertTrue(inspectText.contains("All green"))

        val stopResult = tool.execute(
            "c5",
            buildJsonObject {
                put("action", "stop")
                put("group", "grp_alpha")
            },
            null,
            null,
        )
        assertEquals(1, stopCount)
        assertTrue((stopResult.content.first() as TextContent).text.contains("Stopped 2"))
    }

    @Test
    fun superThreadPromptIncludesEnabledGroupsAndDeduplicatesGroupedBots() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val superDir = File(root, "super")
        val capturedSections = mutableListOf<Map<String, String>>()
        val providers = object : ProviderDirectory {
            override val summaries: List<ProviderSummary> = emptyList()
            override fun summary(providerId: String): ProviderSummary? = null
            override fun models(providerId: String): List<ModelOption> = emptyList()
            override fun resolveConfig(config: ModelConfig): ModelConfig = config
            override fun sdkModel(providerId: String, modelId: String): Model? = null
            override fun modelReference(providerId: String, modelId: String): String = "$providerId/$modelId"
        }
        val groupGateway = object : GroupSuperGateway {
            override fun currentGroups(): List<ProjectGroup> = listOf(
                ProjectGroup(
                    id = "grp_enabled",
                    name = "Backend Team",
                    projectBrief = "Owns server",
                    memberBotRefs = listOf("bot:pc:api"),
                    enabledInSuper = true,
                ),
                ProjectGroup(
                    id = "grp_disabled",
                    name = "Disabled Team",
                    memberBotRefs = listOf("bot:pc:qa"),
                    enabledInSuper = false,
                ),
            )

            override suspend fun sendToGroup(
                groupQuery: String,
                message: String,
                mentionBotQueries: List<String>,
                attachmentPaths: List<String>,
            ): GroupSuperSendResult = error("unused")

            override suspend fun inspectGroup(groupQuery: String, tail: Int): GroupSuperInspectResult = error("unused")
            override suspend fun stopGroup(groupQuery: String): Int = 0
        }

        val engine = SuperThreadEngine(
            superDir = superDir,
            providers = providers,
            initialModelConfig = { ModelConfig("deepseek", "chat", ThinkingLevel.OFF) },
            sessionFactory = SuperEngineFactory { _, sessionFile, _, _, extraSectionsProvider ->
                sessionFile.parentFile?.mkdirs()
                if (!sessionFile.exists()) sessionFile.writeText("{}\n")
                capturedSections += extraSectionsProvider()
                FakeSessionHandle("super-test-1", sessionFile.absolutePath)
            },
            scope = backgroundScope,
            ioDispatcher = dispatcher,
            selfDeviceIdProvider = { "pc" },
            groupGateway = groupGateway,
        )
        engine.updateBlueprints(
            listOf(
                BotBlueprint(ref = "bot:pc:api", botId = "api", name = "API Bot", deviceId = "pc", deviceName = "PC", enabledInSuper = true, online = true),
                BotBlueprint(ref = "bot:pc:qa", botId = "qa", name = "QA Bot", deviceId = "pc", deviceName = "PC", enabledInSuper = true, online = true),
                BotBlueprint(ref = "bot:pc:solo", botId = "solo", name = "Solo Bot", deviceId = "pc", deviceName = "PC", enabledInSuper = true, online = true),
            ),
        )
        engine.ensureLoaded()
        runCurrent()

        val sections = capturedSections.single()
        val availableBots = sections["available_bots"].orEmpty()
        val availableGroups = sections["available_groups"].orEmpty()
        val superRole = sections["super_role"].orEmpty()

        assertTrue(availableBots.contains("Solo Bot"))
        assertFalse(availableBots.contains("API Bot"))
        assertFalse(availableBots.contains("QA Bot"))
        assertTrue(availableGroups.contains("Backend Team"))
        assertFalse(availableGroups.contains("Disabled Team"))
        assertTrue(superRole.contains("group(action="))
    }

    @Test
    fun inspectTruncatesMessagesAtDefaultAndCustomMaxCharsWithLengthNotice() = runTest {
        val enabledGroup = ProjectGroup(
            id = "grp_long",
            name = "Long Team",
            memberBotRefs = listOf("bot:pc:api"),
            enabledInSuper = true,
        )
        val longReply = "z".repeat(2200)
        val gateway = object : GroupSuperGateway {
            override fun currentGroups(): List<ProjectGroup> = listOf(enabledGroup)
            override suspend fun sendToGroup(
                groupQuery: String,
                message: String,
                mentionBotQueries: List<String>,
                attachmentPaths: List<String>,
            ): GroupSuperSendResult = error("unused")

            override suspend fun inspectGroup(groupQuery: String, tail: Int): GroupSuperInspectResult =
                GroupSuperInspectResult(
                    group = enabledGroup,
                    recentMessages = listOf(
                        GroupMessage(
                            id = "gmsg_long",
                            groupId = "grp_long",
                            seq = 1L,
                            senderDeviceId = "pc",
                            text = "check",
                            targetBotRefs = listOf("bot:pc:api"),
                            isBroadcast = false,
                            createdAt = 1_760_000_000_000L,
                            replies = listOf(
                                GroupReply(
                                    messageId = "gmsg_long",
                                    groupId = "grp_long",
                                    botRef = "bot:pc:api",
                                    botName = "API",
                                    deviceId = "pc",
                                    status = GroupReplyStatus.DONE,
                                    text = longReply,
                                ),
                            ),
                        ),
                    ),
                )

            override suspend fun stopGroup(groupQuery: String): Int = 0
        }

        val tool = groupOrchestrationTool(
            gateway = gateway,
            blueprintsProvider = {
                listOf(BotBlueprint(ref = "bot:pc:api", botId = "api", name = "API", deviceId = "pc", deviceName = "PC", online = true))
            },
            selfDeviceIdProvider = { "pc" },
        )

        val defaultOut = (
            tool.execute(
                "ins-def",
                buildJsonObject { put("action", "inspect"); put("group", "grp_long") },
                null,
                null,
            ).content.first() as TextContent
            ).text
        assertTrue(defaultOut.contains("[truncated, total 2200 chars]"))
        assertFalse(defaultOut.contains("z".repeat(1600)))

        val customOut = (
            tool.execute(
                "ins-cust",
                buildJsonObject {
                    put("action", "inspect")
                    put("group", "grp_long")
                    put("maxChars", 200)
                },
                null,
                null,
            ).content.first() as TextContent
            ).text
        assertTrue(customOut.contains("[truncated, total 2200 chars]"))
        assertFalse(customOut.contains("z".repeat(300)))
    }

    @Test
    fun superThreadOmitsAvailableGroupsWhenZeroGroupsEnabled() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val superDir = File(root, "super-nogrp")
        val capturedSections = mutableListOf<Map<String, String>>()
        val providers = object : ProviderDirectory {
            override val summaries: List<ProviderSummary> = emptyList()
            override fun summary(providerId: String): ProviderSummary? = null
            override fun models(providerId: String): List<ModelOption> = emptyList()
            override fun resolveConfig(config: ModelConfig): ModelConfig = config
            override fun sdkModel(providerId: String, modelId: String): Model? = null
            override fun modelReference(providerId: String, modelId: String): String = "$providerId/$modelId"
        }
        val groupGateway = object : GroupSuperGateway {
            override fun currentGroups(): List<ProjectGroup> = listOf(
                ProjectGroup(
                    id = "grp_disabled",
                    name = "Disabled Team",
                    memberBotRefs = listOf("bot:pc:qa"),
                    enabledInSuper = false,
                ),
            )
            override suspend fun sendToGroup(groupQuery: String, message: String, mentionBotQueries: List<String>, attachmentPaths: List<String>): GroupSuperSendResult = error("unused")
            override suspend fun inspectGroup(groupQuery: String, tail: Int): GroupSuperInspectResult = error("unused")
            override suspend fun stopGroup(groupQuery: String): Int = 0
        }

        val engine = SuperThreadEngine(
            superDir = superDir,
            providers = providers,
            initialModelConfig = { ModelConfig("deepseek", "chat", ThinkingLevel.OFF) },
            sessionFactory = SuperEngineFactory { _, sessionFile, _, _, extraSectionsProvider ->
                sessionFile.parentFile?.mkdirs()
                if (!sessionFile.exists()) sessionFile.writeText("{}\n")
                capturedSections += extraSectionsProvider()
                FakeSessionHandle("super-test-nogrp", sessionFile.absolutePath)
            },
            scope = backgroundScope,
            ioDispatcher = dispatcher,
            selfDeviceIdProvider = { "pc" },
            groupGateway = groupGateway,
        )
        engine.ensureLoaded()
        runCurrent()

        val sections = capturedSections.single()
        assertFalse(sections.containsKey("available_groups"))
        assertFalse(sections["super_role"].orEmpty().contains("group(action="))
    }

    @Test
    fun supportsSteerAnswerDismissMemberTargetedStopEnrichedInspectAndStructuredErrors() = runTest {
        val enabledGroup = ProjectGroup(
            id = "grp_ops",
            name = "Ops Squad",
            memberBotRefs = listOf("bot:pc:api", "bot:phone:qa"),
            enabledInSuper = true,
        )
        val steered = mutableListOf<Triple<String, List<String>, List<String>>>()
        val stoppedMembers = mutableListOf<Pair<String, String?>>()
        val answered = mutableListOf<Triple<String, String, List<QuestionAnswer>>>()
        val dismissed = mutableListOf<Triple<String, String, String>>()
        val gateway = object : GroupSuperGateway {
            override fun currentGroups(): List<ProjectGroup> = listOf(enabledGroup)

            override suspend fun sendToGroup(
                groupQuery: String,
                message: String,
                mentionBotQueries: List<String>,
                attachmentPaths: List<String>,
            ): GroupSuperSendResult = error("unused")

            override suspend fun steerGroup(
                groupQuery: String,
                message: String,
                mentionBotQueries: List<String>,
                attachmentPaths: List<String>,
            ): GroupSuperSendResult {
                steered += Triple(message, mentionBotQueries, attachmentPaths)
                return GroupSuperSendResult(
                    group = enabledGroup,
                    messageId = "gmsg_steer_1",
                    targetBotRefs = listOf("bot:pc:api"),
                    isBroadcast = false,
                )
            }

            override suspend fun inspectGroup(groupQuery: String, tail: Int): GroupSuperInspectResult =
                GroupSuperInspectResult(
                    group = enabledGroup,
                    recentMessages = listOf(
                        GroupMessage(
                            id = "gmsg_1",
                            groupId = enabledGroup.id,
                            seq = 1L,
                            senderDeviceId = "pc",
                            text = "Deploy staging",
                            targetBotRefs = listOf("bot:pc:api"),
                            isBroadcast = false,
                            createdAt = 1_760_000_000_000L,
                            replies = listOf(
                                GroupReply(
                                    messageId = "gmsg_1",
                                    groupId = enabledGroup.id,
                                    botRef = "bot:pc:api",
                                    botName = "API",
                                    deviceId = "pc",
                                    status = GroupReplyStatus.RUNNING,
                                    stage = "awaiting confirmation",
                                    text = "Ready to roll?",
                                    pendingQuestion = GroupReplyQuestion(
                                        requestId = "qreq_1",
                                        sessionId = "s_1",
                                        questions = listOf(
                                            GroupReplyUserQuestion(
                                                id = "confirm",
                                                question = "Confirm prod push?",
                                                options = listOf(GroupReplyQuestionOption("Yes"), GroupReplyQuestionOption("No")),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                )

            override suspend fun stopGroup(groupQuery: String): Int = 0

            override suspend fun stopGroup(groupQuery: String, memberQuery: String?): Int {
                stoppedMembers += groupQuery to memberQuery
                return 1
            }

            override suspend fun answerGroupQuestion(
                groupQuery: String,
                messageId: String,
                memberQuery: String,
                requestId: String,
                answers: List<QuestionAnswer>,
            ) {
                answered += Triple(messageId, "$memberQuery:$requestId", answers)
            }

            override suspend fun dismissGroupQuestion(
                groupQuery: String,
                messageId: String,
                memberQuery: String,
                requestId: String,
            ) {
                dismissed += Triple(messageId, memberQuery, requestId)
            }
        }

        val tool = groupOrchestrationTool(
            gateway = gateway,
            blueprintsProvider = {
                listOf(BotBlueprint(ref = "bot:pc:api", botId = "api", name = "API", deviceId = "pc", deviceName = "PC", online = true))
            },
            selfDeviceIdProvider = { "pc" },
        )

        val steerOut = (
            tool.execute(
                "g-steer",
                buildJsonObject {
                    put("action", "steer")
                    put("group", "Ops Squad")
                    put("message", "Focus on auth tests")
                    put("mentions", buildJsonArray { add(JsonPrimitive("API")) })
                    put("attachments", buildJsonArray { add(JsonPrimitive("/tmp/spec.md")) })
                },
                null,
                null,
            ).content.single() as TextContent
            ).text
        assertTrue(steerOut.contains("Steered team"))
        assertEquals(listOf(Triple("Focus on auth tests", listOf("API"), listOf("/tmp/spec.md"))), steered)

        val inspectOut = (
            tool.execute(
                "g-inspect",
                buildJsonObject { put("action", "inspect"); put("group", "grp_ops") },
                null,
                null,
            ).content.single() as TextContent
            ).text
        assertTrue(inspectOut.contains("stage=awaiting confirmation"))
        assertTrue(inspectOut.contains("qreq_1"))
        assertTrue(inspectOut.contains("Confirm prod push?"))

        val answerRes = tool.execute(
            "g-answer",
            buildJsonObject {
                put("action", "answer")
                put("group", "grp_ops")
                put("messageId", "gmsg_1")
                put("member", "API")
                put("requestId", "qreq_1")
                put(
                    "answers",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("questionId", "confirm")
                                put("selected", buildJsonArray { add(JsonPrimitive("Yes")) })
                            },
                        )
                    },
                )
            },
            null,
            null,
        )
        assertFalse(answerRes.isError == true)
        assertEquals(1, answered.size)
        assertEquals("API:qreq_1", answered.single().second)

        val dismissRes = tool.execute(
            "g-dismiss",
            buildJsonObject {
                put("action", "dismiss")
                put("group", "grp_ops")
                put("messageId", "gmsg_1")
                put("member", "API")
                put("requestId", "qreq_1")
            },
            null,
            null,
        )
        assertFalse(dismissRes.isError == true)
        assertEquals(listOf(Triple("gmsg_1", "API", "qreq_1")), dismissed)

        val stopMemberRes = tool.execute(
            "g-stop-member",
            buildJsonObject {
                put("action", "stop")
                put("group", "grp_ops")
                put("member", "API")
            },
            null,
            null,
        )
        assertFalse(stopMemberRes.isError == true)
        assertEquals(listOf("grp_ops" to "API"), stoppedMembers)

        val unknownErr = tool.execute(
            "g-bad-act",
            buildJsonObject { put("action", "bogus") },
            null,
            null,
        )
        assertEquals(true, unknownErr.isError)
        assertTrue((unknownErr.content.single() as TextContent).text.contains("\"ok\":false"))
    }
}
