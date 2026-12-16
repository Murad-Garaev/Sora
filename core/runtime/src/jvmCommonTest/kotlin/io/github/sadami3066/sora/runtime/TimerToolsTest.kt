package io.github.sadami3066.sora.runtime

import io.github.sadami3066.sora.runtime.testing.FakeAgentRuntime
import io.github.sadami3066.sora.sdk.agent.AgentToolResult
import io.github.sadami3066.sora.sdk.ai.TextContent
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TimerToolsTest {
    private lateinit var root: File
    private lateinit var store: TimerStore
    private lateinit var runtime: FakeAgentRuntime

    @Before
    fun setUp() {
        root = Files.createTempDirectory("sora-timer-tools").toFile()
        store = TimerStore(File(root, "timers"))
        runtime = FakeAgentRuntime()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun AgentToolResult.text(): String =
        content.filterIsInstance<TextContent>().joinToString("") { it.text }

    private fun AgentToolResult.json(): JsonObject =
        Json.parseToJsonElement(text()).jsonObject

    @Test
    fun supportsFullTimerCrudAndRejectsInvalidOperations() = runTest {
        val service = TimerService(runtime, store, backgroundScope)
        val sessionFile = File(root, "session.jsonl").apply { writeText("") }.absolutePath
        val binding = SessionBinding().apply {
            bind(BoundSession(sessionId = "s-1", sessionFile = sessionFile, cwd = root.absolutePath))
        }
        val tool = timerTools(service, binding).single()
        assertEquals("timer", tool.name)

        val createdRes = tool.execute(
            "t1",
            buildJsonObject {
                put("action", "create")
                put("prompt", "喝水提醒")
                put("frequency", "once")
                put("date", "2028-05-01")
                put("time", "09:30")
            },
            null,
            null,
        )
        assertNull(createdRes.text(), createdRes.isError)
        val created = createdRes.json()
        val id = created.getValue("id").jsonPrimitive.content
        assertEquals("once", created.getValue("trigger").jsonObject.getValue("type").jsonPrimitive.content)

        val listedRes = tool.execute("t2", buildJsonObject { put("action", "list") }, null, null)
        assertNull(listedRes.isError)
        assertEquals(1, listedRes.json().getValue("timers").jsonArray.size)

        val noFieldUpdate = tool.execute(
            "t3",
            buildJsonObject { put("action", "update"); put("id", id) },
            null,
            null,
        )
        assertEquals(true, noFieldUpdate.isError)
        assertTrue(noFieldUpdate.text().contains("requires at least one changed field"))

        val updatedRes = tool.execute(
            "t4",
            buildJsonObject { put("action", "update"); put("id", id); put("name", "早上喝水") },
            null,
            null,
        )
        assertNull(updatedRes.text(), updatedRes.isError)
        assertEquals("早上喝水", updatedRes.json().getValue("name").jsonPrimitive.content)

        val deletedRes = tool.execute(
            "t5",
            buildJsonObject { put("action", "delete"); put("id", id) },
            null,
            null,
        )
        assertNull(deletedRes.isError)
        assertEquals(true, deletedRes.json().getValue("deleted").jsonPrimitive.boolean)
        assertEquals(id, deletedRes.json().getValue("id").jsonPrimitive.content)

        val missingDelete = tool.execute(
            "t6",
            buildJsonObject { put("action", "delete"); put("id", id) },
            null,
            null,
        )
        assertEquals(true, missingDelete.isError)
        assertTrue(missingDelete.text().contains("Timer not found"))
    }

    @Test
    fun delegatesFederatedTimerCrudAndCrossDeviceMigration() = runTest {
        val service = TimerService(runtime, store, backgroundScope)
        val binding = SessionBinding().apply {
            bind(BoundSession(sessionId = SuperRuntime.SUPER_THREAD_SESSION_ID, sessionFile = File(root, "super.jsonl").apply { writeText("") }.absolutePath, cwd = root.absolutePath))
        }
        val remoteTimers = linkedMapOf(
            "tmr-remote-1" to FederatedTimerEntry(
                timer = SuperTimerItem(
                    id = "tmr-remote-1",
                    name = "Remote Morning",
                    prompt = "Sync",
                    triggerType = "daily",
                    time = "08:00",
                    enabled = true,
                    targetBotId = "home",
                ),
                deviceId = "dev-phone",
                deviceName = "Phone",
                isRemote = true,
                targetBotRef = "bot:dev-phone:home",
            ),
        )
        var createCount = 0
        var deletedId: String? = null
        val gateway = object : FederatedTimerGateway {
            override suspend fun listTimers(): List<FederatedTimerEntry> = remoteTimers.values.toList()

            override suspend fun createTimer(
                targetBotRef: String?,
                name: String,
                prompt: String,
                trigger: TimerTrigger,
                enabled: Boolean,
                targetMemberBotRefs: List<String>,
            ): FederatedTimerEntry {
                if (targetBotRef?.contains("offline") == true) {
                    throw FederatedTimerException("offline", "Target device is offline")
                }
                val newId = "tmr-new-${++createCount}"
                val entry = FederatedTimerEntry(
                    timer = SuperTimerItem(
                        id = newId,
                        name = name,
                        prompt = prompt,
                        triggerType = "daily",
                        time = "09:00",
                        enabled = enabled,
                        targetBotId = targetBotRef ?: "builder",
                        targetMemberBotRefs = targetMemberBotRefs,
                    ),
                    deviceId = "dev-desktop",
                    deviceName = "Desktop",
                    isRemote = true,
                    targetBotRef = targetBotRef,
                )
                remoteTimers[newId] = entry
                return entry
            }

            override suspend fun updateTimer(
                id: String,
                sourceDeviceId: String?,
                targetBotRef: String?,
                name: String?,
                prompt: String?,
                trigger: TimerTrigger?,
                enabled: Boolean?,
                targetMemberBotRefs: List<String>?,
            ): FederatedTimerEntry? {
                val created = createTimer(targetBotRef ?: "bot:dev-desktop:builder", name ?: "Moved", prompt ?: "Sync", trigger ?: TimerTrigger.Daily(java.time.LocalTime.of(9, 0)), enabled ?: true)
                remoteTimers.remove(id)
                return created
            }

            override suspend fun toggleTimer(id: String, enabled: Boolean, sourceDeviceId: String?): FederatedTimerEntry? = null
            override suspend fun deleteTimer(id: String, sourceDeviceId: String?): Boolean {
                deletedId = id
                return remoteTimers.remove(id) != null
            }
            override suspend fun runTimerNow(id: String, sourceDeviceId: String?): Boolean = true
        }

        val tool = timerTools(
            service = service,
            binding = binding,
            scope = TimerToolScope.SORA_AND_BOTS,
            hasCalendarTool = false,
            federatedGateway = gateway,
        ).single()

        val listed = tool.execute("f1", buildJsonObject { put("action", "list") }, null, null).json()
        val firstListed = listed.getValue("timers").jsonArray.single().jsonObject
        assertEquals("bot:dev-phone:home", firstListed.getValue("botId").jsonPrimitive.content)
        assertEquals("Phone", firstListed.getValue("deviceName").jsonPrimitive.content)

        val offlineErr = tool.execute(
            "f-err",
            buildJsonObject {
                put("action", "create")
                put("prompt", "Ping")
                put("frequency", "cron")
                put("cron", "0 9 * * *")
                put("botId", "bot:offline:home")
            },
            null,
            null,
        )
        assertEquals(true, offlineErr.isError)
        assertTrue(offlineErr.text().contains("offline"))

        val updated = tool.execute(
            "f2",
            buildJsonObject {
                put("action", "update")
                put("id", "tmr-remote-1")
                put("botId", "bot:dev-desktop:builder")
                put("name", "Moved Check")
            },
            null,
            null,
        ).json()
        assertEquals("bot:dev-desktop:builder", updated.getValue("botId").jsonPrimitive.content)

        val movedId = updated.getValue("id").jsonPrimitive.content
        val del = tool.execute("f3", buildJsonObject { put("action", "delete"); put("id", movedId) }, null, null).json()
        assertEquals(true, del.getValue("deleted").jsonPrimitive.boolean)
        assertEquals(movedId, deletedId)

        // Group timer target + targetMemberBotRefs subset creation & listing
        val grpCreated = tool.execute(
            "f-grp-create",
            buildJsonObject {
                put("action", "create")
                put("name", "Team Standup")
                put("prompt", "Share status")
                put("frequency", "cron")
                put("cron", "30 9 * * *")
                put("botId", "group:grp_alpha")
                put(
                    "targetMemberBotRefs",
                    kotlinx.serialization.json.buildJsonArray {
                        add(JsonPrimitive("bot:dev-pc:home"))
                        add(JsonPrimitive("bot:dev-phone:home"))
                    },
                )
            },
            null,
            null,
        )
        assertNull(grpCreated.text(), grpCreated.isError)
        val grpJson = grpCreated.json()
        assertEquals("group", grpJson.getValue("target").jsonPrimitive.content)
        assertEquals("grp_alpha", grpJson.getValue("groupId").jsonPrimitive.content)
        assertEquals(
            listOf("bot:dev-pc:home", "bot:dev-phone:home"),
            grpJson.getValue("targetMemberBotRefs").jsonArray.map { it.jsonPrimitive.content },
        )
        val listedWithGrp = tool.execute("f-grp-list", buildJsonObject { put("action", "list") }, null, null).json()
        val listedGrp = listedWithGrp.getValue("timers").jsonArray
            .map { it.jsonObject }
            .first { it["id"]?.jsonPrimitive?.content == grpJson.getValue("id").jsonPrimitive.content }
        assertEquals("grp_alpha", listedGrp.getValue("groupId").jsonPrimitive.content)
    }
}
