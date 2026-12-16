package io.github.sadami3066.sora.data.relay

import io.github.sadami3066.sora.runtime.AssistantMessage
import io.github.sadami3066.sora.runtime.AssistantRole
import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.BotDispatchRecord
import io.github.sadami3066.sora.runtime.BotDispatchStatus
import io.github.sadami3066.sora.runtime.DispatchedCardRef
import io.github.sadami3066.sora.runtime.ModelConfig
import io.github.sadami3066.sora.runtime.SuperHostSnapshotData
import io.github.sadami3066.sora.runtime.SuperRouterExport
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.SuperRuntimeSettings
import io.github.sadami3066.sora.runtime.SuperSettingsPatch
import io.github.sadami3066.sora.runtime.SuperThreadState
import io.github.sadami3066.sora.runtime.SuperTimerExport
import io.github.sadami3066.sora.runtime.SuperTimerItem
import io.github.sadami3066.sora.runtime.SuperTimerSaveRequest
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.runtime.superagent.SuperThreadEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SuperWireCodecTest {
    @Test
    fun canonicalBotRefRoundTripsAcrossDevices() {
        val canonicalFromA = SuperRuntime.toCanonicalBotRef("local:home", hostDeviceId = "dev-a")
        assertEquals("bot:dev-a:home", canonicalFromA)

        // Canonical ref stays device-scoped and invariant regardless of viewer device.
        assertEquals("bot:dev-a:home", SuperRuntime.fromCanonicalBotRef(canonicalFromA, selfDeviceId = "dev-a"))
        assertEquals("bot:dev-a:home", SuperRuntime.fromCanonicalBotRef(canonicalFromA, selfDeviceId = "dev-b"))

        val remoteOnA = SuperRuntime.toCanonicalBotRef("remote:dev-b:coder", hostDeviceId = "dev-a")
        assertEquals("bot:dev-b:coder", remoteOnA)
        assertEquals("bot:dev-b:coder", SuperRuntime.fromCanonicalBotRef(remoteOnA, selfDeviceId = "dev-b"))
    }

    @Test
    fun gzipSnapshotRoundTripsFullState() {
        val original = SuperHostSnapshotData(
            schemaVersion = 1,
            exportedAt = 1_700_000_000_000L,
            sourceDeviceId = "dev-pc",
            sourceDeviceName = "Workstation",
            epoch = 4L,
            router = SuperRouterExport(
                sessionJsonl = """{"type":"message","message":{"role":"user","content":"hello"}}""",
                instructionsFileName = "AGENTS.md",
                instructionsContent = "Always reply in Chinese.",
                modelPreference = ModelConfig("openai", "gpt-5", ThinkingLevel.HIGH),
            ),
            settings = SuperRuntimeSettings(stallTimeoutMs = 12 * 60_000L, receiptMaxChars = 2500),
            canonicalWhitelist = mapOf("bot:dev-pc:home" to true, "bot:dev-phone:home" to true),
            timers = listOf(
                SuperTimerExport(
                    name = "Morning Brief",
                    prompt = "Summarize news",
                    triggerJson = """{"type":"daily","time":"08:00"}""",
                    enabled = true,
                    targetBotId = "home",
                ),
            ),
        )

        val gzip = SuperWireCodec.encodeSnapshotGzip(original)
        assertTrue(gzip.isNotEmpty())
        val decoded = SuperWireCodec.decodeSnapshotGzip(gzip)!!
        assertNotNull(decoded)
        assertEquals(original.sourceDeviceId, decoded.sourceDeviceId)
        assertEquals(original.epoch, decoded.epoch)
        assertEquals(original.router.sessionJsonl, decoded.router.sessionJsonl)
        assertEquals(original.router.instructionsContent, decoded.router.instructionsContent)
        assertEquals(original.router.modelPreference, decoded.router.modelPreference)
        assertEquals(original.settings.stallTimeoutMs, decoded.settings.stallTimeoutMs)
        assertEquals(original.settings.receiptMaxChars, decoded.settings.receiptMaxChars)
        assertEquals(original.canonicalWhitelist, decoded.canonicalWhitelist)
        assertEquals(1, decoded.timers.size)
        assertEquals("Morning Brief", decoded.timers.first().name)
        assertEquals("home", decoded.timers.first().targetBotId)
    }

    @Test
    fun parsesHelloOkSuperHostAndSuperHostChangedFrames() {
        val hello = RelayFrames.parse(
            """
            {
              "type": "hello_ok",
              "accountId": "acc-1",
              "devices": [],
              "memoryVersion": 3,
              "capabilities": ["super-host"],
              "superHost": {
                "deviceId": "dev-1",
                "epoch": 2,
                "updatedAt": 123456,
                "snapshotRevision": 5,
                "snapshotUpdatedAt": 123400
              }
            }
            """.trimIndent(),
        )
        assertTrue(hello is RelayServerFrame.HelloOk)
        val helloOk = hello as RelayServerFrame.HelloOk
        assertEquals("dev-1", helloOk.superHost?.deviceId)
        assertEquals(2L, helloOk.superHost?.epoch)
        assertEquals(5L, helloOk.superHost?.snapshotRevision)

        val changed = RelayFrames.parse(
            """
            {
              "type": "super_host_changed",
              "reason": "failover_revoke",
              "superHost": { "deviceId": "dev-2", "epoch": 3, "updatedAt": 200000 }
            }
            """.trimIndent(),
        )
        assertTrue(changed is RelayServerFrame.SuperHostChanged)
        val changedFrame = changed as RelayServerFrame.SuperHostChanged
        assertEquals("dev-2", changedFrame.superHost?.deviceId)
        assertEquals(3L, changedFrame.superHost?.epoch)
        assertEquals("failover_revoke", changedFrame.reason)
    }

    @Test
    fun sanitizesCallerHeaderFromLoadedSuperHistory() {
        val msgs = listOf(
            AssistantMessage(
                id = 1L,
                role = AssistantRole.USER,
                text = """[super_caller device="Phone B" platform="android" id="dev-b"]
请查一下手机日程""",
            ),
            AssistantMessage(id = 2L, role = AssistantRole.ASSISTANT, text = "好的"),
        )
        val cleaned = SuperThreadEngine.sanitizeHistory(msgs)
        assertEquals("请查一下手机日程", cleaned[0].text)
        assertEquals("好的", cleaned[1].text)
    }

    @Test
    fun threadStateAndBlueprintWireRoundTrip() {
        val state = SuperThreadState(
            messages = listOf(AssistantMessage(id = 1L, role = AssistantRole.USER, text = "hi")),
            busy = true,
            providerId = "anthropic",
            modelId = "claude-sonnet",
            modelLabel = "Claude Sonnet",
            thinkingLevel = ThinkingLevel.MEDIUM,
            thinkingLevels = listOf(ThinkingLevel.OFF, ThinkingLevel.MEDIUM, ThinkingLevel.HIGH),
            ready = true,
            archivedCount = 2,
        )
        val decodedState = SuperWireCodec.decodeThreadState(SuperWireCodec.encodeThreadState(state))
        assertEquals(state.busy, decodedState.busy)
        assertEquals(state.modelId, decodedState.modelId)
        assertEquals(state.thinkingLevel, decodedState.thinkingLevel)
        assertEquals(1, decodedState.messages.size)
        assertEquals("hi", decodedState.messages.first().text)

        val bp = BotBlueprint(
            ref = "remote:dev-b:home",
            botId = "home",
            name = "Phone Bot",
            deviceId = "dev-b",
            deviceName = "Phone B",
            enabledInSuper = true,
            capabilities = io.github.sadami3066.sora.runtime.BotCapabilitiesSummary(
                screenTools = true,
                systemShell = "root",
            ),
        )
        val decodedBp = SuperWireCodec.decodeBlueprint(SuperWireCodec.encodeBlueprint(bp))!!
        assertNotNull(decodedBp)
        assertEquals("bot:dev-b:home", decodedBp.ref)
        assertEquals("dev-b", decodedBp.deviceId)
        assertEquals(bp.enabledInSuper, decodedBp.enabledInSuper)
        assertEquals("root", decodedBp.capabilities.systemShell)
        assertEquals(true, decodedBp.capabilities.screenTools)
    }

    @Test
    fun settingsPatchTimersAndDispatchRecordRoundTrip() {
        val patch = SuperSettingsPatch(
            stallTimeoutMs = 15 * 60_000L,
            questionTimeoutMs = 90 * 60_000L,
            coalesceWindowMs = 2_000L,
            receiptMaxChars = 2_500,
        )
        val decodedPatch = SuperWireCodec.decodeSettingsPatch(SuperWireCodec.encodeSettingsPatch(patch))
        assertEquals(patch, decodedPatch)

        val timer = SuperTimerItem(
            id = "tmr-1",
            name = "Morning check",
            prompt = "Check repo status",
            triggerType = "daily",
            time = "09:00",
            days = listOf(1, 2, 3, 4, 5),
            enabled = true,
            targetBotId = SuperRuntime.groupTimerTarget("grp_1"),
            targetMemberBotRefs = listOf("bot:dev-pc:home", "bot:phone:qa"),
            nextRunAt = 1_700_000_100_000L,
            createdAt = 1_700_000_000_000L,
            updatedAt = 1_700_000_050_000L,
        )
        assertEquals(timer, SuperWireCodec.decodeTimerItem(SuperWireCodec.encodeTimerItem(timer)))

        val saveReq = SuperTimerSaveRequest(
            name = "Evening check",
            prompt = "Summarize day",
            triggerType = "cron",
            cronExpression = "0 18 * * 1-5",
            enabled = true,
            targetBotId = SuperRuntime.groupTimerTarget("grp_2"),
            targetMemberBotRefs = listOf("bot:dev-pc:coder"),
        )
        assertEquals(saveReq, SuperWireCodec.decodeTimerSaveRequest(SuperWireCodec.encodeTimerSaveRequest(saveReq)))

        val dispatch = BotDispatchRecord(
            dispatchId = "disp-1",
            botRef = "bot:dev-pc:home",
            botId = "home",
            botName = "PC Bot",
            deviceId = "dev-pc",
            deviceName = "Workstation",
            status = BotDispatchStatus.RUNNING,
            promptPreview = "Run tests",
            activeStepText = "Running bash",
            linkOffline = true,
        )
        val decodedDispatch = SuperWireCodec.decodeBotDispatchRecord(SuperWireCodec.encodeBotDispatchRecord(dispatch))
        assertEquals(dispatch, decodedDispatch)
    }

    @Test
    fun avatarCodecRejectsPathsAndNonImageDataUrls() {
        assertEquals(null, AvatarCodec.normalizeToDataUrl(null))
        assertEquals(null, AvatarCodec.normalizeToDataUrl("   "))
        assertEquals(null, AvatarCodec.normalizeToDataUrl("/nonexistent/avatar/path.png"))
        assertEquals(null, AvatarCodec.normalizeToDataUrl("data:text/plain;base64,aGVsbG8="))

        // Valid 1x1 transparent PNG bytes with lowercase jpg/png normalization
        val pngDataUrl = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="
        val normalized = AvatarCodec.normalizeToDataUrl(pngDataUrl)
        assertNotNull(normalized)
        assertTrue(normalized!!.length <= AvatarCodec.MAX_AVATAR_DATA_URL_CHARS)
    }

    @Test
    fun snapshotRejectsZipBombAndPreservesTimerExportMetadata() {
        val bombBytes = ByteArray(1024 * 1024)
        val baos = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(baos).use { gz ->
            repeat(34) { gz.write(bombBytes) }
        }
        assertEquals(null, SuperWireCodec.decodeSnapshotGzip(baos.toByteArray()))

        val snapshot = SuperHostSnapshotData(
            schemaVersion = 1,
            exportedAt = 1_700_000_000_000L,
            sourceDeviceId = "dev-pc",
            sourceDeviceName = "PC",
            epoch = 5L,
            router = SuperRouterExport(sessionJsonl = ""),
            timers = listOf(
                SuperTimerExport(
                    id = "tmr-preserve-1",
                    name = "Synced Timer",
                    prompt = "Ping",
                    triggerJson = """{"type":"daily","time":"09:00"}""",
                    enabled = true,
                    targetBotId = "home",
                    zoneId = "Asia/Tokyo",
                    lastDeliveredAt = 1_699_999_000_000L,
                    createdAt = 1_699_000_000_000L,
                ),
            ),
        )
        val decoded = SuperWireCodec.decodeSnapshotGzip(SuperWireCodec.encodeSnapshotGzip(snapshot))!!
        val restored = decoded.timers.single()
        assertEquals("tmr-preserve-1", restored.id)
        assertEquals("Asia/Tokyo", restored.zoneId)
        assertEquals(1_699_999_000_000L, restored.lastDeliveredAt)
        assertEquals(1_699_000_000_000L, restored.createdAt)
    }

    @Test
    fun stripsLargeInlineImagesStructurallyAndRoundTripsCardsWithinGzipBudget() {
        val giantBase64 = "A".repeat(29_500_000)
        val tinyBase64 = "tiny"
        val jsonlWithBigAndSmallImages = listOf(
            """{"type":"message","message":{"role":"user","content":[{"type":"text","text":"look"},{"type":"image","data":"$giantBase64","mimeType":"image/png"},{"type":"image","data":"$tinyBase64","mimeType":"image/png"}]}}""",
            """{"type":"message","message":{"role":"assistant","content":[{"type":"text","text":"seen"}]}}""",
        ).joinToString("\n")
        val card = DispatchedCardRef(
            cardId = "card-weather-1",
            botRef = "bot:dev-pc:home",
            toolName = "weather",
            title = "Tokyo Forecast",
            argsJson = """{"city":"Tokyo"}""",
            outputText = "Clear sky",
            detailsJson = """{"sora.card":{"customType":"weather.card","title":"Tokyo"}}""",
            createdAt = 1_700_000_000_000L,
        )
        val snapshot = SuperHostSnapshotData(
            schemaVersion = 1,
            exportedAt = 1_700_000_000_000L,
            sourceDeviceId = "dev-pc",
            sourceDeviceName = "PC",
            epoch = 9L,
            router = SuperRouterExport(sessionJsonl = jsonlWithBigAndSmallImages),
            blueprints = listOf(
                BotBlueprint(
                    ref = "bot:dev-pc:home",
                    botId = "home",
                    name = "Home",
                    avatar = "data:image/png;base64,iVBORw0KGgo=",
                ),
            ),
            cards = listOf(card),
        )
        val gz = SuperWireCodec.encodeSnapshotGzip(snapshot)
        assertTrue(gz.size <= SuperWireCodec.MAX_SNAPSHOT_GZIP_BYTES)
        val decoded = SuperWireCodec.decodeSnapshotGzip(gz)!!
        assertEquals(listOf(card), decoded.cards)
        assertTrue(decoded.router.sessionJsonl.contains(tinyBase64))
        assertTrue(!decoded.router.sessionJsonl.contains("A".repeat(20_000)))
    }
}
