import { randomUUID } from 'node:crypto'
import { mkdirSync } from 'node:fs'
import path from 'node:path'
import { DatabaseSync } from 'node:sqlite'
import type {
  ErrorCode,
  GroupAttachmentMetaWire,
  GroupMessageWire,
  GroupRecordWire,
  GroupReplyStatusWire,
  GroupReplyWire,
  GroupWorkingDirWire,
  SuperHostInfo,
} from '@sora/protocol'
import { GROUP_REPLY_STATUSES, parseGroupAttachmentMeta } from '@sora/protocol'

export class GroupStoreError extends Error {
  readonly status: number
  readonly code: ErrorCode

  constructor(status: number, code: ErrorCode, message: string) {
    super(message)
    this.name = 'GroupStoreError'
    this.status = status
    this.code = code
  }
}

export interface AccountRecord {
  id: string
  secretHash: string
  createdAt: number
}

export interface DeviceRecord {
  id: string
  name: string
  platform: string
  installId: string
  tokenHash: string
  createdAt: number
  lastSeen: number
  revoked: boolean
}

export interface RevokeDeviceResult {
  status: 'revoked' | 'already_revoked' | 'not_found'
  updatedGroups: GroupRecordWire[]
  updatedReplies: Array<{ groupId: string; messageId: string; reply: GroupReplyWire }>
  superHostChanged: boolean
  nextSuperHost: SuperHostInfo | null
}

export interface EnrollDeviceInput {
  id: string
  name: string
  platform: string
  installId: string
  tokenHash: string
  now: number
  pairCode?: string
  eligibleFallbackIds?: ReadonlySet<string>
}

export type EnrollDeviceResult =
  | {
      ok: true
      device: DeviceRecord
      replacedDeviceIds: string[]
      updatedGroups: GroupRecordWire[]
      updatedReplies: Array<{ groupId: string; messageId: string; reply: GroupReplyWire }>
      superHostChanged: boolean
      nextSuperHost: SuperHostInfo | null
    }
  | { ok: false; code: 'invalid_pair_code' }

export type PairCodeStatus = 'ok' | 'missing' | 'used' | 'expired' | 'too_many_attempts'

const PAIR_CODE_ATTEMPTS = 5
const EXPIRED_PAIR_CODE_RETENTION_MS = 24 * 60 * 60 * 1000
const SAFE_GROUP_ID_PATTERN = /^[A-Za-z0-9_-]{1,64}$/

export class RelayStore {
  private readonly db: DatabaseSync

  constructor(dataDir: string) {
    mkdirSync(dataDir, { recursive: true })
    this.db = new DatabaseSync(path.join(dataDir, 'relay.db'))
    this.db.exec('PRAGMA busy_timeout = 5000')
    this.db.exec('PRAGMA journal_mode = WAL')
    this.db.exec(`
      CREATE TABLE IF NOT EXISTS accounts (
        id TEXT PRIMARY KEY,
        secret_hash TEXT NOT NULL,
        created_at INTEGER NOT NULL
      );
      CREATE TABLE IF NOT EXISTS devices (
        id TEXT PRIMARY KEY,
        name TEXT NOT NULL,
        platform TEXT NOT NULL,
        install_id TEXT NOT NULL,
        token_hash TEXT NOT NULL UNIQUE,
        created_at INTEGER NOT NULL,
        last_seen INTEGER NOT NULL,
        revoked INTEGER NOT NULL DEFAULT 0
      );
      CREATE INDEX IF NOT EXISTS idx_devices_install_active
        ON devices(install_id) WHERE revoked = 0;
      CREATE TABLE IF NOT EXISTS pair_codes (
        code TEXT PRIMARY KEY,
        created_at INTEGER NOT NULL,
        expires_at INTEGER NOT NULL,
        used_at INTEGER,
        attempts INTEGER NOT NULL DEFAULT 0
      );
      CREATE TABLE IF NOT EXISTS memory_leases (
        name TEXT PRIMARY KEY,
        device_id TEXT NOT NULL,
        lease_id TEXT NOT NULL,
        expires_at INTEGER NOT NULL
      );
      CREATE TABLE IF NOT EXISTS super_host (
        singleton_id INTEGER PRIMARY KEY CHECK (singleton_id = 1),
        device_id TEXT,
        epoch INTEGER NOT NULL,
        updated_at INTEGER NOT NULL,
        updated_by TEXT
      );
      CREATE TABLE IF NOT EXISTS super_state_snapshots (
        singleton_id INTEGER PRIMARY KEY CHECK (singleton_id = 1),
        epoch INTEGER NOT NULL,
        revision INTEGER NOT NULL,
        host_device_id TEXT NOT NULL,
        updated_at INTEGER NOT NULL,
        sha256 TEXT NOT NULL,
        payload_gzip BLOB NOT NULL
      );
      CREATE TABLE IF NOT EXISTS user_profile (
        singleton_id INTEGER PRIMARY KEY CHECK (singleton_id = 1),
        nickname TEXT NOT NULL DEFAULT '',
        avatar_data_url TEXT,
        updated_at INTEGER NOT NULL DEFAULT 0
      );
      CREATE TABLE IF NOT EXISTS groups (
        id TEXT PRIMARY KEY,
        name TEXT NOT NULL,
        project_brief TEXT NOT NULL DEFAULT '',
        working_dir_device_id TEXT,
        working_dir_path TEXT,
        member_bot_refs_json TEXT NOT NULL DEFAULT '[]',
        enabled_in_super INTEGER NOT NULL DEFAULT 1,
        version INTEGER NOT NULL DEFAULT 1,
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL,
        deleted_at INTEGER
      );
      CREATE TABLE IF NOT EXISTS group_messages (
        id TEXT PRIMARY KEY,
        group_id TEXT NOT NULL,
        seq INTEGER NOT NULL,
        sender_device_id TEXT NOT NULL,
        text TEXT NOT NULL,
        images_json TEXT NOT NULL DEFAULT '[]',
        attachments_json TEXT NOT NULL DEFAULT '[]',
        target_bot_refs_json TEXT NOT NULL DEFAULT '[]',
        is_broadcast INTEGER NOT NULL DEFAULT 1,
        created_at INTEGER NOT NULL
      );
      CREATE INDEX IF NOT EXISTS idx_group_messages_group_seq
        ON group_messages(group_id, seq DESC);
      CREATE TABLE IF NOT EXISTS group_replies (
        message_id TEXT NOT NULL,
        group_id TEXT NOT NULL,
        bot_ref TEXT NOT NULL,
        bot_name TEXT NOT NULL,
        bot_avatar TEXT,
        device_id TEXT NOT NULL,
        session_id TEXT,
        run_id TEXT,
        status TEXT NOT NULL,
        text TEXT NOT NULL DEFAULT '',
        cards_json TEXT NOT NULL DEFAULT '[]',
        pending_question_json TEXT,
        error TEXT,
        updated_at INTEGER NOT NULL,
        PRIMARY KEY (message_id, bot_ref)
      );
    `)
    this.ensureGroupsPreviewColumns()
    this.ensureGroupMessagesColumns()
    this.ensureGroupRepliesColumns()
    this.ensureValidExistingSuperHost()
  }

  private ensureGroupMessagesColumns(): void {
    const cols = this.db.prepare('PRAGMA table_info(group_messages)').all() as Array<{ name?: string }>
    const existing = new Set(cols.map((c) => c.name))
    if (!existing.has('attachments_json')) {
      this.db.exec("ALTER TABLE group_messages ADD COLUMN attachments_json TEXT NOT NULL DEFAULT '[]'")
    }
  }

  private ensureGroupsPreviewColumns(): void {
    const cols = this.db.prepare('PRAGMA table_info(groups)').all() as Array<{ name?: string }>
    const existing = new Set(cols.map((c) => c.name))
    if (!existing.has('last_message_preview')) {
      this.db.exec('ALTER TABLE groups ADD COLUMN last_message_preview TEXT')
    }
    if (!existing.has('last_message_at')) {
      this.db.exec('ALTER TABLE groups ADD COLUMN last_message_at INTEGER')
    }
    if (!existing.has('enabled_in_super')) {
      this.db.exec('ALTER TABLE groups ADD COLUMN enabled_in_super INTEGER NOT NULL DEFAULT 1')
    }
  }

  private ensureGroupRepliesColumns(): void {
    const cols = this.db.prepare('PRAGMA table_info(group_replies)').all() as Array<{ name?: string }>
    const existing = new Set(cols.map((c) => c.name))
    if (!existing.has('attempt')) {
      this.db.exec('ALTER TABLE group_replies ADD COLUMN attempt INTEGER NOT NULL DEFAULT 1')
    }
    if (!existing.has('revision')) {
      this.db.exec('ALTER TABLE group_replies ADD COLUMN revision INTEGER NOT NULL DEFAULT 0')
    }
    if (!existing.has('stage')) {
      this.db.exec('ALTER TABLE group_replies ADD COLUMN stage TEXT')
    }
    this.db.exec('CREATE INDEX IF NOT EXISTS idx_group_replies_group_id ON group_replies(group_id)')
  }

