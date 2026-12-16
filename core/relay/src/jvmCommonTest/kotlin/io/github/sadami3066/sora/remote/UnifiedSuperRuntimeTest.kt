package io.github.sadami3066.sora.remote

import io.github.sadami3066.sora.data.relay.RelayAccount
import io.github.sadami3066.sora.data.relay.RelayBot
import io.github.sadami3066.sora.data.relay.RelayDevice
import io.github.sadami3066.sora.data.relay.RelayLive
import io.github.sadami3066.sora.data.relay.RelayServerFrame
import io.github.sadami3066.sora.data.relay.RelayStore
import io.github.sadami3066.sora.data.relay.RelaySuperHostApi
import io.github.sadami3066.sora.data.relay.RelaySuperHostInfo
import io.github.sadami3066.sora.data.relay.RelaySuperSnapshotDownload
import io.github.sadami3066.sora.data.relay.RelaySuperSnapshotResult
import io.github.sadami3066.sora.data.relay.RemoteCallError
import io.github.sadami3066.sora.runtime.AssistantMessage
import io.github.sadami3066.sora.runtime.BotBlueprint
import io.github.sadami3066.sora.runtime.CapabilitySnapshot
import io.github.sadami3066.sora.runtime.ImagePart
import io.github.sadami3066.sora.runtime.KeyValueStore
import io.github.sadami3066.sora.runtime.ModelConfig
import io.github.sadami3066.sora.runtime.ModelOption
import io.github.sadami3066.sora.runtime.ProviderDirectory
import io.github.sadami3066.sora.runtime.ProviderSummary
import io.github.sadami3066.sora.runtime.SecretStore
import io.github.sadami3066.sora.runtime.SessionCompaction
import io.github.sadami3066.sora.runtime.SessionHandle
import io.github.sadami3066.sora.runtime.SessionMcpServerStatus
import io.github.sadami3066.sora.runtime.SessionUsage
import io.github.sadami3066.sora.runtime.StoredPreference
import io.github.sadami3066.sora.runtime.SuperHostMode
import io.github.sadami3066.sora.runtime.SuperHostNoticeKind
import io.github.sadami3066.sora.runtime.SuperRuntime
import io.github.sadami3066.sora.runtime.SuperSwitchHostResult
import io.github.sadami3066.sora.runtime.ThinkingLevel
import io.github.sadami3066.sora.runtime.superagent.BotDispatchTracker
import io.github.sadami3066.sora.runtime.superagent.SuperEngineFactory
import io.github.sadami3066.sora.runtime.superagent.SuperOrchestrator
import io.github.sadami3066.sora.runtime.superagent.SuperThreadEngine
import io.github.sadami3066.sora.sdk.agent.AgentMessage
import io.github.sadami3066.sora.sdk.ai.Model
import io.github.sadami3066.sora.sdk.ai.ModelCost
import io.github.sadami3066.sora.sdk.ai.Provider
import io.github.sadami3066.sora.sdk.coding.session.QueueBehavior
import io.github.sadami3066.sora.sdk.coding.session.SessionEvent
import io.github.sadami3066.sora.sdk.mcp.config.McpServerConfig
import io.github.sadami3066.sora.ui.chat.testing.FakeAgentRuntime
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UnifiedSuperRuntimeTest {
    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("unified-super-runtime-test").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun demotionCallsAbortSuperAndTransitionsToRemoteClient() = runTest {
        val h = createHarness(this)
        val self = account("dev-self", "Phone Self")
        val peerDevice = RelayDevice(
            deviceId = "dev-peer",
            name = "WorkPC",
            platform = "desktop",
            online = true,
            lastSeen = 100L,
            bots = listOf(RelayBot("home", "Sora")),
            capabilities = listOf("mesh-v2", "remote-bot", "super-host"),
        )

        h.relayLive.simulateRelayFrameForTesting(
            account = self,
            frame = RelayServerFrame.HelloOk(
                accountId = self.accountId,
                devices = listOf(peerDevice),
                memoryVersion = 1L,
                capabilities = listOf("mesh-v2", "super-host"),
                superHost = RelaySuperHostInfo(deviceId = "dev-self", epoch = 1L, updatedAt = 100L),
            ),
            allowRemote = true,
        )
        runCurrent()
        assertEquals(SuperHostMode.LOCAL_HOST, h.runtime.hostStatus.value.mode)
        assertTrue(h.localOrchestrator.isHostActive())

        // Trigger active session creation on the local host before demoting
        h.runtime.send("Prepare deployment")
        runCurrent()
        val handle = h.handles.last()
        assertEquals(0, handle.abortCalls)

        // Relay promotes peer as new epoch 2 Super Host -> local host must demote & abortSuper()
        h.relayLive.simulateRelayFrameForTesting(
            RelayServerFrame.SuperHostChanged(
                superHost = RelaySuperHostInfo(deviceId = "dev-peer", epoch = 2L, updatedAt = 200L),
                reason = "switch",
            ),
        )
        runCurrent()

        assertTrue("Demotion must invoke abortSuper()", handle.abortCalls >= 1)
        assertFalse(h.localOrchestrator.isHostActive())
        assertEquals(SuperHostMode.REMOTE_CLIENT, h.runtime.hostStatus.value.mode)
        h.relayLive.stop()
    }

    @Test
    fun switchSuperHostPropagatesPrepareErrorNeedsBusyAndGuardsRelaySwitched() = runTest {
        val h = createHarness(this)
        val self = account("dev-self", "Phone Self")
        val peer1 = RelayDevice(
            deviceId = "dev-peer1",
            name = "OldPC",
            platform = "desktop",
            online = true,
            lastSeen = 100L,
            bots = listOf(RelayBot("home", "Sora")),
            capabilities = listOf("mesh-v2", "remote-bot", "super-host"),
        )
        val peer2 = RelayDevice(
            deviceId = "dev-peer2",
            name = "NewPC",
            platform = "desktop",
            online = true,
            lastSeen = 100L,
            bots = listOf(RelayBot("home", "Sora")),
            capabilities = listOf("mesh-v2", "remote-bot", "super-host"),
        )
        h.relayLive.simulateRelayFrameForTesting(
            account = self,
            frame = RelayServerFrame.HelloOk(
                accountId = self.accountId,
                devices = listOf(peer1, peer2),
                memoryVersion = 1L,
                capabilities = listOf("mesh-v2", "remote-bot", "super-host"),
                superHost = RelaySuperHostInfo(deviceId = "dev-peer1", epoch = 1L, updatedAt = 100L),
            ),
            allowRemote = true,
        )
        runCurrent()

        // 1. Non-offline remote error propagates immediately without calling setSuperHost
        h.transport.failNext = RemoteCallError("forbidden", "Denied prepare")
        val denied = h.runtime.switchSuperHost("dev-peer2", abortIfBusy = false)
        assertTrue(denied is SuperSwitchHostResult.Failed)
        assertEquals("forbidden", (denied as SuperSwitchHostResult.Failed).code)
        assertTrue(h.superHostApi.setCalls.isEmpty())

        // 2. super_busy conflict without abortIfBusy returns NeedsBusyConfirmation
        h.transport.failNext = RemoteCallError("conflict", "super_busy")
        val needsConfirm = h.runtime.switchSuperHost("dev-peer2", abortIfBusy = false)
        assertTrue(needsConfirm is SuperSwitchHostResult.NeedsBusyConfirmation)
        assertTrue(h.superHostApi.setCalls.isEmpty())

        // 3. Successful handover to self after setSuperHost flips relaySwitched=true: no cancel_handover sent
        h.transport.result = { buildJsonObject { put("ok", true) } }
        h.superHostApi.nextSetResult = RelaySuperHostInfo(deviceId = "dev-self", epoch = 2L, updatedAt = 250L)
        val switched = h.runtime.switchSuperHost("dev-self", abortIfBusy = true)
        runCurrent()
        assertTrue(switched is SuperSwitchHostResult.Switched)
        assertEquals(1, h.superHostApi.setCalls.size)
        assertFalse(h.transport.calls.any { it.method == "super.cancel_handover" })
        h.relayLive.stop()
    }

    @Test
    fun candidatesReportRemoteAccessDisabledWhenMeshV2LacksSuperHostOrAllowRemoteFalse() = runTest {
        val h = createHarness(this)
        val self = account("dev-self", "Phone Self")
        val meshDisabledPeer = RelayDevice(
            deviceId = "dev-mesh-disabled",
            name = "LockedPC",
            platform = "desktop",
            online = true,
            lastSeen = 100L,
            bots = emptyList(),
            capabilities = listOf("mesh-v2"),
        )
        val fullPeer = RelayDevice(
            deviceId = "dev-full",
            name = "ReadyPC",
            platform = "desktop",
            online = true,
            lastSeen = 100L,
            bots = listOf(RelayBot("home", "Sora")),
            capabilities = listOf("mesh-v2", "remote-bot", "super-host"),
        )
        h.relayLive.simulateRelayFrameForTesting(
            account = self,
            frame = RelayServerFrame.HelloOk(
                accountId = self.accountId,
                devices = listOf(meshDisabledPeer, fullPeer),
                memoryVersion = 1L,
                capabilities = listOf("mesh-v2"),
                superHost = RelaySuperHostInfo(deviceId = "dev-full", epoch = 1L, updatedAt = 100L),
            ),
            allowRemote = false,
        )
        runCurrent()

        val candidates = h.runtime.candidateDevices.value.associateBy { it.deviceId }
        assertEquals(true, candidates["dev-self"]?.remoteAccessDisabled)
        assertEquals(true, candidates["dev-mesh-disabled"]?.remoteAccessDisabled)
        assertEquals(false, candidates["dev-full"]?.remoteAccessDisabled)
        h.relayLive.stop()
    }

    @Test
    fun syncFailedNoticeSetAfterRetriesAndForceTakeoverWithoutSnapshotRestoresLocalHost() = runTest {
        val h = createHarness(this)
        val self = account("dev-self", "Phone Self")
        h.superHostApi.pullError = IllegalStateException("corrupt snapshot")

        h.relayLive.simulateRelayFrameForTesting(
            account = self,
            frame = RelayServerFrame.HelloOk(
                accountId = self.accountId,
                devices = emptyList(),
                memoryVersion = 1L,
                capabilities = listOf("mesh-v2", "super-host"),
                superHost = RelaySuperHostInfo(
                    deviceId = "dev-self",
                    epoch = 5L,
                    updatedAt = 500L,
                    snapshotRevision = 9L,
                ),
            ),
            allowRemote = true,
        )
        runCurrent()

        repeat(8) {
            advanceTimeBy(65_000L)
            runCurrent()
        }

        val stalledStatus = h.runtime.hostStatus.value
        assertEquals(SuperHostNoticeKind.SYNC_FAILED, stalledStatus.noticeKind)
        assertFalse(h.localOrchestrator.isHostActive())

        h.runtime.forceTakeoverWithoutSnapshot()
        runCurrent()

        val recoveredStatus = h.runtime.hostStatus.value
        assertEquals(SuperHostMode.LOCAL_HOST, recoveredStatus.mode)
        assertNull(recoveredStatus.noticeKind)
        assertTrue(h.localOrchestrator.isHostActive())
        h.relayLive.stop()
    }

    private data class Harness(
        val runtime: UnifiedSuperRuntime,
        val localOrchestrator: SuperOrchestrator,
        val relayLive: RelayLive,
        val superHostApi: FakeSuperHostApi,
        val transport: FakeRemoteTransport,
        val handles: CopyOnWriteArrayList<LocalFakeSessionHandle>,
    )

    private suspend fun createHarness(testScope: TestScope): Harness {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val superDir = File(root, "super-${System.nanoTime()}").apply { mkdirs() }
        val kv = object : KeyValueStore {
            private val state = MutableStateFlow<Map<String, StoredPreference>>(emptyMap())
            override val entries: Flow<Map<String, StoredPreference>> = state
            override suspend fun readAll(): Map<String, StoredPreference> = state.value
            override suspend fun edit(transform: (MutableMap<String, StoredPreference>) -> Unit) {
                state.value = state.value.toMutableMap().apply(transform)
            }
        }
        val secrets = object : SecretStore {
            private val map = MutableStateFlow<Map<String, String>>(emptyMap())
            override fun entries(prefix: String): Flow<Set<String>> = map.map { m ->
                m.keys.filter { it.startsWith("$prefix:") }.toSet()
            }
            override fun has(prefix: String, providerId: String): Flow<Boolean> = map.map { m ->
                m.containsKey("$prefix:$providerId")
            }
            override suspend fun read(prefix: String, providerId: String): String? = map.value["$prefix:$providerId"]
            override suspend fun readAll(prefix: String): Map<String, String> = map.value
            override suspend fun save(prefix: String, providerId: String, value: String?) {
                val next = map.value.toMutableMap()
                if (value == null) next.remove("$prefix:$providerId") else next["$prefix:$providerId"] = value
                map.value = next
            }
        }
        val relayStore = RelayStore(kv, secrets)
        relayStore.save(account("dev-self", "Phone Self"), "tok-test")
        relayStore.setAllowRemote(true)

        val agentRuntime = FakeAgentRuntime()
        val relayLive = RelayLive(
            scope = testScope.backgroundScope,
            accounts = relayStore,
            host = agentRuntime,
            appVersion = "0.1.3",
            io = dispatcher,
        )
        val handles = CopyOnWriteArrayList<LocalFakeSessionHandle>()
        val tracker = BotDispatchTracker(superDir, ioDispatcher = dispatcher)
        val emptyProviders = object : ProviderDirectory {
            override val summaries: List<ProviderSummary> = emptyList()
            override fun summary(providerId: String): ProviderSummary? = null
            override fun models(providerId: String): List<ModelOption> = emptyList()
            override fun resolveConfig(config: ModelConfig): ModelConfig = config
            override fun sdkModel(providerId: String, modelId: String): Model? = null
            override fun modelReference(providerId: String, modelId: String): String = "$providerId/$modelId"
        }
        val localOrchestrator = SuperOrchestrator(
            dispatchTracker = tracker,
            runtimeHost = agentRuntime,
            localBotsProvider = { listOf(BotBlueprint(SuperRuntime.localBotRef("home"), "home", "Sora")) },
            scope = testScope.backgroundScope,
            watchdogIntervalMs = 0L,
            threadEngineFactory = { _, _, _ ->
                SuperThreadEngine(
                    superDir = superDir,
                    providers = emptyProviders,
                    initialModelConfig = { ModelConfig("fake", testModel.id, ThinkingLevel.OFF) },
                    sessionFactory = SuperEngineFactory { _, sessionFile, _, _, _ ->
                        sessionFile.parentFile?.mkdirs()
                        if (!sessionFile.exists()) sessionFile.writeText("{}\n")
                        LocalFakeSessionHandle("s-${handles.size + 1}", sessionFile.absolutePath).also { handles += it }
                    },
                    scope = testScope.backgroundScope,
                    ioDispatcher = dispatcher,
                )
            },
        )
        val superHostApi = FakeSuperHostApi()
        val transport = FakeRemoteTransport(online = true, capabilities = listOf("mesh-v2", "remote-bot", "super-host"))
        val runtime = UnifiedSuperRuntime(
            localOrchestrator = localOrchestrator,
            relayLive = relayLive,
            relayAccounts = relayStore,
            superHostApi = superHostApi,
            transport = transport,
            superDir = superDir,
            localPlatform = "android",
            localDeviceNameProvider = { "Phone Self" },
            scope = testScope.backgroundScope,
            snapshotDebounceMs = 0L,
        )
        return Harness(runtime, localOrchestrator, relayLive, superHostApi, transport, handles)
    }

    private fun account(deviceId: String, name: String) = RelayAccount(
        origin = "http://127.0.0.1:1",
        fingerprint = null,
        caPem = null,
        deviceId = deviceId,
        deviceName = name,
        accountId = "acct-super",
        enrolledAt = 1L,
    )

    private class FakeSuperHostApi : RelaySuperHostApi {
        val setCalls = mutableListOf<Pair<String, Long?>>()
        var nextFetchResult: RelaySuperHostInfo? = null
        var nextSetResult: RelaySuperHostInfo? = null
        var pullError: Throwable? = null
        var pullResult: RelaySuperSnapshotDownload? = null

        override suspend fun fetchSuperHost(account: RelayAccount, token: String): RelaySuperHostInfo? = nextFetchResult

        override suspend fun setSuperHost(
            account: RelayAccount,
            token: String,
            targetDeviceId: String,
            expectedEpoch: Long?,
        ): RelaySuperHostInfo {
            setCalls += targetDeviceId to expectedEpoch
            return nextSetResult ?: RelaySuperHostInfo(
                deviceId = targetDeviceId,
                epoch = (expectedEpoch ?: 0L) + 1L,
                updatedAt = System.currentTimeMillis(),
            )
        }

        override suspend fun pushSuperSnapshot(
            account: RelayAccount,
            token: String,
            epoch: Long,
            gzipBytes: ByteArray,
        ): RelaySuperSnapshotResult = RelaySuperSnapshotResult(epoch, 1L, 100L, "sha")

        override suspend fun pullSuperSnapshot(account: RelayAccount, token: String): RelaySuperSnapshotDownload? {
            pullError?.let { throw it }
            return pullResult
        }
    }

    private class LocalFakeSessionHandle(
        override val sessionId: String,
        override val sessionFile: String?,
    ) : SessionHandle {
        @Volatile
        var abortCalls: Int = 0
        override val isBusy: Boolean = false
        override val isStreaming: Boolean = false
        override val messages: List<AgentMessage> = emptyList()
        override val activeToolNames: List<String> = emptyList()
        override val model: Model = testModel
        override val thinkingLevel: String = "off"

        override suspend fun prompt(text: String, images: List<ImagePart>?, behavior: QueueBehavior?) = Unit
        override fun abort() {
            abortCalls += 1
        }
        override suspend fun close() = Unit
        override fun subscribe(listener: suspend (SessionEvent) -> Unit): () -> Unit = {}
        override fun clearQueues() = Unit
        override fun removeQueuedInput(text: String, behavior: QueueBehavior): Boolean = false
        override fun canRetryLastAssistant(): Boolean = false
        override suspend fun retryLastAssistant() = Unit
        override fun lastAssistantText(): String? = null
        override suspend fun setModel(model: Model, thinkingLevel: String?) = Unit
        override suspend fun setThinkingLevel(level: String) = Unit
        override fun registerProvider(provider: Provider) = Unit
        override suspend fun compact(): SessionCompaction? = null
        override fun history(): List<AssistantMessage> = emptyList()
        override fun usage(): SessionUsage? = null
        override fun sessionName(): String? = null
        override suspend fun appendTitle(title: String) = Unit
        override suspend fun appendCustomMessage(customType: String, payloadJson: String, text: String, display: Boolean) = Unit
        override suspend fun appendCustomEntry(customType: String, dataJson: String) = Unit
        override suspend fun capabilitySnapshot(): CapabilitySnapshot = CapabilitySnapshot()
        override fun capabilityBaseline(): CapabilitySnapshot? = null
        override suspend fun reloadMcp(servers: Map<String, McpServerConfig>) = Unit
        override suspend fun reconnectMcp(server: String) = Unit
        override fun mcpServers(): List<SessionMcpServerStatus> = emptyList()
        override fun deferredMcpToolCount(): Int = 0
    }

    private companion object {
        val testModel = Model(
            id = "fake-model",
            name = "Fake Model",
            api = "fake",
            provider = "fake",
            baseUrl = "http://127.0.0.1",
            input = emptyList(),
            cost = ModelCost(0.0, 0.0, 0.0, 0.0),
            reasoning = false,
            contextWindow = 128_000L,
            maxTokens = 4_096L,
        )
    }
}
