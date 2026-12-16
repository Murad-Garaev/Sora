package io.github.sadami3066.sora.runtime.memory

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.sadami3066.sora.runtime.MemoryBlockDraft
import io.github.sadami3066.sora.runtime.MemoryBlockOwner
import io.github.sadami3066.sora.runtime.MemoryDomains
import io.github.sadami3066.sora.runtime.MemoryEpistemicTier
import io.github.sadami3066.sora.runtime.MemoryEventFilter
import io.github.sadami3066.sora.runtime.MemorySensitivity
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MemoryDatabaseV3Test {
    private lateinit var rootDir: File
    private var nowMs = 1_760_000_000_000L

    @Before
    fun setUp() {
        rootDir = Files.createTempDirectory("sora-mem-db-v3").toFile()
    }

    @After
    fun tearDown() {
        rootDir.deleteRecursively()
    }

    @Test
    fun initializesAllV3TablesAndSeedsSixBuiltinPersonalBlocksAndAllowsCustomBlocks() = runBlocking {
        val store = MemoryStore(rootDir, clock = { nowMs })
        try {
            store.ensure()
            val blocks = store.listBlocks(includeArchived = true)
            val slugs = blocks.map { it.slug }.toSet()
            assertEquals(
                setOf(
                    "self_profile",
                    "communication_style",
                    "preferences_boundaries",
                    "life_rhythm_health",
                    "work_study",
                ),
                slugs,
            )

            val db = MemoryDatabase(rootDir, clock = { nowMs })
            try {
                db.read { conn ->
                    val expectedTables = listOf(
                        "memory_blocks",
                        "memory_block_proposals",
                        "entities",
                        "entity_relations",
                        "memory_events",
                        "event_entities",
                        "memory_audit_log",
                        "memory_dispatch_queue",
                        "memory_fts",
                        "ingestion_watermarks",
                        "memory_agent_runs",
                        "context_cache",
                        "sync_state",
                    )
                    expectedTables.forEach { table ->
                        assertTrue("missing table $table", MemoryDatabase.tableExists(conn, table))
                    }
                }
            } finally {
                db.close()
            }

            val custom1 = store.createBlock(
                MemoryBlockDraft(
                    slug = "coffee_log",
                    title = "手冲咖啡档案",
                    purpose = "记录豆种、冲煮水温与风味偏好",
                    domain = MemoryDomains.LIFE,
                    sensitivity = MemorySensitivity.NORMAL,
                    content = "偏爱水洗耶加雪菲，V60 92度",
                    owner = MemoryBlockOwner.USER,
                ),
            )
            val custom2 = store.createBlock(
                MemoryBlockDraft(
                    slug = "coffee_log",
                    title = "Plugin Coffee Tracker",
                    purpose = "Plugin structured block",
                    owner = MemoryBlockOwner.PLUGIN,
                ),
            )
            assertEquals("coffee_log", custom1.slug)
            assertEquals("coffee_log_2", custom2.slug)
            assertEquals(7, store.listBlocks().size)
        } finally {
            store.close()
        }
    }

    @Test
    fun migratesV5DatabaseToV6DeletesEmptyRetiredBuiltinsPromotesPopulatedCreatesBackupAndDoesNotQuarantineOnError() = runBlocking {
        rootDir.mkdirs()
        val dbFile = File(rootDir, MemoryDatabase.DB_FILE_NAME)
        val driver = BundledSQLiteDriver()
        val v5Conn = driver.open(dbFile.absolutePath)
        try {
            // Seed v5 schema + retired builtin_relationships (empty, unpinned) & builtin_active_threads (populated + pinned)
            v5Conn.execSQL(
                """
                CREATE TABLE memory_blocks (
                    id TEXT PRIMARY KEY,
                    slug TEXT NOT NULL,
                    title TEXT NOT NULL,
                    purpose TEXT NOT NULL,
                    schema_hint TEXT,
                    content TEXT NOT NULL DEFAULT '',
                    domain TEXT NOT NULL,
                    sensitivity TEXT NOT NULL DEFAULT 'NORMAL',
                    injection_mode TEXT NOT NULL DEFAULT 'ALWAYS',
                    max_chars INTEGER NOT NULL DEFAULT 2000,
                    owner TEXT NOT NULL DEFAULT 'BUILTIN',
                    pinned INTEGER NOT NULL DEFAULT 0,
                    status TEXT NOT NULL DEFAULT 'ACTIVE',
                    sort_order INTEGER NOT NULL DEFAULT 100,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    deleted_at INTEGER,
                    revision INTEGER NOT NULL DEFAULT 1,
                    updated_by_device_id TEXT
                )
                """.trimIndent(),
            )
            v5Conn.execSQL(
                """
                CREATE TABLE memory_sync_ops (
                    target_kind TEXT NOT NULL,
                    target_id TEXT NOT NULL,
                    op_id TEXT NOT NULL,
                    updated_at INTEGER NOT NULL,
                    PRIMARY KEY (target_kind, target_id)
                )
                """.trimIndent(),
            )
            v5Conn.execSQL(
                """
                INSERT INTO memory_blocks(
                    id, slug, title, purpose, schema_hint, content, domain, sensitivity,
                    injection_mode, max_chars, owner, pinned, status, sort_order,
                    created_at, updated_at, deleted_at, revision, updated_by_device_id
                ) VALUES (
                    'builtin_self_profile', 'self_profile', '关于我与人生阶段', '个人背景', NULL, '常住上海',
                    'PERSONAL', 'NORMAL', 'ALWAYS', 2000, 'BUILTIN', 0, 'ACTIVE', 10,
                    1759990000000, 1759990000000, NULL, 1, NULL
                )
                """.trimIndent(),
            )
            v5Conn.execSQL(
                """
                INSERT INTO memory_blocks(
                    id, slug, title, purpose, schema_hint, content, domain, sensitivity,
                    injection_mode, max_chars, owner, pinned, status, sort_order,
                    created_at, updated_at, deleted_at, revision, updated_by_device_id
                ) VALUES (
                    'builtin_relationships', 'relationships', '重要关系圈', '关系', NULL, '',
                    'RELATIONSHIPS', 'NORMAL', 'ALWAYS', 2000, 'BUILTIN', 0, 'ACTIVE', 20,
                    1759990000000, 1759990000000, NULL, 1, NULL
                )
                """.trimIndent(),
            )
            v5Conn.execSQL(
                """
                INSERT INTO memory_blocks(
                    id, slug, title, purpose, schema_hint, content, domain, sensitivity,
                    injection_mode, max_chars, owner, pinned, status, sort_order,
                    created_at, updated_at, deleted_at, revision, updated_by_device_id
                ) VALUES (
                    'builtin_active_threads', 'active_threads', '当前在办与长期目标', '目标', NULL, '今年完成全马',
                    'PERSONAL', 'NORMAL', 'ALWAYS', 2000, 'BUILTIN', 1, 'ACTIVE', 50,
                    1759990000000, 1759991000000, NULL, 2, 'dev-old'
                )
                """.trimIndent(),
            )
            v5Conn.execSQL(
                """
                INSERT INTO memory_sync_ops(target_kind, target_id, op_id, updated_at)
                VALUES ('block', 'builtin_relationships', 'stale-op-rel', 1759990000000)
                """.trimIndent(),
            )
            v5Conn.execSQL("PRAGMA user_version = 5")
        } finally {
            v5Conn.close()
        }

        val store = MemoryStore(rootDir, clock = { nowMs })
        try {
            store.ensure()
            val backupDb = File(rootDir, "${MemoryDatabase.BACKUPS_DIR_NAME}/memory.v5.backup.db")
            assertTrue("Expected pre-migration v5 backup", backupDb.isFile && backupDb.length() > 0L)

            val allBlocks = store.listBlocks(includeArchived = true)
            assertFalse(allBlocks.any { it.id == "builtin_relationships" })
            val promoted = allBlocks.firstOrNull { it.id == "builtin_active_threads" }
            assertNotNull(promoted)
            assertEquals(MemoryBlockOwner.USER, promoted!!.owner)
            assertEquals("今年完成全马", promoted.content)
            assertTrue(promoted.pinned)

            val style = store.getBlockBySlug("communication_style")
            assertNotNull(style)
            assertEquals(MemoryDomains.WORK, style!!.domain)

            val verifyConn = BundledSQLiteDriver().open(dbFile.absolutePath)
            try {
                verifyConn.prepare("PRAGMA user_version").use { stmt ->
                    assertTrue(stmt.step())
                    assertEquals(MemoryDatabase.SCHEMA_VERSION.toLong(), stmt.getLong(0))
                }
                verifyConn.prepare("SELECT target_kind FROM memory_sync_ops WHERE target_kind = 'block' AND target_id = 'builtin_active_threads'").use { stmt ->
                    assertTrue(stmt.step())
                    assertEquals("block", stmt.getText(0))
                }
                verifyConn.prepare("SELECT 1 FROM memory_sync_ops WHERE target_kind = 'block' AND target_id = 'builtin_relationships'").use { stmt ->
                    assertFalse("Deleted retired empty builtin must not leave stale sync op", stmt.step())
                }
                verifyConn.prepare("SELECT max_chars FROM memory_blocks WHERE id = 'builtin_self_profile'").use { stmt ->
                    assertTrue(stmt.step())
                    assertEquals(2_000L, stmt.getLong(0))
                }
            } finally {
                verifyConn.close()
            }
        } finally {
            store.close()
        }

        // Schema error (missing table / malformed future setup) must NOT quarantine/destroy the DB file
        val schemaErrDir = Files.createTempDirectory("sora-mem-no-quarantine").toFile()
        try {
            val badDbFile = File(schemaErrDir, MemoryDatabase.DB_FILE_NAME)
            val badConn = driver.open(badDbFile.absolutePath)
            try {
                badConn.execSQL("CREATE TABLE memory_blocks (id TEXT PRIMARY KEY)")
                badConn.execSQL("CREATE TABLE sentinel_user_data (id TEXT PRIMARY KEY)")
                badConn.execSQL("INSERT INTO sentinel_user_data VALUES ('keep-me')")
                badConn.execSQL("PRAGMA user_version = 5")
            } finally {
                badConn.close()
            }
            val badStore = MemoryStore(schemaErrDir, clock = { nowMs })
            var threw = false
            try {
                badStore.ensure()
            } catch (_: Throwable) {
                threw = true
            } finally {
                runCatching { badStore.close() }
            }
            assertTrue("Expected schema error to propagate rather than silently quarantining DB", threw)
            assertTrue("DB file must stay intact on schema migration failure", badDbFile.isFile)
            val corruptBackups = File(schemaErrDir, MemoryDatabase.BACKUPS_DIR_NAME).listFiles().orEmpty()
                .filter { it.name.contains("corrupt", ignoreCase = true) }
            assertTrue("Must not quarantine valid SQLite DB on schema migration failure", corruptBackups.isEmpty())
        } finally {
            schemaErrDir.deleteRecursively()
        }
    }

    @Test
    fun migratesV3SchemaToV4AllowsRecreatingDeletedCustomBlockAndAddsNextRetryAt() = runBlocking {
        rootDir.mkdirs()
        val dbFile = File(rootDir, MemoryDatabase.DB_FILE_NAME)
        val driver = BundledSQLiteDriver()
        val v3Conn = driver.open(dbFile.absolutePath)
        try {
            v3Conn.execSQL(
                """
                CREATE TABLE memory_blocks (
                    id TEXT PRIMARY KEY,
                    slug TEXT NOT NULL UNIQUE,
                    title TEXT NOT NULL,
                    purpose TEXT NOT NULL,
                    schema_hint TEXT,
                    content TEXT NOT NULL DEFAULT '',
                    domain TEXT NOT NULL,
                    sensitivity TEXT NOT NULL DEFAULT 'NORMAL',
                    injection_mode TEXT NOT NULL DEFAULT 'ALWAYS',
                    max_chars INTEGER NOT NULL DEFAULT 2000,
                    owner TEXT NOT NULL DEFAULT 'BUILTIN',
                    pinned INTEGER NOT NULL DEFAULT 0,
                    status TEXT NOT NULL DEFAULT 'ACTIVE',
                    sort_order INTEGER NOT NULL DEFAULT 100,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    deleted_at INTEGER,
                    revision INTEGER NOT NULL DEFAULT 1,
                    updated_by_device_id TEXT
                )
                """.trimIndent(),
            )
            v3Conn.execSQL(
                """
                CREATE TABLE memory_dispatch_queue (
                    id TEXT PRIMARY KEY,
                    job_kind TEXT NOT NULL,
                    priority INTEGER NOT NULL,
                    session_id TEXT,
                    payload_json TEXT NOT NULL,
                    transcript_hash TEXT,
                    attempts INTEGER NOT NULL DEFAULT 0,
                    last_error TEXT,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            v3Conn.execSQL("PRAGMA user_version = 3")
        } finally {
            v3Conn.close()
        }

        val store = MemoryStore(rootDir, clock = { nowMs })
        try {
            store.ensure()
            val first = store.createBlock(
                MemoryBlockDraft(
                    slug = "travel_gear",
                    title = "出行装备",
                    purpose = "常带物品",
                    content = "降噪耳机",
                    owner = MemoryBlockOwner.USER,
                ),
            )
            assertTrue(store.deleteCustomBlock(first.id))
            val recreated = store.createBlock(
                MemoryBlockDraft(
                    slug = "travel_gear",
                    title = "出行装备",
                    purpose = "常带物品",
                    content = "折叠伞",
                    owner = MemoryBlockOwner.USER,
                ),
            )
            assertEquals("travel_gear", recreated.slug)
            assertEquals("折叠伞", store.getBlockBySlug("travel_gear")!!.content)

            val db = MemoryDatabase(rootDir, clock = { nowMs })
            try {
                db.read { conn ->
                    val queueCols = MemoryDatabase.tableColumns(conn, "memory_dispatch_queue")
                    assertTrue("next_retry_at" in queueCols)
                    val version = conn.prepare("PRAGMA user_version").use { stmt ->
                        if (stmt.step()) stmt.getLong(0).toInt() else 0
                    }
                    assertEquals(MemoryDatabase.SCHEMA_VERSION, version)
                    var hasUniqueAutoIndex = false
                    conn.prepare("PRAGMA index_list(memory_blocks)").use { stmt ->
                        while (stmt.step()) {
                            if (stmt.getText(3) == "u") {
                                hasUniqueAutoIndex = true
                            }
                        }
                    }
                    assertFalse(hasUniqueAutoIndex)
                }
            } finally {
                db.close()
            }
        } finally {
            store.close()
        }
    }

    @Test
    fun reopeningV4DatabasePreservesExistingRowsWithoutRebuildingTable() = runBlocking {
        val store = MemoryStore(rootDir, clock = { nowMs })
        store.ensure()
        val created = store.createBlock(
            MemoryBlockDraft(
                slug = "keep_rowid",
                title = "保留检查",
                purpose = "冷启动不重建表",
                content = "稳定内容",
                owner = MemoryBlockOwner.USER,
            ),
        )
        store.close()

        val initialRowId: Long
        val checkDb = MemoryDatabase(rootDir, clock = { nowMs })
        try {
            initialRowId = checkDb.read { conn ->
                conn.prepare("SELECT rowid FROM memory_blocks WHERE id = ?").use { stmt ->
                    stmt.bindText(1, created.id)
                    assertTrue(stmt.step())
                    stmt.getLong(0)
                }
            }
            checkDb.read { conn ->
                var hasUniqueAutoIndex = false
                conn.prepare("PRAGMA index_list(memory_blocks)").use { stmt ->
                    while (stmt.step()) {
                        if (stmt.getText(3) == "u") hasUniqueAutoIndex = true
                    }
                }
                assertFalse(hasUniqueAutoIndex)
            }
        } finally {
            checkDb.close()
        }

        val reopened = MemoryDatabase(rootDir, clock = { nowMs })
        try {
            val rowIdAfterReopen = reopened.read { conn ->
                conn.prepare("SELECT rowid FROM memory_blocks WHERE id = ?").use { stmt ->
                    stmt.bindText(1, created.id)
                    assertTrue(stmt.step())
                    stmt.getLong(0)
                }
            }
            assertEquals(initialRowId, rowIdAfterReopen)
        } finally {
            reopened.close()
        }
    }
}