  close(): void {
    this.db.close()
  }

  get database(): DatabaseSync {
    return this.db
  }

  account(): AccountRecord | null {
    const row = this.db.prepare('SELECT id, secret_hash, created_at FROM accounts LIMIT 1').get() as
      | { id: string; secret_hash: string; created_at: number }
      | undefined
    if (!row) return null
    return { id: row.id, secretHash: row.secret_hash, createdAt: row.created_at }
  }

  createAccount(id: string, secretHash: string, now: number): AccountRecord {
    this.db.prepare('INSERT INTO accounts (id, secret_hash, created_at) VALUES (?, ?, ?)').run(id, secretHash, now)
    return { id, secretHash, createdAt: now }
  }

  createDevice(device: Omit<DeviceRecord, 'revoked'>, _now: number): DeviceRecord {
    this.db
      .prepare(
        'INSERT INTO devices (id, name, platform, install_id, token_hash, created_at, last_seen, revoked) VALUES (?, ?, ?, ?, ?, ?, ?, 0)',
      )
      .run(device.id, device.name, device.platform, device.installId, device.tokenHash, device.createdAt, device.lastSeen)
    return { ...device, revoked: false }
  }

  enrollDevice(input: EnrollDeviceInput): EnrollDeviceResult {
    this.db.exec('BEGIN IMMEDIATE')
    try {
      if (input.pairCode !== undefined) {
        const status = this.consumePairCodeLocked(input.pairCode, input.now)
        if (status !== 'ok') {
          this.registerPairCodeFailureLocked(input.pairCode)
          this.db.exec('COMMIT')
          return { ok: false, code: 'invalid_pair_code' }
        }
      }

      const activeSameInstall = this.db
        .prepare('SELECT id FROM devices WHERE install_id = ? AND revoked = 0 ORDER BY created_at ASC')
        .all(input.installId) as Array<{ id: string }>

      const replacedDeviceIds: string[] = []
      const updatedGroupsById = new Map<string, GroupRecordWire>()
      const updatedReplies: Array<{ groupId: string; messageId: string; reply: GroupReplyWire }> = []
      let superHostChanged = false
      let nextSuperHost: SuperHostInfo | null = null

      for (const oldDev of activeSameInstall) {
        const res = this.revokeDeviceLocked(oldDev.id, input.now, input.eligibleFallbackIds)
        if (res.status !== 'revoked') continue
        replacedDeviceIds.push(oldDev.id)
        for (const grp of res.updatedGroups) updatedGroupsById.set(grp.id, grp)
        updatedReplies.push(...res.updatedReplies)
        if (res.superHostChanged) {
          superHostChanged = true
          nextSuperHost = res.nextSuperHost
        }
      }

      this.db
        .prepare(
          'INSERT INTO devices (id, name, platform, install_id, token_hash, created_at, last_seen, revoked) VALUES (?, ?, ?, ?, ?, ?, ?, 0)',
        )
        .run(input.id, input.name, input.platform, input.installId, input.tokenHash, input.now, input.now)

      this.db.exec('COMMIT')
      return {
        ok: true,
        device: {
          id: input.id,
          name: input.name,
          platform: input.platform,
          installId: input.installId,
          tokenHash: input.tokenHash,
          createdAt: input.now,
          lastSeen: input.now,
          revoked: false,
        },
        replacedDeviceIds,
        updatedGroups: [...updatedGroupsById.values()],
        updatedReplies,
        superHostChanged,
        nextSuperHost,
      }
    } catch (error) {
      try {
        this.db.exec('ROLLBACK')
      } catch {}
      throw error
    }
  }

  ensureSuperHostIfUnset(deviceId: string, now: number): { superHost: SuperHostInfo; assigned: boolean } | null {
    this.db.exec('BEGIN IMMEDIATE')
    try {
      const target = this.db
        .prepare('SELECT id, revoked FROM devices WHERE id = ?')
        .get(deviceId) as { id: string; revoked: number } | undefined
      if (!target || target.revoked !== 0) {
        this.db.exec('COMMIT')
        return null
      }
      const existingHost = this.db
        .prepare('SELECT device_id, epoch FROM super_host WHERE singleton_id = 1')
        .get() as { device_id: string | null; epoch: number } | undefined
      if (existingHost && existingHost.device_id !== null) {
        this.db.exec('COMMIT')
        const current = this.superHost()
        return current ? { superHost: current, assigned: false } : null
      }
      const snapshot = this.db
        .prepare('SELECT epoch FROM super_state_snapshots WHERE singleton_id = 1')
        .get() as { epoch: number } | undefined
      const baseEpoch = Math.max(existingHost?.epoch ?? 0, snapshot?.epoch ?? 0)
      const nextEpoch = baseEpoch + 1
      this.db
        .prepare(
          `INSERT INTO super_host (singleton_id, device_id, epoch, updated_at, updated_by)
           VALUES (1, ?, ?, ?, ?)
           ON CONFLICT(singleton_id) DO UPDATE SET
             device_id = excluded.device_id,
             epoch = excluded.epoch,
             updated_at = excluded.updated_at,
             updated_by = excluded.updated_by`,
        )
        .run(deviceId, nextEpoch, now, deviceId)
      this.db.exec('COMMIT')
      const current = this.superHost()
      return current ? { superHost: current, assigned: true } : null
    } catch (error) {
      try {
        this.db.exec('ROLLBACK')
      } catch {}
      throw error
    }
  }

  deviceByTokenHash(tokenHash: string): DeviceRecord | null {
    const row = this.db
      .prepare('SELECT id, name, platform, install_id, token_hash, created_at, last_seen, revoked FROM devices WHERE token_hash = ?')
      .get(tokenHash) as DeviceRow | undefined
    return row ? toDevice(row) : null
  }

  listDevices(): DeviceRecord[] {
    const rows = this.db
      .prepare('SELECT id, name, platform, install_id, token_hash, created_at, last_seen, revoked FROM devices ORDER BY created_at')
      .all() as unknown as DeviceRow[]
    return rows.map(toDevice)
  }

  revokeDevice(
    id: string,
    now: number,
    eligibleFallbackIds?: ReadonlySet<string>,
  ): RevokeDeviceResult {
    this.db.exec('BEGIN IMMEDIATE')
    try {
      const result = this.revokeDeviceLocked(id, now, eligibleFallbackIds)
      this.db.exec('COMMIT')
      return result
    } catch (error) {
      try {
        this.db.exec('ROLLBACK')
      } catch {}
      throw error
    }
  }

