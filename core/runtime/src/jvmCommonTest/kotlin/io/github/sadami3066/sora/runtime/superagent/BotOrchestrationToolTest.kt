package io.github.sadami3066.sora.runtime.superagent

import io.github.sadami3066.sora.runtime.AssistantMessage
import io.github.sadami3066.sora.runtime.AssistantRole
import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.BotDispatchRecord
import io.github.sadami3066.sora.runtime.BotInspectResult
import io.github.sadami3066.sora.runtime.QuestionAnswer
import io.github.sadami3066.sora.sdk.ai.TextContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BotOrchestrationToolTest {
    @Test
    fun inspectTruncatesMessagesAtDefaultAndCustomMaxChars() = runBlocking {
        val longReply = "b".repeat(2200)
        val gateway = object : BotOrchestrationGateway {
            override suspend fun listBots(query: String?): List<BotBlueprint> = listOf(
                BotBlueprint(ref = "bot:pc:api", botId = "api", name = "API", deviceId = "pc", deviceName = "PC", online = true),
            )

            override suspend fun sendToBot(botQuery: String, message: String, attachmentPaths: List<String>): BotDispatchRecord =
                error("unused")

            override suspend fun steerBot(botQuery: String, message: String): BotDispatchRecord? = null
            override suspend fun stopBot(botQuery: String) = Unit
            override suspend fun compactBot(botQuery: String) = Unit
            override suspend fun answerBotQuestion(botQuery: String, requestId: String, answers: List<QuestionAnswer>) = Unit
            override suspend fun dismissBotQuestion(botQuery: String, requestId: String) = Unit

            override suspend fun inspectBot(botQuery: String, tail: Int): BotInspectResult = BotInspectResult(
                botRef = "bot:pc:api",
                botId = "api",
                botName = "API",
                deviceId = "pc",
                busy = false,
                historyMessages = listOf(
                    AssistantMessage(
                        id = 1L,
                        role = AssistantRole.ASSISTANT,
                        text = longReply,
                        startedAt = 1_760_000_000_000L,
                    ),
                ),
            )
        }

        val tool = botOrchestrationTool(gateway)

        val defaultOut = (
            tool.execute(
                "bot-ins-def",
                buildJsonObject {
                    put("action", "inspect")
                    put("bot", "bot:pc:api")
                },
                null,
                null,
            ).content.single() as TextContent
            ).text
        assertTrue(defaultOut.contains("[truncated, total 2200 chars]"))
        assertFalse(defaultOut.contains("b".repeat(1600)))

        val customOut = (
            tool.execute(
                "bot-ins-custom",
                buildJsonObject {
                    put("action", "inspect")
                    put("bot", "bot:pc:api")
                    put("maxChars", 200)
                },
                null,
                null,
            ).content.single() as TextContent
            ).text
        assertTrue(customOut.contains("[truncated, total 2200 chars]"))
        assertFalse(customOut.contains("b".repeat(300)))
    }
}