  private revokeDeviceLocked(
    id: string,
    now: number,
    eligibleFallbackIds?: ReadonlySet<string>,
  ): RevokeDeviceResult {
    const existing = this.db
      .prepare('SELECT id, revoked FROM devices WHERE id = ?')
      .get(id) as { id: string; revoked: number } | undefined
    if (!existing) {
      return {
        status: 'not_found',
        updatedGroups: [],
        updatedReplies: [],
        superHostChanged: false,
        nextSuperHost: null,
      }
    }
    if (existing.revoked !== 0) {
      return {
        status: 'already_revoked',
        updatedGroups: [],
        updatedReplies: [],
        superHostChanged: false,
        nextSuperHost: null,
      }
    }

    this.db.prepare('UPDATE devices SET revoked = 1, last_seen = ? WHERE id = ? AND revoked = 0').run(now, id)
    this.db.prepare('DELETE FROM memory_leases WHERE device_id = ?').run(id)

    let superHostChanged = false
    let nextSuperHost: SuperHostInfo | null = null
    const currentHost = this.db
      .prepare('SELECT device_id, epoch FROM super_host WHERE singleton_id = 1')
      .get() as { device_id: string | null; epoch: number } | undefined
    if (currentHost && currentHost.device_id === id) {
      const candidates = this.db
        .prepare('SELECT id FROM devices WHERE revoked = 0 AND id != ? ORDER BY created_at ASC, rowid ASC')
        .all(id) as unknown as Array<{ id: string }>
      const fallback = eligibleFallbackIds
        ? candidates.find((c) => eligibleFallbackIds.has(c.id))
        : candidates[0]
      const snap = this.db
        .prepare('SELECT epoch FROM super_state_snapshots WHERE singleton_id = 1')
        .get() as { epoch: number } | undefined
      const nextEpoch = Math.max(currentHost.epoch, snap?.epoch ?? 0) + 1
      this.db
        .prepare('UPDATE super_host SET device_id = ?, epoch = ?, updated_at = ?, updated_by = NULL WHERE singleton_id = 1')
        .run(fallback ? fallback.id : null, nextEpoch, now)
      superHostChanged = true
      nextSuperHost = this.superHost()
    }

    const updatedGroups: GroupRecordWire[] = []
    const prefix = `bot:${id}:`
    const groupRows = this.db
      .prepare('SELECT id, working_dir_device_id, member_bot_refs_json, version, updated_at FROM groups WHERE deleted_at IS NULL')
      .all() as Array<{
      id: string
      working_dir_device_id: string | null
      member_bot_refs_json: string
      version: number
      updated_at: number
    }>
    const updateGroupMembers = this.db.prepare(
      'UPDATE groups SET member_bot_refs_json = ?, working_dir_device_id = ?, working_dir_path = ?, version = ?, updated_at = ? WHERE id = ?',
    )
    const selectFullGroup = this.db.prepare(
      `SELECT id, name, project_brief, working_dir_device_id, working_dir_path, member_bot_refs_json, enabled_in_super, version, created_at, updated_at, last_message_preview, last_message_at
       FROM groups WHERE id = ?`,
    )
    for (const grp of groupRows) {
      const members = safeParseStringArray(grp.member_bot_refs_json)
      const filteredMembers = members.filter((ref) => !ref.startsWith(prefix))
      const membersChanged = filteredMembers.length !== members.length
      const wdChanged = grp.working_dir_device_id === id
      if (!membersChanged && !wdChanged) continue
      const nextVersion = grp.version + 1
      const nextUpdatedAt = Math.max(now, grp.updated_at)
      if (wdChanged) {
        updateGroupMembers.run(JSON.stringify(filteredMembers), null, null, nextVersion, nextUpdatedAt, grp.id)
      } else {
        const wdRow = this.db
          .prepare('SELECT working_dir_device_id, working_dir_path FROM groups WHERE id = ?')
          .get(grp.id) as { working_dir_device_id: string | null; working_dir_path: string | null }
        updateGroupMembers.run(
          JSON.stringify(filteredMembers),
          wdRow.working_dir_device_id,
          wdRow.working_dir_path,
          nextVersion,
          nextUpdatedAt,
          grp.id,
        )
      }
      const updatedRow = selectFullGroup.get(grp.id) as GroupRow | undefined
      if (updatedRow) updatedGroups.push(toGroupRecord(updatedRow))
    }

    const activeReplyRows = this.db
      .prepare(
        `SELECT gr.message_id, gr.group_id, gr.bot_ref, gr.revision, gr.updated_at
         FROM group_replies gr
         JOIN groups g ON g.id = gr.group_id
         WHERE g.deleted_at IS NULL AND gr.device_id = ? AND gr.status IN ('pending', 'queued', 'running')`,
      )
      .all(id) as Array<{
      message_id: string
      group_id: string
      bot_ref: string
      revision: number
      updated_at: number
    }>
    const updatedReplies: Array<{ groupId: string; messageId: string; reply: GroupReplyWire }> = []
    if (activeReplyRows.length > 0) {
      const updateReply = this.db.prepare(
        `UPDATE group_replies
         SET status = 'offline', pending_question_json = NULL, error = 'device revoked', revision = ?, updated_at = ?, stage = NULL
         WHERE message_id = ? AND bot_ref = ?`,
      )
      const selectReply = this.db.prepare(
        `SELECT message_id, group_id, bot_ref, bot_name, bot_avatar, device_id, session_id, run_id, status, text, cards_json, pending_question_json, error, updated_at, attempt, revision, stage
         FROM group_replies WHERE message_id = ? AND bot_ref = ?`,
      )
      for (const rr of activeReplyRows) {
        const nextTs = rr.updated_at >= now ? rr.updated_at + 1 : now
        const nextRev = rr.revision + 1
        updateReply.run(nextRev, nextTs, rr.message_id, rr.bot_ref)
        const saved = selectReply.get(rr.message_id, rr.bot_ref) as GroupReplyRow | undefined
        if (saved) {
          updatedReplies.push({ groupId: rr.group_id, messageId: rr.message_id, reply: toGroupReply(saved) })
        }
      }
    }

    return {
      status: 'revoked',
      updatedGroups,
      updatedReplies,
      superHostChanged,
      nextSuperHost,
    }
  }

  renameDevice(id: string, name: string, _now: number): DeviceRecord | null {
    const result = this.db
      .prepare('UPDATE devices SET name = ? WHERE id = ? AND revoked = 0')
      .run(name, id)
    if (Number(result.changes) === 0) return null
    const row = this.db
      .prepare('SELECT id, name, platform, install_id, token_hash, created_at, last_seen, revoked FROM devices WHERE id = ?')
      .get(id) as DeviceRow | undefined
    return row ? toDevice(row) : null
  }

  touchDevice(id: string, now: number): void {
    this.db.prepare('UPDATE devices SET last_seen = ? WHERE id = ?').run(now, id)
  }

  createPairCode(code: string, now: number, ttlMs: number): { expiresAt: number } {
    this.db.prepare('DELETE FROM pair_codes WHERE expires_at < ?').run(now - EXPIRED_PAIR_CODE_RETENTION_MS)
    const expiresAt = now + ttlMs
    this.db
      .prepare('INSERT INTO pair_codes (code, created_at, expires_at, used_at, attempts) VALUES (?, ?, ?, NULL, 0)')
      .run(code, now, expiresAt)
    return { expiresAt }
  }

  consumePairCode(code: string, now: number): PairCodeStatus {
    return this.consumePairCodeLocked(code, now)
  }

  private consumePairCodeLocked(code: string, now: number): PairCodeStatus {
    const row = this.db
      .prepare('SELECT code, expires_at, used_at, attempts FROM pair_codes WHERE code = ?')
      .get(code) as { code: string; expires_at: number; used_at: number | null; attempts: number } | undefined
    if (!row) return 'missing'
    if (row.used_at !== null) return 'used'
    if (row.attempts >= PAIR_CODE_ATTEMPTS) return 'too_many_attempts'
    if (row.expires_at < now) return 'expired'
    this.db.prepare('UPDATE pair_codes SET used_at = ? WHERE code = ?').run(now, code)
    return 'ok'
  }

  registerPairCodeFailure(code: string): void {
    this.registerPairCodeFailureLocked(code)
  }

  private registerPairCodeFailureLocked(code: string): void {
    this.db.prepare('UPDATE pair_codes SET attempts = attempts + 1 WHERE code = ?').run(code)
  }

  acquireLease(
    name: string,
    deviceId: string,
    leaseId: string,
    now: number,
    ttlMs: number,
    minIntervalMs = 0,
    lastCompletedAt: number | null = null,
  ): { acquired: boolean; leaseId?: string; holderDeviceId?: string; expiresAt: number } {
    this.db.exec('BEGIN IMMEDIATE')
    try {
      if (minIntervalMs > 0 && lastCompletedAt !== null && now - lastCompletedAt < minIntervalMs) {
        this.db.exec('COMMIT')
        return {
          acquired: false,
          expiresAt: lastCompletedAt + minIntervalMs,
        }
      }
      const existing = this.db
        .prepare('SELECT device_id, expires_at FROM memory_leases WHERE name = ?')
        .get(name) as { device_id: string; expires_at: number } | undefined
      if (existing && existing.expires_at > now && existing.device_id !== deviceId) {
        const holder = this.db
          .prepare('SELECT revoked FROM devices WHERE id = ?')
          .get(existing.device_id) as { revoked: number } | undefined
        if (holder && holder.revoked === 0) {
          this.db.exec('COMMIT')
          return {
            acquired: false,
            holderDeviceId: existing.device_id,
            expiresAt: existing.expires_at,
          }
        }
      }
      const expiresAt = now + ttlMs
      this.db
        .prepare('INSERT OR REPLACE INTO memory_leases (name, device_id, lease_id, expires_at) VALUES (?, ?, ?, ?)')
        .run(name, deviceId, leaseId, expiresAt)
      this.db.exec('COMMIT')
      return { acquired: true, leaseId, expiresAt }
    } catch (error) {
      try {
        this.db.exec('ROLLBACK')
      } catch {}
      throw error
    }
  }

  releaseLease(name: string, deviceId: string, leaseId?: string): boolean {
    const result = leaseId
      ? this.db
          .prepare('DELETE FROM memory_leases WHERE name = ? AND device_id = ? AND lease_id = ?')
          .run(name, deviceId, leaseId)
      : this.db.prepare('DELETE FROM memory_leases WHERE name = ? AND device_id = ?').run(name, deviceId)
    return Number(result.changes) > 0
  }

  superHost(): SuperHostInfo | null {
    const row = this.db
      .prepare(
        `SELECT s.device_id, s.epoch, s.updated_at, s.updated_by
         FROM super_host s
         INNER JOIN devices d ON d.id = s.device_id AND d.revoked = 0
         WHERE s.singleton_id = 1`,
      )
      .get() as { device_id: string | null; epoch: number; updated_at: number; updated_by: string | null } | undefined
    if (!row || !row.device_id) return null
    const snap = this.db
      .prepare('SELECT epoch, revision, updated_at FROM super_state_snapshots WHERE singleton_id = 1')
      .get() as { epoch: number; revision: number; updated_at: number } | undefined
    const info: SuperHostInfo = {
      deviceId: row.device_id,
      epoch: row.epoch,
      updatedAt: row.updated_at,
      updatedBy: row.updated_by,
    }
    if (snap && snap.epoch === row.epoch) {
      info.snapshotRevision = snap.revision
      info.snapshotUpdatedAt = snap.updated_at
    }
    return info
  }

  failoverOrClearSuperHost(
    droppingDeviceId: string,
    candidateDeviceId: string | null,
    now: number,
  ): { superHost: SuperHostInfo | null; changed: boolean } {
    this.db.exec('BEGIN IMMEDIATE')
    try {
      const existing = this.db
        .prepare('SELECT device_id, epoch FROM super_host WHERE singleton_id = 1')
        .get() as { device_id: string | null; epoch: number } | undefined
      if (!existing || existing.device_id !== droppingDeviceId) {
        this.db.exec('COMMIT')
        return { superHost: this.superHost(), changed: false }
      }
      let nextDeviceId: string | null = null
      if (candidateDeviceId) {
        const cand = this.db
          .prepare('SELECT id, revoked FROM devices WHERE id = ?')
          .get(candidateDeviceId) as { id: string; revoked: number } | undefined
        if (cand && cand.revoked === 0) {
          nextDeviceId = cand.id
        }
      }
      const snap = this.db
        .prepare('SELECT epoch FROM super_state_snapshots WHERE singleton_id = 1')
        .get() as { epoch: number } | undefined
      const baseEpoch = Math.max(existing.epoch ?? 0, snap?.epoch ?? 0)
      const nextEpoch = baseEpoch + 1
      this.db
        .prepare(
          'UPDATE super_host SET device_id = ?, epoch = ?, updated_at = ?, updated_by = NULL WHERE singleton_id = 1',
        )
        .run(nextDeviceId, nextEpoch, now)
      this.db.exec('COMMIT')
      return { superHost: this.superHost(), changed: true }
    } catch (error) {
      try {
        this.db.exec('ROLLBACK')
      } catch {}
      throw error
    }
  }

  setSuperHost(
    targetDeviceId: string,
    expectedEpoch: number | undefined,
    updatedBy: string,
    now: number,
  ): { ok: true; superHost: SuperHostInfo; changed: boolean } | { ok: false; code: 'not_found' | 'conflict'; message: string } {
    this.db.exec('BEGIN IMMEDIATE')
    try {
      const target = this.db
        .prepare('SELECT id, revoked FROM devices WHERE id = ?')
        .get(targetDeviceId) as { id: string; revoked: number } | undefined
      if (!target || target.revoked !== 0) {
        this.db.exec('COMMIT')
        return { ok: false, code: 'not_found', message: `unknown or revoked device: ${targetDeviceId}` }
      }
      const existing = this.db
        .prepare('SELECT device_id, epoch, updated_at, updated_by FROM super_host WHERE singleton_id = 1')
        .get() as { device_id: string | null; epoch: number; updated_at: number; updated_by: string | null } | undefined
      if (expectedEpoch !== undefined && existing && existing.epoch !== expectedEpoch) {
        this.db.exec('COMMIT')
        return {
          ok: false,
          code: 'conflict',
          message: `super host epoch mismatch: expected ${expectedEpoch}, current ${existing.epoch}`,
        }
      }
      if (expectedEpoch !== undefined && !existing) {
        this.db.exec('COMMIT')
        return {
          ok: false,
          code: 'conflict',
          message: `super host epoch mismatch: expected ${expectedEpoch}, current none`,
        }
      }
      if (existing && existing.device_id === targetDeviceId) {
        this.db.exec('COMMIT')
        return { ok: true, superHost: this.superHost()!, changed: false }
      }
      const snap = this.db
        .prepare('SELECT epoch FROM super_state_snapshots WHERE singleton_id = 1')
        .get() as { epoch: number } | undefined
      const baseEpoch = Math.max(existing?.epoch ?? 0, snap?.epoch ?? 0)
      const nextEpoch = baseEpoch + 1
      this.db
        .prepare(
          `INSERT INTO super_host (singleton_id, device_id, epoch, updated_at, updated_by)
           VALUES (1, ?, ?, ?, ?)
           ON CONFLICT(singleton_id) DO UPDATE SET
             device_id = excluded.device_id,
             epoch = excluded.epoch,
             updated_at = excluded.updated_at,
             updated_by = excluded.updated_by`,
        )
        .run(targetDeviceId, nextEpoch, now, updatedBy)
      this.db.exec('COMMIT')
      return { ok: true, superHost: this.superHost()!, changed: true }
    } catch (error) {
      try {
        this.db.exec('ROLLBACK')
      } catch {}
      throw error
    }
  }

  saveSuperSnapshot(
    deviceId: string,
    epoch: number,
    payloadGzip: Uint8Array,
    sha256Hex: string,
    now: number,
  ):
    | { ok: true; epoch: number; revision: number; updatedAt: number; sha256: string }
    | { ok: false; code: 'conflict'; message: string } {
    this.db.exec('BEGIN IMMEDIATE')
    try {
      const host = this.db
        .prepare('SELECT device_id, epoch FROM super_host WHERE singleton_id = 1')
        .get() as { device_id: string; epoch: number } | undefined
      if (!host || host.device_id !== deviceId || host.epoch !== epoch) {
        this.db.exec('COMMIT')
        return {
          ok: false,
          code: 'conflict',
          message: `stale or unauthorized super host snapshot push (expected ${host?.device_id ?? 'none'}@${host?.epoch ?? 0})`,
        }
      }
      const prev = this.db
        .prepare('SELECT revision FROM super_state_snapshots WHERE singleton_id = 1')
        .get() as { revision: number } | undefined
      const nextRevision = (prev?.revision ?? 0) + 1
      this.db
        .prepare(
          `INSERT INTO super_state_snapshots (singleton_id, epoch, revision, host_device_id, updated_at, sha256, payload_gzip)
           VALUES (1, ?, ?, ?, ?, ?, ?)
           ON CONFLICT(singleton_id) DO UPDATE SET
             epoch = excluded.epoch,
             revision = excluded.revision,
             host_device_id = excluded.host_device_id,
             updated_at = excluded.updated_at,
             sha256 = excluded.sha256,
             payload_gzip = excluded.payload_gzip`,
        )
        .run(epoch, nextRevision, deviceId, now, sha256Hex, payloadGzip)
      this.db.exec('COMMIT')
      return { ok: true, epoch, revision: nextRevision, updatedAt: now, sha256: sha256Hex }
    } catch (error) {
      try {
        this.db.exec('ROLLBACK')
      } catch {}
      throw error
    }
  }

  getSuperSnapshot(): SuperSnapshotRecord | null {
    const row = this.db
      .prepare('SELECT epoch, revision, host_device_id, updated_at, sha256, payload_gzip FROM super_state_snapshots WHERE singleton_id = 1')
      .get() as
      | {
          epoch: number
          revision: number
          host_device_id: string
          updated_at: number
          sha256: string
          payload_gzip: Uint8Array
        }
      | undefined
    if (!row) return null
    return {
      epoch: row.epoch,
      revision: row.revision,
      hostDeviceId: row.host_device_id,
      updatedAt: row.updated_at,
      sha256: row.sha256,
      payloadGzip: Buffer.from(row.payload_gzip),
    }
  }

  getUserProfile(): { nickname: string; avatarDataUrl: string | null; updatedAt: number } | null {
    const row = this.db
      .prepare('SELECT nickname, avatar_data_url, updated_at FROM user_profile WHERE singleton_id = 1')
      .get() as { nickname: string; avatar_data_url: string | null; updated_at: number } | undefined
    if (!row) return null
    return {
      nickname: row.nickname,
      avatarDataUrl: row.avatar_data_url ?? null,
      updatedAt: row.updated_at,
    }
  }

  putUserProfile(
    input: { nickname?: string; avatarDataUrl?: string | null; updatedAt?: number },
    now: number,
  ): { profile: { nickname: string; avatarDataUrl: string | null; updatedAt: number }; updated: boolean } {
    this.db.exec('BEGIN IMMEDIATE')
    try {
      const existing = this.getUserProfile()
      const incomingTs =
        typeof input.updatedAt === 'number' && Number.isFinite(input.updatedAt) && input.updatedAt > 0
          ? Math.floor(input.updatedAt)
          : now
      if (existing && existing.updatedAt > incomingTs) {
        this.db.exec('COMMIT')
        return { profile: existing, updated: false }
      }
      const nextNickname = input.nickname !== undefined ? input.nickname : (existing?.nickname ?? '')
      const nextAvatar = input.avatarDataUrl !== undefined ? input.avatarDataUrl : (existing?.avatarDataUrl ?? null)
      const nextUpdatedAt = existing ? Math.max(incomingTs, existing.updatedAt + (existing.updatedAt === incomingTs ? 1 : 0)) : incomingTs
      this.db
        .prepare(
          `INSERT INTO user_profile (singleton_id, nickname, avatar_data_url, updated_at)
           VALUES (1, ?, ?, ?)
           ON CONFLICT(singleton_id) DO UPDATE SET
             nickname = excluded.nickname,
             avatar_data_url = excluded.avatar_data_url,
             updated_at = excluded.updated_at`,
        )
        .run(nextNickname, nextAvatar, nextUpdatedAt)
      this.db.exec('COMMIT')
      return {
        profile: {
          nickname: nextNickname,
          avatarDataUrl: nextAvatar,
          updatedAt: nextUpdatedAt,
        },
        updated: true,
      }
    } catch (error) {
      try {
        this.db.exec('ROLLBACK')
      } catch {}
      throw error
    }
  }

  private ensureValidExistingSuperHost(): void {
    const existing = this.db
      .prepare('SELECT device_id FROM super_host WHERE singleton_id = 1')
      .get() as { device_id: string | null } | undefined
    if (!existing || !existing.device_id) return
    const dev = this.db
      .prepare('SELECT id, revoked FROM devices WHERE id = ?')
      .get(existing.device_id) as { id: string; revoked: number } | undefined
    if (!dev || dev.revoked !== 0) {
      this.db.prepare('UPDATE super_host SET device_id = NULL, updated_by = NULL WHERE singleton_id = 1').run()
    }
  }

  listGroups(): GroupRecordWire[] {
    const rows = this.db
      .prepare(
        `SELECT id, name, project_brief, working_dir_device_id, working_dir_path, member_bot_refs_json, enabled_in_super, version, created_at, updated_at, last_message_preview, last_message_at
         FROM groups WHERE deleted_at IS NULL ORDER BY created_at ASC, id ASC`,
      )
      .all() as unknown as GroupRow[]
    return rows.map(toGroupRecord)
  }

  getGroup(id: string): GroupRecordWire | null {
    const row = this.db
      .prepare(
        `SELECT id, name, project_brief, working_dir_device_id, working_dir_path, member_bot_refs_json, enabled_in_super, version, created_at, updated_at, last_message_preview, last_message_at
         FROM groups WHERE id = ? AND deleted_at IS NULL`,
      )
      .get(id) as unknown as GroupRow | undefined
    return row ? toGroupRecord(row) : null
  }

  createGroup(
    input: {
      id?: string
      name: string
      projectBrief?: string
      workingDir?: GroupWorkingDirWire | null
      memberBotRefs?: string[]
      enabledInSuper?: boolean
    },
    now: number,
  ): GroupRecordWire {
    const name = typeof input.name === 'string' ? input.name.trim().slice(0, 64) : ''
    if (!name) throw new GroupStoreError(400, 'bad_request', 'group name is required')
    const rawId = typeof input.id === 'string' ? input.id.trim() : ''
    if (rawId && !SAFE_GROUP_ID_PATTERN.test(rawId)) {
      throw new GroupStoreError(400, 'bad_request', 'invalid group id')
    }
    if (input.enabledInSuper !== undefined && typeof input.enabledInSuper !== 'boolean') {
      throw new GroupStoreError(400, 'bad_request', 'enabledInSuper must be a boolean')
    }
    const id = rawId || `grp_${randomUUID().replace(/-/g, '').slice(0, 16)}`
    const projectBrief = typeof input.projectBrief === 'string' ? input.projectBrief.slice(0, 32 * 1024) : ''
    const workingDir = normalizeWorkingDirInput(input.workingDir)
    const initialRefs = normalizeMemberRefsInput(input.memberBotRefs ?? [])
    const enabledInSuper = input.enabledInSuper ?? true
    if (initialRefs.length > 64) {
      throw new GroupStoreError(400, 'bad_request', 'group exceeds 64 members')
    }

    this.db.exec('BEGIN IMMEDIATE')
    try {
      const existing = this.db.prepare('SELECT id FROM groups WHERE id = ?').get(id)
      if (existing) {
        throw new GroupStoreError(409, 'already_exists', `group already exists: ${id}`)
      }
      this.assertBotRefsAvailableLocked(id, initialRefs)
      if (workingDir) this.assertDeviceActiveLocked(workingDir.deviceId)
      this.db
        .prepare(
          `INSERT INTO groups (id, name, project_brief, working_dir_device_id, working_dir_path, member_bot_refs_json, enabled_in_super, version, created_at, updated_at, deleted_at)
           VALUES (?, ?, ?, ?, ?, ?, ?, 1, ?, ?, NULL)`,
        )
        .run(
          id,
          name,
          projectBrief,
          workingDir?.deviceId ?? null,
          workingDir?.path ?? null,
          JSON.stringify(initialRefs),
          enabledInSuper ? 1 : 0,
          now,
          now,
        )
      const created = this.getGroup(id)!
      this.db.exec('COMMIT')
      return created
    } catch (error) {
      try {
        this.db.exec('ROLLBACK')
      } catch {}
      throw error
    }
  }

  updateGroup(
    id: string,
    patch: {
      name?: string
      projectBrief?: string
      workingDir?: GroupWorkingDirWire | null
      enabledInSuper?: boolean
    },
    now: number,
  ): GroupRecordWire {
    this.db.exec('BEGIN IMMEDIATE')
    try {
      const current = this.getGroup(id)
      if (!current) throw new GroupStoreError(404, 'not_found', `group not found: ${id}`)
      let nextName = current.name
      if (patch.name !== undefined) {
        if (typeof patch.name !== 'string') {
          throw new GroupStoreError(400, 'bad_request', 'group name must be a string')
        }
        const clean = patch.name.trim().slice(0, 64)
        if (!clean) throw new GroupStoreError(400, 'bad_request', 'group name must not be empty')
        nextName = clean
      }
      if (patch.projectBrief !== undefined && typeof patch.projectBrief !== 'string') {
        throw new GroupStoreError(400, 'bad_request', 'projectBrief must be a string')
      }
      if (patch.enabledInSuper !== undefined && typeof patch.enabledInSuper !== 'boolean') {
        throw new GroupStoreError(400, 'bad_request', 'enabledInSuper must be a boolean')
      }
      if (
        patch.workingDir !== undefined &&
        patch.workingDir !== null &&
        (typeof patch.workingDir !== 'object' || Array.isArray(patch.workingDir))
      ) {
        throw new GroupStoreError(400, 'bad_request', 'workingDir must be an object or null')
      }
      const nextBrief =
        patch.projectBrief !== undefined ? patch.projectBrief.slice(0, 32 * 1024) : current.projectBrief
      const nextWorkingDir =
        patch.workingDir !== undefined ? normalizeWorkingDirInput(patch.workingDir) : (current.workingDir ?? null)
      if (nextWorkingDir) this.assertDeviceActiveLocked(nextWorkingDir.deviceId)
      const nextEnabledInSuper =
        patch.enabledInSuper !== undefined ? patch.enabledInSuper : (current.enabledInSuper ?? true)
      const nextVersion = current.version + 1
      this.db
        .prepare(
          `UPDATE groups
           SET name = ?, project_brief = ?, working_dir_device_id = ?, working_dir_path = ?, enabled_in_super = ?, version = ?, updated_at = ?
           WHERE id = ? AND deleted_at IS NULL`,
        )
        .run(
          nextName,
          nextBrief,
          nextWorkingDir?.deviceId ?? null,
          nextWorkingDir?.path ?? null,
          nextEnabledInSuper ? 1 : 0,
          nextVersion,
          Math.max(now, current.updatedAt),
          id,
        )
      const updated = this.getGroup(id)!
      this.db.exec('COMMIT')
      return updated
    } catch (error) {
      try {
        this.db.exec('ROLLBACK')
      } catch {}
      throw error
    }
  }

  deleteGroup(id: string, now: number): boolean {
    this.db.exec('BEGIN IMMEDIATE')
    try {
      const current = this.getGroup(id)
      if (!current) {
        this.db.exec('COMMIT')
        return false
      }
      this.db
        .prepare(
          `UPDATE groups
           SET deleted_at = ?, member_bot_refs_json = '[]', version = version + 1, updated_at = ?
           WHERE id = ? AND deleted_at IS NULL`,
        )
        .run(now, Math.max(now, current.updatedAt), id)
      this.db.prepare('DELETE FROM group_replies WHERE group_id = ?').run(id)
      this.db.prepare('DELETE FROM group_messages WHERE group_id = ?').run(id)
      this.db.exec('COMMIT')
      return true
    } catch (error) {
      try {
        this.db.exec('ROLLBACK')
      } catch {}
      throw error
    }
  }

  inviteGroupMembers(groupId: string, rawRefs: string[], now: number): GroupRecordWire {
    const refs = normalizeMemberRefsInput(rawRefs)
    this.db.exec('BEGIN IMMEDIATE')
    try {
      const current = this.getGroup(groupId)
      if (!current) throw new GroupStoreError(404, 'not_found', `group not found: ${groupId}`)
      this.assertBotRefsAvailableLocked(groupId, refs)
      const merged = [...current.memberBotRefs]
      for (const ref of refs) {
        if (!merged.includes(ref)) merged.push(ref)
      }
      if (merged.length > 64) {
        throw new GroupStoreError(400, 'bad_request', 'group exceeds 64 members')
      }
      this.db
        .prepare(
          `UPDATE groups SET member_bot_refs_json = ?, version = version + 1, updated_at = ?
           WHERE id = ? AND deleted_at IS NULL`,
        )
        .run(JSON.stringify(merged), Math.max(now, current.updatedAt), groupId)
      const updated = this.getGroup(groupId)!
      this.db.exec('COMMIT')
      return updated
    } catch (error) {
      try {
        this.db.exec('ROLLBACK')
      } catch {}
      throw error
    }
  }

  kickGroupMember(groupId: string, botRef: string, now: number): GroupRecordWire {
    const cleanRef = botRef.trim()
    this.db.exec('BEGIN IMMEDIATE')
    try {
      const current = this.getGroup(groupId)
      if (!current) throw new GroupStoreError(404, 'not_found', `group not found: ${groupId}`)
      const next = current.memberBotRefs.filter((r) => r !== cleanRef)
      if (next.length !== current.memberBotRefs.length) {
        this.db
          .prepare(
            `UPDATE groups SET member_bot_refs_json = ?, version = version + 1, updated_at = ?
             WHERE id = ? AND deleted_at IS NULL`,
          )
          .run(JSON.stringify(next), Math.max(now, current.updatedAt), groupId)
      }
      const updated = this.getGroup(groupId)!
      this.db.exec('COMMIT')
      return updated
    } catch (error) {
      try {
        this.db.exec('ROLLBACK')
      } catch {}
      throw error
    }
  }

  listGroupMessages(
    groupId: string,
    limit = 40,
    beforeSeq?: number | null,
  ): { messages: GroupMessageWire[]; hasMore: boolean; nextBefore: number | null } {
    if (!this.getGroup(groupId)) {
      throw new GroupStoreError(404, 'not_found', `group not found: ${groupId}`)
    }
    const clampedLimit = Math.max(1, Math.min(100, Math.floor(limit)))
    const fetchLimit = clampedLimit + 1
    const rows =
      beforeSeq !== undefined && beforeSeq !== null
        ? (this.db
            .prepare(
              `SELECT id, group_id, seq, sender_device_id, text, images_json, attachments_json, target_bot_refs_json, is_broadcast, created_at
               FROM group_messages WHERE group_id = ? AND seq < ? ORDER BY seq DESC LIMIT ?`,
            )
            .all(groupId, beforeSeq, fetchLimit) as unknown as GroupMessageRow[])
        : (this.db
            .prepare(
              `SELECT id, group_id, seq, sender_device_id, text, images_json, attachments_json, target_bot_refs_json, is_broadcast, created_at
               FROM group_messages WHERE group_id = ? ORDER BY seq DESC LIMIT ?`,
            )
            .all(groupId, fetchLimit) as unknown as GroupMessageRow[])
    const hasMore = rows.length > clampedLimit
    const slice = hasMore ? rows.slice(0, clampedLimit) : rows
    const ordered = [...slice].reverse()
    const messageIds = ordered.map((m) => m.id)
    const repliesByMsg = new Map<string, GroupReplyWire[]>()
    if (messageIds.length > 0) {
      const placeholders = messageIds.map(() => '?').join(',')
      const replyRows = this.db
        .prepare(
          `SELECT message_id, group_id, bot_ref, bot_name, bot_avatar, device_id, session_id, run_id, status, text, cards_json, pending_question_json, error, updated_at, attempt, revision, stage
           FROM group_replies WHERE message_id IN (${placeholders}) ORDER BY bot_name ASC, bot_ref ASC`,
        )
        .all(...messageIds) as unknown as GroupReplyRow[]
      for (const rr of replyRows) {
        const list = repliesByMsg.get(rr.message_id) ?? []
        list.push(toGroupReply(rr))
        repliesByMsg.set(rr.message_id, list)
      }
    }
    const messages = ordered.map((row) => toGroupMessage(row, repliesByMsg.get(row.id) ?? []))
    const nextBefore = hasMore && messages.length > 0 ? messages[0]!.seq : null
    return { messages, hasMore, nextBefore }
  }

  createGroupMessage(
    groupId: string,
    input: {
      id?: string
      senderDeviceId: string
      text: string
      images?: unknown[]
      attachments?: unknown[]
      targetBotRefs: string[]
      isBroadcast: boolean
      initialReplies: Array<{
        botRef: string
        botName: string
        botAvatar?: string | null
        deviceId: string
        status: GroupReplyStatusWire
        error?: string | null
      }>
    },
    now: number,
  ): { message: GroupMessageWire; created: boolean } {
    const rawMsgId = typeof input.id === 'string' ? input.id.trim() : ''
    if (rawMsgId && !SAFE_GROUP_ID_PATTERN.test(rawMsgId)) {
      throw new GroupStoreError(400, 'bad_request', 'invalid message id')
    }
    const id = rawMsgId || `gmsg_${randomUUID().replace(/-/g, '').slice(0, 16)}`
    const seenInitialBotRefs = new Set<string>()
    for (const r of input.initialReplies) {
      if (
        !r ||
        typeof r !== 'object' ||
        typeof r.botRef !== 'string' ||
        typeof r.botName !== 'string' ||
        typeof r.deviceId !== 'string' ||
        !(GROUP_REPLY_STATUSES as readonly string[]).includes(r.status)
      ) {
        throw new GroupStoreError(400, 'bad_request', 'invalid initial reply entry')
      }
      if (seenInitialBotRefs.has(r.botRef)) {
        throw new GroupStoreError(400, 'bad_request', `duplicate initial reply botRef: ${r.botRef}`)
      }
      seenInitialBotRefs.add(r.botRef)
    }
    this.db.exec('BEGIN IMMEDIATE')
    try {
      if (!this.getGroup(groupId)) {
        throw new GroupStoreError(404, 'not_found', `group not found: ${groupId}`)
      }
      const rawAttachments = Array.isArray(input.attachments) ? input.attachments : []
      let attachments: GroupAttachmentMetaWire[] = []
      if (rawAttachments.length > 0) {
        try {
          attachments = rawAttachments.map((item) => parseGroupAttachmentMeta(item))
        } catch (err) {
          throw new GroupStoreError(400, 'bad_request', err instanceof Error ? err.message : 'invalid attachment metadata')
        }
      }
      const existingRow = this.db
        .prepare(
          `SELECT id, group_id, seq, sender_device_id, text, images_json, attachments_json, target_bot_refs_json, is_broadcast, created_at
           FROM group_messages WHERE id = ?`,
        )
        .get(id) as unknown as GroupMessageRow | undefined
      if (existingRow) {
        if (existingRow.group_id !== groupId) {
          throw new GroupStoreError(409, 'conflict', `message id already belongs to another group: ${id}`)
        }
        const replyRows = this.db
          .prepare(
            `SELECT message_id, group_id, bot_ref, bot_name, bot_avatar, device_id, session_id, run_id, status, text, cards_json, pending_question_json, error, updated_at, attempt, revision, stage
             FROM group_replies WHERE message_id = ? ORDER BY bot_name ASC, bot_ref ASC`,
          )
          .all(id) as unknown as GroupReplyRow[]
        this.db.exec('COMMIT')
        return { message: toGroupMessage(existingRow, replyRows.map(toGroupReply)), created: false }
      }
      const seqRow = this.db
        .prepare('SELECT COALESCE(MAX(seq), 0) + 1 AS next_seq FROM group_messages WHERE group_id = ?')
        .get(groupId) as { next_seq: number }
      const seq = seqRow.next_seq
      this.db
        .prepare(
          `INSERT INTO group_messages (id, group_id, seq, sender_device_id, text, images_json, attachments_json, target_bot_refs_json, is_broadcast, created_at)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        )
        .run(
          id,
          groupId,
          seq,
          input.senderDeviceId,
          input.text,
          JSON.stringify(input.images ?? []),
          JSON.stringify(attachments),
          JSON.stringify(input.targetBotRefs),
          input.isBroadcast ? 1 : 0,
          now,
        )
      const insertReply = this.db.prepare(
        `INSERT INTO group_replies (message_id, group_id, bot_ref, bot_name, bot_avatar, device_id, session_id, run_id, status, text, cards_json, pending_question_json, error, updated_at, attempt, revision, stage)
         VALUES (?, ?, ?, ?, ?, ?, NULL, NULL, ?, '', '[]', NULL, ?, ?, 1, 0, ?)`,
      )
      for (const r of input.initialReplies) {
        const initialStage = r.status === 'pending' ? 'contacting' : r.status === 'queued' ? 'queued' : null
        insertReply.run(
          id,
          groupId,
          r.botRef,
          r.botName,
          sanitizeReplyAvatar(r.botAvatar),
          r.deviceId,
          r.status,
          r.error ?? null,
          now,
          initialStage,
        )
      }
      const images = input.images ?? []
      const msgPreview =
        formatGroupPreviewSnippet(input.text) ||
        (images.length > 0 ? '[图片]' : attachments.length > 0 ? '[文件]' : '')
      if (msgPreview) {
        this.db
          .prepare(
            `UPDATE groups
             SET last_message_preview = ?, last_message_at = ?, updated_at = MAX(updated_at, ?)
             WHERE id = ? AND deleted_at IS NULL AND COALESCE(last_message_at, 0) <= ?`,
          )
          .run(msgPreview, now, now, groupId, now)
      }
      const msgRow = this.db
        .prepare(
          `SELECT id, group_id, seq, sender_device_id, text, images_json, attachments_json, target_bot_refs_json, is_broadcast, created_at
           FROM group_messages WHERE id = ?`,
        )
        .get(id) as unknown as GroupMessageRow
      const replyRows = this.db
        .prepare(
          `SELECT message_id, group_id, bot_ref, bot_name, bot_avatar, device_id, session_id, run_id, status, text, cards_json, pending_question_json, error, updated_at, attempt, revision, stage
           FROM group_replies WHERE message_id = ? ORDER BY bot_name ASC, bot_ref ASC`,
        )
        .all(id) as unknown as GroupReplyRow[]
      this.db.exec('COMMIT')
      return { message: toGroupMessage(msgRow, replyRows.map(toGroupReply)), created: true }
    } catch (error) {
      try {
        this.db.exec('ROLLBACK')
      } catch {}
      throw error
    }
  }

  upsertGroupReply(
    groupId: string,
    messageId: string,
    botRef: string,
    input: {
      botName: string
      botAvatar?: string | null
      deviceId: string
      sessionId?: string | null
      runId?: string | null
      status: GroupReplyStatusWire
      text: string
      cards?: unknown[]
      pendingQuestion?: unknown | null
      error?: string | null
      updatedAt?: number
      attempt?: number
      revision?: number
      stage?: string | null
    },
    now: number,
  ): { reply: GroupReplyWire; changed: boolean } {
    if (!(GROUP_REPLY_STATUSES as readonly string[]).includes(input.status)) {
      throw new GroupStoreError(400, 'bad_request', `invalid reply status: ${input.status}`)
    }
    this.db.exec('BEGIN IMMEDIATE')
    try {
      if (!this.getGroup(groupId)) {
        throw new GroupStoreError(404, 'not_found', `group not found: ${groupId}`)
      }
      const msg = this.db
        .prepare('SELECT id FROM group_messages WHERE id = ? AND group_id = ?')
        .get(messageId, groupId)
      if (!msg) {
        throw new GroupStoreError(404, 'not_found', `group message not found: ${messageId}`)
      }
      const existing = this.db
        .prepare(
          `SELECT message_id, group_id, bot_ref, bot_name, bot_avatar, device_id, session_id, run_id, status, text, cards_json, pending_question_json, error, updated_at, attempt, revision, stage
           FROM group_replies WHERE message_id = ? AND bot_ref = ?`,
        )
        .get(messageId, botRef) as unknown as GroupReplyRow | undefined
      const incomingTs =
        typeof input.updatedAt === 'number' && Number.isFinite(input.updatedAt) && input.updatedAt > 0
          ? Math.floor(input.updatedAt)
          : now
      const existingAttempt = existing?.attempt ?? 1
      const incomingAttempt =
        typeof input.attempt === 'number' && Number.isFinite(input.attempt) && input.attempt >= 1
          ? Math.floor(input.attempt)
          : existingAttempt
      const incomingRev =
        typeof input.revision === 'number' && Number.isFinite(input.revision) && input.revision >= 0
          ? Math.floor(input.revision)
          : 0

      if (existing) {
        if (incomingAttempt < existingAttempt) {
          this.db.exec('COMMIT')
          return { reply: toGroupReply(existing), changed: false }
        }
        if (incomingAttempt === existingAttempt) {
          const terminalSupersedesNonTerminal = isTerminalStatus(input.status) && !isTerminalStatus(existing.status)
          if (isTerminalStatus(existing.status) && !isTerminalStatus(input.status)) {
            this.db.exec('COMMIT')
            return { reply: toGroupReply(existing), changed: false }
          }
          if (!terminalSupersedesNonTerminal && incomingRev > 0 && incomingRev < existing.revision) {
            this.db.exec('COMMIT')
            return { reply: toGroupReply(existing), changed: false }
          }
          if (
            !terminalSupersedesNonTerminal &&
            incomingRev === 0 &&
            existing.updated_at > incomingTs
          ) {
            this.db.exec('COMMIT')
            return { reply: toGroupReply(existing), changed: false }
          }
        }
      }
      const nextTs = existing && existing.updated_at >= incomingTs ? existing.updated_at + 1 : incomingTs
      const nextRev =
        existing && existingAttempt === incomingAttempt
          ? Math.max(existing.revision, incomingRev) + 1
          : Math.max(1, incomingRev)
      const nextStage =
        typeof input.stage === 'string' && input.stage.trim() !== '' ? input.stage.trim().slice(0, 32) : null
      this.db
        .prepare(
          `INSERT INTO group_replies (message_id, group_id, bot_ref, bot_name, bot_avatar, device_id, session_id, run_id, status, text, cards_json, pending_question_json, error, updated_at, attempt, revision, stage)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
           ON CONFLICT(message_id, bot_ref) DO UPDATE SET
             bot_name = excluded.bot_name,
             bot_avatar = excluded.bot_avatar,
             device_id = excluded.device_id,
             session_id = excluded.session_id,
             run_id = excluded.run_id,
             status = excluded.status,
             text = excluded.text,
             cards_json = excluded.cards_json,
             pending_question_json = excluded.pending_question_json,
             error = excluded.error,
             updated_at = excluded.updated_at,
             attempt = excluded.attempt,
             revision = excluded.revision,
             stage = excluded.stage`,
        )
        .run(
          messageId,
          groupId,
          botRef,
          input.botName,
          sanitizeReplyAvatar(input.botAvatar),
          input.deviceId,
          input.sessionId ?? null,
          input.runId ?? null,
          input.status,
          input.text,
          JSON.stringify(input.cards ?? []),
          input.pendingQuestion === undefined || input.pendingQuestion === null
            ? null
            : JSON.stringify(input.pendingQuestion),
          input.error ?? null,
          nextTs,
          incomingAttempt,
          nextRev,
          nextStage,
        )
      const replySnippet = formatGroupPreviewSnippet(
        input.text.trim() ? `${input.botName}: ${input.text}` : '',
      )
      if (replySnippet) {
        this.db
          .prepare(
            `UPDATE groups
             SET last_message_preview = ?, last_message_at = ?, updated_at = MAX(updated_at, ?)
             WHERE id = ? AND deleted_at IS NULL AND COALESCE(last_message_at, 0) <= ?`,
          )
          .run(replySnippet, nextTs, nextTs, groupId, nextTs)
      }
      const saved = this.db
        .prepare(
          `SELECT message_id, group_id, bot_ref, bot_name, bot_avatar, device_id, session_id, run_id, status, text, cards_json, pending_question_json, error, updated_at, attempt, revision, stage
           FROM group_replies WHERE message_id = ? AND bot_ref = ?`,
        )
        .get(messageId, botRef) as unknown as GroupReplyRow
      this.db.exec('COMMIT')
      return { reply: toGroupReply(saved), changed: true }
    } catch (error) {
      try {
        this.db.exec('ROLLBACK')
      } catch {}
      throw error
    }
  }

  private assertDeviceActiveLocked(deviceId: string): void {
    const dev = this.db
      .prepare('SELECT id, revoked FROM devices WHERE id = ?')
      .get(deviceId) as { id: string; revoked: number } | undefined
    if (!dev || dev.revoked !== 0) {
      throw new GroupStoreError(400, 'bad_request', `unknown or revoked device: ${deviceId}`)
    }
  }

  private assertBotRefsAvailableLocked(targetGroupId: string, refs: string[]): void {
    if (refs.length === 0) return
    const activeGroups = this.db
      .prepare('SELECT id, name, member_bot_refs_json FROM groups WHERE deleted_at IS NULL AND id != ?')
      .all(targetGroupId) as Array<{ id: string; name: string; member_bot_refs_json: string }>
    const ownerByRef = new Map<string, string>()
    for (const grp of activeGroups) {
      const members = safeParseStringArray(grp.member_bot_refs_json)
      for (const m of members) ownerByRef.set(m, grp.name)
    }
    const activeDevices = new Set(
      (
        this.db
          .prepare('SELECT id FROM devices WHERE revoked = 0')
          .all() as Array<{ id: string }>
      ).map((d) => d.id),
    )
    for (const ref of refs) {
      if (isHomeBotRef(ref)) {
        throw new GroupStoreError(400, 'bad_request', `default home bot cannot join a group: ${ref}`)
      }
      if (ref.startsWith('bot:')) {
        const parts = ref.split(':')
        const devId = parts[1]
        if (devId && devId !== 'local' && !activeDevices.has(devId)) {
          throw new GroupStoreError(400, 'bad_request', `bot ${ref} belongs to an unknown or revoked device`)
        }
      }
      const existingGroup = ownerByRef.get(ref)
      if (existingGroup) {
        throw new GroupStoreError(409, 'conflict', `bot ${ref} already belongs to group "${existingGroup}"`)
      }
    }
  }
}

export interface SuperSnapshotRecord {
  epoch: number
  revision: number
  hostDeviceId: string
  updatedAt: number
  sha256: string
  payloadGzip: Buffer
}

interface DeviceRow {
  id: string
  name: string
  platform: string
  install_id: string
  token_hash: string
  created_at: number
  last_seen: number
  revoked: number
}

function toDevice(row: DeviceRow): DeviceRecord {
  return {
    id: row.id,
    name: row.name,
    platform: row.platform,
    installId: row.install_id,
    tokenHash: row.token_hash,
    createdAt: row.created_at,
    lastSeen: row.last_seen,
    revoked: row.revoked !== 0,
  }
}

interface GroupRow {
  id: string
  name: string
  project_brief: string
  working_dir_device_id: string | null
  working_dir_path: string | null
  member_bot_refs_json: string
  enabled_in_super: number
  version: number
  created_at: number
  updated_at: number
  last_message_preview: string | null
  last_message_at: number | null
}

interface GroupMessageRow {
  id: string
  group_id: string
  seq: number
  sender_device_id: string
  text: string
  images_json: string
  attachments_json?: string
  target_bot_refs_json: string
  is_broadcast: number
  created_at: number
}

interface GroupReplyRow {
  message_id: string
  group_id: string
  bot_ref: string
  bot_name: string
  bot_avatar: string | null
  device_id: string
  session_id: string | null
  run_id: string | null
  status: string
  text: string
  cards_json: string
  pending_question_json: string | null
  error: string | null
  updated_at: number
  attempt: number
  revision: number
  stage: string | null
}

function sanitizeReplyAvatar(raw: string | null | undefined): string | null {
  if (typeof raw !== 'string') return null
  const clean = raw.trim()
  if (!clean || clean.length > 512 || clean.startsWith('data:')) return null
  return clean
}

function isHomeBotRef(botRef: string): boolean {
  const lower = botRef.trim().toLowerCase()
  return lower === 'home' || lower.endsWith(':home')
}

function isTerminalStatus(status: string): boolean {
  return status === 'done' || status === 'error' || status === 'aborted' || status === 'offline'
}

function normalizeWorkingDirInput(input?: GroupWorkingDirWire | null): GroupWorkingDirWire | null {
  if (!input) return null
  const deviceId = typeof input.deviceId === 'string' ? input.deviceId.trim() : ''
  const dirPath = typeof input.path === 'string' ? input.path.trim() : ''
  if (!deviceId || !dirPath) return null
  return { deviceId, path: dirPath.slice(0, 4096) }
}

function normalizeMemberRefsInput(refs: string[]): string[] {
  const seen = new Set<string>()
  const out: string[] = []
  for (const raw of refs) {
    if (typeof raw !== 'string') continue
    const clean = raw.trim()
    if (!clean || clean.length > 256 || seen.has(clean)) continue
    seen.add(clean)
    out.push(clean)
  }
  return out
}

function safeParseStringArray(raw: string): string[] {
  try {
    const parsed = JSON.parse(raw)
    return Array.isArray(parsed) ? parsed.filter((x): x is string => typeof x === 'string') : []
  } catch {
    return []
  }
}

function safeParseJsonArray(raw: string): unknown[] {
  try {
    const parsed = JSON.parse(raw)
    return Array.isArray(parsed) ? parsed : []
  } catch {
    return []
  }
}

function safeParseNullableJson(raw: string | null): unknown | null {
  if (!raw) return null
  try {
    return JSON.parse(raw)
  } catch {
    return null
  }
}

function formatGroupPreviewSnippet(raw: string): string {
  const clean = raw.replace(/\s+/g, ' ').trim()
  if (!clean) return ''
  return clean.length <= 120 ? clean : `${clean.slice(0, 119).trimEnd()}…`
}

function toGroupRecord(row: GroupRow): GroupRecordWire {
  const out: GroupRecordWire = {
    id: row.id,
    name: row.name,
    projectBrief: row.project_brief,
    workingDir:
      row.working_dir_device_id && row.working_dir_path
        ? { deviceId: row.working_dir_device_id, path: row.working_dir_path }
        : null,
    memberBotRefs: safeParseStringArray(row.member_bot_refs_json),
    enabledInSuper: row.enabled_in_super !== 0,
    version: row.version,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  }
  if (typeof row.last_message_preview === 'string' && row.last_message_preview.trim() !== '') {
    out.lastMessagePreview = row.last_message_preview
  }
  if (typeof row.last_message_at === 'number' && Number.isFinite(row.last_message_at) && row.last_message_at > 0) {
    out.lastMessageAt = row.last_message_at
  }
  return out
}

function toGroupReply(row: GroupReplyRow): GroupReplyWire {
  const reply: GroupReplyWire = {
    messageId: row.message_id,
    groupId: row.group_id,
    botRef: row.bot_ref,
    botName: row.bot_name,
    botAvatar: row.bot_avatar,
    deviceId: row.device_id,
    sessionId: row.session_id,
    runId: row.run_id,
    status: row.status as GroupReplyStatusWire,
    text: row.text,
    cards: safeParseJsonArray(row.cards_json),
    pendingQuestion: safeParseNullableJson(row.pending_question_json),
    error: row.error,
    updatedAt: row.updated_at,
    attempt: row.attempt ?? 1,
    revision: row.revision ?? 0,
    stage: row.stage ?? null,
  }
  return reply
}

function toGroupMessage(row: GroupMessageRow, replies: GroupReplyWire[]): GroupMessageWire {
  const attachments = safeParseJsonArray(row.attachments_json ?? '[]') as GroupAttachmentMetaWire[]
  const targetBotRefs = safeParseStringArray(row.target_bot_refs_json)
  const indexByRef = new Map<string, number>()
  targetBotRefs.forEach((ref, idx) => {
    if (!indexByRef.has(ref)) indexByRef.set(ref, idx)
  })
  const orderedReplies =
    replies.length <= 1
      ? replies
      : [...replies].sort((a, b) => {
          const ia = indexByRef.get(a.botRef) ?? Number.MAX_SAFE_INTEGER
          const ib = indexByRef.get(b.botRef) ?? Number.MAX_SAFE_INTEGER
          if (ia !== ib) return ia - ib
          return a.botRef.localeCompare(b.botRef)
        })
  return {
    id: row.id,
    groupId: row.group_id,
    seq: row.seq,
    senderDeviceId: row.sender_device_id,
    text: row.text,
    images: safeParseJsonArray(row.images_json),
    attachments,
    targetBotRefs,
    isBroadcast: row.is_broadcast !== 0,
    createdAt: row.created_at,
    replies: orderedReplies,
  }
}
