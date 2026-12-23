package com.example.database

import android.content.Context
import android.util.Log
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.withTransaction
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.util.EnumMap
import java.util.UUID

// --- ROOM ENTITIES FOR ATOMIC CAUSAL LINEAGE & TOMBSTONES (SCHEMA V10) ---

@Entity(tableName = "sync_metadata")
data class SyncMetadataEntity(
    @PrimaryKey val id: Int = 1,
    val deviceId: String,
    val localOpSeq: Long = 0L,
    val legacyPrefsMigrated: Boolean = false
)

@Entity(
    tableName = "entity_revisions",
    primaryKeys = ["entityType", "syncUuid"],
    indices = [
        Index(value = ["syncUuid"]),
        Index(value = ["originSourceId"])
    ]
)
data class EntityRevisionEntity(
    val entityType: String,
    val syncUuid: String,
    val rev: Long,
    val writerDeviceId: String,
    val writerOpSeq: Long,
    val currentToken: String,
    val ancestorTokensJson: String = "[]",
    val historyTruncated: Boolean = false,
    val contentHash: String,
    val updatedAtMillis: Long,
    val localModOpSeq: Long,
    val originSourceId: String? = null,
    val linkedAliasesJson: String = "{}"
)

@Entity(
    tableName = "sync_tombstones",
    primaryKeys = ["entityType", "syncUuid"],
    indices = [
        Index(value = ["syncUuid"]),
        Index(value = ["originSourceId"]),
        Index(value = ["naturalSignatureHash"])
    ]
)
data class SyncTombstoneEntity(
    val entityType: String,
    val syncUuid: String,
    val naturalSignatureHash: String? = null,
    val deletedRev: Long,
    val deletedByDeviceId: String,
    val deletedWriterOpSeq: Long,
    val deleteToken: String,
    val ancestorTokensJson: String = "[]",
    val historyTruncated: Boolean = false,
    val originSourceId: String? = null,
    val linkedAliasesJson: String = "{}",
    val dismissedCandidateKeysJson: String = "[]",
    val deletedAtMillis: Long,
    val deleteOpSeq: Long
)

@Dao
interface SyncMetadataDao {
    @Query("SELECT * FROM sync_metadata WHERE id = 1 LIMIT 1")
    suspend fun getMetadata(): SyncMetadataEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMetadata(metadata: SyncMetadataEntity)

    @Query("UPDATE sync_metadata SET localOpSeq = :newOpSeq WHERE id = 1")
    suspend fun updateLocalOpSeq(newOpSeq: Long)

    @Query("UPDATE sync_metadata SET legacyPrefsMigrated = :migrated WHERE id = 1")
    suspend fun updateLegacyPrefsMigrated(migrated: Boolean)

    @Query("SELECT * FROM entity_revisions")
    suspend fun getAllRevisions(): List<EntityRevisionEntity>

    @Query("SELECT * FROM entity_revisions WHERE entityType = :entityType")
    suspend fun getRevisionsByType(entityType: String): List<EntityRevisionEntity>

    @Query("SELECT * FROM entity_revisions WHERE entityType = :entityType AND syncUuid = :syncUuid LIMIT 1")
    suspend fun getRevision(entityType: String, syncUuid: String): EntityRevisionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRevision(revision: EntityRevisionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRevisions(revisions: List<EntityRevisionEntity>)

    @Query("DELETE FROM entity_revisions WHERE entityType = :entityType AND syncUuid = :syncUuid")
    suspend fun deleteRevision(entityType: String, syncUuid: String)

    @Query("DELETE FROM entity_revisions")
    suspend fun deleteAllRevisions()

    @Query("SELECT * FROM sync_tombstones")
    suspend fun getAllTombstones(): List<SyncTombstoneEntity>

    @Query("SELECT * FROM sync_tombstones WHERE entityType = :entityType")
    suspend fun getTombstonesByType(entityType: String): List<SyncTombstoneEntity>

    @Query("SELECT * FROM sync_tombstones WHERE entityType = :entityType AND syncUuid = :syncUuid LIMIT 1")
    suspend fun getTombstone(entityType: String, syncUuid: String): SyncTombstoneEntity?

    @Query("SELECT * FROM sync_tombstones WHERE syncUuid = :syncUuid")
    suspend fun getTombstonesByUuidAnyType(syncUuid: String): List<SyncTombstoneEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTombstone(tombstone: SyncTombstoneEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTombstones(tombstones: List<SyncTombstoneEntity>)

    @Query("DELETE FROM sync_tombstones WHERE entityType = :entityType AND syncUuid = :syncUuid")
    suspend fun deleteTombstone(entityType: String, syncUuid: String)

    @Query("DELETE FROM sync_tombstones")
    suspend fun deleteAllTombstones()
}

// --- LINKED IDENTITY ALIASES & RECURRENCE RULE LIFECYCLE SERIALIZATION ---

enum class RecurrenceRuleStatus {
    ACTIVE,
    PAUSED,
    DELETED;

    companion object {
        fun fromStored(raw: String?): RecurrenceRuleStatus {
            return when (raw?.trim()?.uppercase()) {
                "PAUSED" -> PAUSED
                "DELETED" -> DELETED
                else -> ACTIVE
            }
        }
    }
}

data class LinkedAliasesPayload(
    val syncUuids: Set<String> = emptySet(),
    val originSourceIds: Set<String> = emptySet(),
    val acknowledgedLegacyHashes: Map<String, String> = emptyMap(),
    val onlyThisRecurrenceOverride: Boolean = false,
    val recurrenceRuleState: String? = null,
    val recurrenceResumeMinDateMillis: Long? = null
) {
    val effectiveRecurrenceRuleState: RecurrenceRuleStatus
        get() = RecurrenceRuleStatus.fromStored(recurrenceRuleState)

    fun isEmpty(): Boolean =
        syncUuids.isEmpty() &&
            originSourceIds.isEmpty() &&
            acknowledgedLegacyHashes.isEmpty() &&
            !onlyThisRecurrenceOverride &&
            effectiveRecurrenceRuleState == RecurrenceRuleStatus.ACTIVE &&
            recurrenceResumeMinDateMillis == null

    fun mergeWith(
        other: LinkedAliasesPayload,
        excludePrimaryUuid: String? = null,
        overrideOnlyThisRecurrence: Boolean? = null,
        overrideRecurrenceRuleState: String? = null,
        overrideRecurrenceResumeMinDateMillis: Long? = null,
        useOverrideRecurrenceFields: Boolean = false
    ): LinkedAliasesPayload {
        val mergedUuids = (syncUuids + other.syncUuids)
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != excludePrimaryUuid }
            .toSortedSet()
        val mergedOrigins = (originSourceIds + other.originSourceIds)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSortedSet()
        val mergedAck = LinkedHashMap<String, String>().apply {
            putAll(acknowledgedLegacyHashes)
            putAll(other.acknowledgedLegacyHashes)
        }
        val resolvedRuleState = if (useOverrideRecurrenceFields) {
            overrideRecurrenceRuleState?.takeIf { it.isNotBlank() && it != "ACTIVE" }
        } else {
            recurrenceRuleState?.takeIf { it.isNotBlank() && it != "ACTIVE" }
                ?: other.recurrenceRuleState?.takeIf { it.isNotBlank() && it != "ACTIVE" }
        }
        val resolvedResumeMin = if (useOverrideRecurrenceFields) {
            overrideRecurrenceResumeMinDateMillis?.takeIf { it > 0L }
        } else {
            when {
                resolvedRuleState == "PAUSED" || resolvedRuleState == "DELETED" -> null
                recurrenceResumeMinDateMillis != null && other.recurrenceResumeMinDateMillis != null ->
                    maxOf(recurrenceResumeMinDateMillis, other.recurrenceResumeMinDateMillis)
                else -> recurrenceResumeMinDateMillis ?: other.recurrenceResumeMinDateMillis
            }?.takeIf { it > 0L }
        }
        return LinkedAliasesPayload(
            syncUuids = mergedUuids,
            originSourceIds = mergedOrigins,
            acknowledgedLegacyHashes = mergedAck,
            onlyThisRecurrenceOverride = overrideOnlyThisRecurrence
                ?: (onlyThisRecurrenceOverride || other.onlyThisRecurrenceOverride),
            recurrenceRuleState = resolvedRuleState,
            recurrenceResumeMinDateMillis = if (resolvedRuleState == "PAUSED" || resolvedRuleState == "DELETED") null else resolvedResumeMin
        )
    }

    fun toJsonString(): String {
        if (isEmpty()) return "{}"
        val obj = JSONObject()
        if (syncUuids.isNotEmpty()) {
            val arr = JSONArray()
            syncUuids.sorted().forEach { arr.put(it) }
            obj.put("syncUuids", arr)
        }
        if (originSourceIds.isNotEmpty()) {
            val arr = JSONArray()
            originSourceIds.sorted().forEach { arr.put(it) }
            obj.put("originSourceIds", arr)
        }
        if (acknowledgedLegacyHashes.isNotEmpty()) {
            val mapObj = JSONObject()
            acknowledgedLegacyHashes.toSortedMap().forEach { (k, v) -> mapObj.put(k, v) }
            obj.put("acknowledgedLegacyHashes", mapObj)
        }
        if (onlyThisRecurrenceOverride) {
            obj.put("onlyThisRecurrenceOverride", true)
        }
        val state = effectiveRecurrenceRuleState
        if (state != RecurrenceRuleStatus.ACTIVE) {
            obj.put("recurrenceRuleState", state.name)
        }
        if (state == RecurrenceRuleStatus.ACTIVE && recurrenceResumeMinDateMillis != null && recurrenceResumeMinDateMillis > 0L) {
            obj.put("recurrenceResumeMinDateMillis", recurrenceResumeMinDateMillis)
        }
        return obj.toString()
    }

    companion object {
        fun fromJsonString(raw: String?): LinkedAliasesPayload {
            val clean = raw?.trim() ?: return LinkedAliasesPayload()
            if (clean.isEmpty() || clean == "{}" || clean == "[]") return LinkedAliasesPayload()
            return try {
                if (clean.startsWith("[")) {
                    val arr = JSONArray(clean)
                    val uuids = mutableSetOf<String>()
                    for (i in 0 until arr.length()) {
                        val v = arr.optString(i).trim()
                        if (v.isNotEmpty()) uuids.add(v)
                    }
                    LinkedAliasesPayload(syncUuids = uuids)
                } else {
                    val obj = JSONObject(clean)
                    val uuids = mutableSetOf<String>()
                    obj.optJSONArray("syncUuids")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val v = arr.optString(i).trim()
                            if (v.isNotEmpty()) uuids.add(v)
                        }
                    }
                    val origins = mutableSetOf<String>()
                    obj.optJSONArray("originSourceIds")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val v = arr.optString(i).trim()
                            if (v.isNotEmpty()) origins.add(v)
                        }
                    }
                    val ack = mutableMapOf<String, String>()
                    obj.optJSONObject("acknowledgedLegacyHashes")?.let { ackObj ->
                        val keys = ackObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val v = ackObj.optString(k).trim()
                            if (k.isNotBlank() && v.isNotEmpty()) {
                                ack[k] = v
                            }
                        }
                    }
                    val onlyThisOverride = obj.optBoolean("onlyThisRecurrenceOverride", false)
                    val rawState = obj.optString("recurrenceRuleState", "").trim().uppercase().takeIf {
                        it == "PAUSED" || it == "DELETED"
                    }
                    val resumeMin = if (obj.has("recurrenceResumeMinDateMillis") && !obj.isNull("recurrenceResumeMinDateMillis")) {
                        obj.optLong("recurrenceResumeMinDateMillis", 0L).takeIf { it > 0L }
                    } else null
                    LinkedAliasesPayload(
                        syncUuids = uuids,
                        originSourceIds = origins,
                        acknowledgedLegacyHashes = ack,
                        onlyThisRecurrenceOverride = onlyThisOverride,
                        recurrenceRuleState = rawState,
                        recurrenceResumeMinDateMillis = if (rawState == null) resumeMin else null
                    )
                }
            } catch (_: Exception) {
                LinkedAliasesPayload()
            }
        }
    }
}

// --- STRICT CAUSAL LINEAGE ENGINE ---

sealed class CausalComparisonOutcome {
    data object IdempotentSameRevision : CausalComparisonOutcome()
    data object IdempotentSameContent : CausalComparisonOutcome()
    data object IdenticalContentAdvanceMetadata : CausalComparisonOutcome()
    data object RemoteStrictlyNewer : CausalComparisonOutcome()
    data object LocalStrictlyNewer : CausalComparisonOutcome()
    data class Conflict(val conflictType: BackupConflictType) : CausalComparisonOutcome()
}

object CausalLineageEngine {
    const val MAX_ANCESTOR_TOKENS = 32

    fun formatToken(rev: Long, writerDeviceId: String, writerOpSeq: Long): String {
        return "$rev:${writerDeviceId.trim()}:$writerOpSeq"
    }

    /**
     * Parses strict ancestors and enforces irreflexivity: [currentOrDeleteToken] is NEVER allowed
     * inside its own ancestor list.
     */
    fun parseStrictAncestors(json: String?, currentOrDeleteToken: String? = null): List<String> {
        val clean = json?.trim() ?: return emptyList()
        if (clean.isEmpty() || clean == "[]") return emptyList()
        return try {
            val arr = JSONArray(clean)
            val list = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val token = arr.optString(i).trim()
                if (token.isNotEmpty() && token != currentOrDeleteToken) {
                    list.add(token)
                }
            }
            list.distinct()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Encodes strict ancestors excluding [newToken], retaining at most the most recent 32 tokens.
     * Returns (ancestorTokensJson, evictedAny).
     */
    fun encodeStrictAncestors(
        candidateAncestors: List<String>,
        newToken: String
    ): Pair<String, Boolean> {
        val strict = candidateAncestors
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != newToken }
            .distinct()
        val evicted = strict.size > MAX_ANCESTOR_TOKENS
        val window = if (evicted) strict.takeLast(MAX_ANCESTOR_TOKENS) else strict
        val arr = JSONArray()
        window.forEach { arr.put(it) }
        return arr.toString() to evicted
    }

    fun parseStringList(json: String?): Set<String> {
        val clean = json?.trim() ?: return emptySet()
        if (clean.isEmpty() || clean == "[]") return emptySet()
        return try {
            val arr = JSONArray(clean)
            buildSet {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim()
                    if (v.isNotEmpty()) add(v)
                }
            }
        } catch (_: Exception) {
            emptySet()
        }
    }

    fun encodeStringSet(items: Set<String>): String {
        if (items.isEmpty()) return "[]"
        val arr = JSONArray()
        items.sorted().forEach { arr.put(it) }
        return arr.toString()
    }

    /**
     * Treats tokens as indivisible opaque strings ("rev:writerDeviceId:writerOpSeq").
     * Never uses wall-clock timestamps or raw numeric rev/opSeq comparisons to pick a winner.
     */
    fun compareRevisions(
        localRev: EntityRevisionEntity,
        localContentHash: String,
        remoteRev: EntityRevisionEntity,
        remoteContentHash: String
    ): CausalComparisonOutcome {
        val tL = localRev.currentToken.trim()
        val tR = remoteRev.currentToken.trim()
        val aL = parseStrictAncestors(localRev.ancestorTokensJson, tL)
        val aR = parseStrictAncestors(remoteRev.ancestorTokensJson, tR)

        if (tL == tR) {
            return if (localContentHash == remoteContentHash) {
                CausalComparisonOutcome.IdempotentSameRevision
            } else {
                CausalComparisonOutcome.Conflict(BackupConflictType.CONCURRENT_MODIFICATION)
            }
        }

        if (localContentHash == remoteContentHash) {
            return if (tL in aR && tR !in aL) {
                CausalComparisonOutcome.IdenticalContentAdvanceMetadata
            } else {
                CausalComparisonOutcome.IdempotentSameContent
            }
        }

        if (tL in aR && tR !in aL) {
            return CausalComparisonOutcome.RemoteStrictlyNewer
        }
        if (tR in aL && tL !in aR) {
            return CausalComparisonOutcome.LocalStrictlyNewer
        }

        return if (localRev.historyTruncated || remoteRev.historyTruncated) {
            CausalComparisonOutcome.Conflict(BackupConflictType.ANCESTRY_UNPROVEN_OR_TRUNCATED)
        } else {
            CausalComparisonOutcome.Conflict(BackupConflictType.CONCURRENT_MODIFICATION)
        }
    }
}

// --- TYPED FK RESOLUTION TABLE (ZERO CROSS-ENTITY LEAKAGE) ---

class TypedIdentityResolutionTable {
    private val canonicalUuidByType =
        EnumMap<SyncEntityType, MutableMap<String, String>>(SyncEntityType::class.java)
    private val localRowIdByType =
        EnumMap<SyncEntityType, MutableMap<String, Long>>(SyncEntityType::class.java)

    fun registerCanonicalLocalId(
        entityType: SyncEntityType,
        canonicalSyncUuid: String,
        localRowId: Long
    ) {
        if (canonicalSyncUuid.isBlank()) return
        canonicalUuidByType.getOrPut(entityType) { mutableMapOf() }
            .putIfAbsent(canonicalSyncUuid, canonicalSyncUuid)
        if (localRowId > 0L) {
            localRowIdByType.getOrPut(entityType) { mutableMapOf() }[canonicalSyncUuid] = localRowId
        }
    }

    fun registerAliasResolution(
        entityType: SyncEntityType,
        incomingSyncUuid: String,
        canonicalLocalSyncUuid: String,
        localRowId: Long? = null
    ) {
        if (incomingSyncUuid.isBlank() || canonicalLocalSyncUuid.isBlank()) return
        canonicalUuidByType.getOrPut(entityType) { mutableMapOf() }[incomingSyncUuid] = canonicalLocalSyncUuid
        canonicalUuidByType.getOrPut(entityType) { mutableMapOf() }
            .putIfAbsent(canonicalLocalSyncUuid, canonicalLocalSyncUuid)
        if (localRowId != null && localRowId > 0L) {
            localRowIdByType.getOrPut(entityType) { mutableMapOf() }[canonicalLocalSyncUuid] = localRowId
        }
    }

    fun removeCanonicalLocalId(entityType: SyncEntityType, canonicalSyncUuid: String) {
        localRowIdByType[entityType]?.remove(canonicalSyncUuid)
    }

    fun resolveCanonicalUuid(entityType: SyncEntityType, incomingSyncUuid: String): String {
        if (incomingSyncUuid.isBlank()) return incomingSyncUuid
        return canonicalUuidByType[entityType]?.get(incomingSyncUuid) ?: incomingSyncUuid
    }

    fun resolveCanonicalUuidOrNull(entityType: SyncEntityType, incomingSyncUuid: String?): String? {
        if (incomingSyncUuid.isNullOrBlank()) return null
        return resolveCanonicalUuid(entityType, incomingSyncUuid)
    }

    fun resolveLocalRowId(entityType: SyncEntityType, incomingOrCanonicalUuid: String?): Long? {
        if (incomingOrCanonicalUuid.isNullOrBlank()) return null
        val canonical = resolveCanonicalUuid(entityType, incomingOrCanonicalUuid)
        return localRowIdByType[entityType]?.get(canonical)
    }
}

// --- MERGE CONFLICT & TWO-PHASE PLAN MODELS ---

enum class BackupConflictType {
    CONCURRENT_MODIFICATION,
    ANCESTRY_UNPROVEN_OR_TRUNCATED,
    UNVERIFIED_LEGACY_REVISION,
    AMBIGUOUS_LEGACY_MATCH,
    DELETE_VS_EDIT_CONFLICT,
    DELETED_LOCALLY_VS_PRESENT_IN_BACKUP,
    REMOTE_DELETION_CONFIRMATION
}

sealed class ConflictResolutionChoice {
    data object KeepLocal : ConflictResolutionChoice()
    data object ApplyBackup : ConflictResolutionChoice()
    data class LinkToExisting(
        val targetLocalSyncUuid: String,
        val applyBackupFields: Boolean = false
    ) : ConflictResolutionChoice()
    data object ImportAsSeparate : ConflictResolutionChoice()
}

data class ExistingCandidateOption(
    val localSyncUuid: String,
    val localRowId: Long,
    val summaryTitle: String,
    val summaryDetails: String
)

data class BackupMergeConflict(
    val conflictId: String,
    val entityType: SyncEntityType,
    val conflictType: BackupConflictType,
    val localSyncUuid: String?,
    val incomingSyncUuid: String,
    val resolvedViaAlias: Boolean = false,
    val title: String,
    val localSummary: String,
    val backupSummary: String,
    val reasonDescription: String,
    val candidateOptions: List<ExistingCandidateOption> = emptyList()
) {
    val supportsKeepOrApply: Boolean
        get() = conflictType != BackupConflictType.AMBIGUOUS_LEGACY_MATCH

    val supportsLegacyLinkOrSeparate: Boolean
        get() = conflictType == BackupConflictType.AMBIGUOUS_LEGACY_MATCH
}

class ConcurrentLocalModificationException(message: String) : IllegalStateException(message)

data class BackupMergePlan(
    val planId: String = UUID.randomUUID().toString(),
    val sourceFormat: BackupFormat,
    val sourceSchemaVersion: Int,
    val hasCausalMetadata: Boolean,
    val conflicts: List<BackupMergeConflict>,
    val autoInsertCount: Int,
    val autoUpdateCount: Int,
    val noOpCount: Int,
    internal val internalSession: Any
)

// --- CAS (COMPARE-AND-SWAP) & SAFE UPDATE CONTRACT MODELS (LOTE 0.3.2) ---

sealed class ExpectedRevisionToken {
    data class Exact(val token: String) : ExpectedRevisionToken() {
        init {
            require(token.isNotBlank()) { "ExpectedRevisionToken.Exact não pode conter token vazio." }
        }
    }
    data object LegacyUnrevised : ExpectedRevisionToken()
}

data class VersionedEntity<out T>(
    val data: T,
    val token: ExpectedRevisionToken
)

sealed class UpdateResult<out T> {
    data class Success<T>(val data: T, val newToken: String) : UpdateResult<T>()

    data class ConcurrencyConflict(
        val entityId: Long,
        val syncUuid: String,
        val expectedToken: ExpectedRevisionToken,
        val actualToken: String?
    ) : UpdateResult<Nothing>()

    data class ValidationError(
        val field: String,
        val reason: String
    ) : UpdateResult<Nothing>()

    data class EntityNotFound(
        val entityId: Long
    ) : UpdateResult<Nothing>()
}

// --- ATOMIC TRANSACTIONAL REVISION TRACKER & LEGACY XML MIGRATOR ---


class SyncRevisionTracker(private val db: AppDatabase) {
    private val syncDao = db.syncMetadataDao()

    /**
     * Must be invoked inside `db.withTransaction`. Returns current metadata, initializing if absent.
     */
    suspend fun ensureMetadataInTransaction(): SyncMetadataEntity {
        val existing = syncDao.getMetadata()
        if (existing != null && existing.deviceId.isNotBlank()) return existing
        val created = SyncMetadataEntity(
            id = 1,
            deviceId = existing?.deviceId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
            localOpSeq = existing?.localOpSeq ?: 0L,
            legacyPrefsMigrated = existing?.legacyPrefsMigrated ?: false
        )
        syncDao.upsertMetadata(created)
        return created
    }

    /**
     * Atomically allocates the next monotonic localOpSeq inside the active Room transaction.
     */
    suspend fun allocateNextOpSeqInTransaction(): Pair<String, Long> {
        val meta = ensureMetadataInTransaction()
        val nextSeq = meta.localOpSeq + 1L
        syncDao.updateLocalOpSeq(nextSeq)
        return meta.deviceId to nextSeq
    }

    /**
     * Records a brand-new or seed creation inside the active Room transaction.
     */
    suspend fun recordCreationInTransaction(
        entityType: SyncEntityType,
        syncUuid: String,
        contentHash: String,
        originSourceId: String? = null,
        fixedInitialWriterAndToken: Pair<String, Pair<Long, String>>? = null
    ) {
        if (syncUuid.isBlank()) return
        val (deviceId, allocatedSeq) = allocateNextOpSeqInTransaction()
        val now = System.currentTimeMillis()
        val (writerId, opSeqAndToken) = fixedInitialWriterAndToken ?: (
            deviceId to (allocatedSeq to CausalLineageEngine.formatToken(1L, deviceId, allocatedSeq))
        )
        val (writerOpSeq, currentToken) = opSeqAndToken
        syncDao.deleteTombstone(entityType.name, syncUuid)
        syncDao.upsertRevision(
            EntityRevisionEntity(
                entityType = entityType.name,
                syncUuid = syncUuid,
                rev = 1L,
                writerDeviceId = writerId,
                writerOpSeq = writerOpSeq,
                currentToken = currentToken,
                ancestorTokensJson = "[]",
                historyTruncated = false,
                contentHash = contentHash,
                updatedAtMillis = now,
                localModOpSeq = allocatedSeq,
                originSourceId = originSourceId,
                linkedAliasesJson = "{}"
            )
        )
    }

    /**
     * Records a local update inside the active Room transaction, appending the strict previous token
     * to `ancestorTokensJson` and never placing `newToken` in its own ancestors.
     */
    suspend fun recordUpdateInTransaction(
        entityType: SyncEntityType,
        syncUuid: String,
        newContentHash: String,
        forceEvenIfSameHash: Boolean = false
    ) {
        if (syncUuid.isBlank()) return
        val existingRev = syncDao.getRevision(entityType.name, syncUuid)
        if (existingRev == null) {
            recordCreationInTransaction(entityType, syncUuid, newContentHash)
            return
        }
        if (!forceEvenIfSameHash && existingRev.contentHash == newContentHash) {
            return
        }
        val (deviceId, allocatedSeq) = allocateNextOpSeqInTransaction()
        val nextRev = existingRev.rev + 1L
        val nextToken = CausalLineageEngine.formatToken(nextRev, deviceId, allocatedSeq)
        val prevStrictAncestors = CausalLineageEngine.parseStrictAncestors(
            existingRev.ancestorTokensJson,
            existingRev.currentToken
        )
        val candidateAncestors = prevStrictAncestors + existingRev.currentToken
        val (encodedAncestors, evicted) = CausalLineageEngine.encodeStrictAncestors(
            candidateAncestors = candidateAncestors,
            newToken = nextToken
        )
        syncDao.deleteTombstone(entityType.name, syncUuid)
        syncDao.upsertRevision(
            existingRev.copy(
                rev = nextRev,
                writerDeviceId = deviceId,
                writerOpSeq = allocatedSeq,
                currentToken = nextToken,
                ancestorTokensJson = encodedAncestors,
                historyTruncated = existingRev.historyTruncated || evicted,
                contentHash = newContentHash,
                updatedAtMillis = System.currentTimeMillis(),
                localModOpSeq = allocatedSeq
            )
        )
    }

    /**
     * Records an explicit deletion inside the active Room transaction, preserving originSourceId
     * and linkedAliasesJson on the tombstone so deleted aliases cannot resurrect.
     */
    suspend fun recordDeletionInTransaction(
        entityType: SyncEntityType,
        syncUuid: String,
        naturalSignatureHash: String? = null
    ) {
        if (syncUuid.isBlank()) return
        val existingRev = syncDao.getRevision(entityType.name, syncUuid)
        val existingTomb = syncDao.getTombstone(entityType.name, syncUuid)
        val (deviceId, allocatedSeq) = allocateNextOpSeqInTransaction()

        val deletedRev = (existingRev?.rev ?: existingTomb?.deletedRev ?: 0L) + 1L
        val deleteToken = CausalLineageEngine.formatToken(deletedRev, deviceId, allocatedSeq)
        val candidateAncestors = buildList {
            if (existingRev != null) {
                addAll(
                    CausalLineageEngine.parseStrictAncestors(
                        existingRev.ancestorTokensJson,
                        existingRev.currentToken
                    )
                )
                if (existingRev.currentToken.isNotBlank()) {
                    add(existingRev.currentToken)
                }
            } else if (existingTomb != null) {
                addAll(
                    CausalLineageEngine.parseStrictAncestors(
                        existingTomb.ancestorTokensJson,
                        existingTomb.deleteToken
                    )
                )
                if (existingTomb.deleteToken.isNotBlank()) {
                    add(existingTomb.deleteToken)
                }
            }
        }
        val (encodedAncestors, evicted) = CausalLineageEngine.encodeStrictAncestors(
            candidateAncestors = candidateAncestors,
            newToken = deleteToken
        )

        syncDao.deleteRevision(entityType.name, syncUuid)
        syncDao.upsertTombstone(
            SyncTombstoneEntity(
                entityType = entityType.name,
                syncUuid = syncUuid,
                naturalSignatureHash = naturalSignatureHash ?: existingTomb?.naturalSignatureHash,
                deletedRev = deletedRev,
                deletedByDeviceId = deviceId,
                deletedWriterOpSeq = allocatedSeq,
                deleteToken = deleteToken,
                ancestorTokensJson = encodedAncestors,
                historyTruncated = (existingRev?.historyTruncated == true) ||
                    (existingTomb?.historyTruncated == true) ||
                    evicted,
                originSourceId = existingRev?.originSourceId ?: existingTomb?.originSourceId,
                linkedAliasesJson = existingRev?.linkedAliasesJson ?: existingTomb?.linkedAliasesJson ?: "{}",
                dismissedCandidateKeysJson = existingTomb?.dismissedCandidateKeysJson ?: "[]",
                deletedAtMillis = System.currentTimeMillis(),
                deleteOpSeq = allocatedSeq
            )
        )
    }

    /**
     * Ensures every active entity currently stored in Room has a baseline row in `entity_revisions`
     * (covering installations migrated from v5-v9 or rows inserted directly via DAOs in legacy tests).
     */
    suspend fun ensureBaselineRevisionsInTransaction() {
        val meta = ensureMetadataInTransaction()
        val existingRevisions = syncDao.getAllRevisions()
            .associateBy { "${it.entityType}:${it.syncUuid}" }

        val categories = db.categoryDao().getAllCategories().first()
        val catById = categories.associateBy { it.id }
        val cards = db.creditCardDao().getAllCreditCards().first()
        val cardById = cards.associateBy { it.id }
        val pms = db.paymentMethodDao().getAllPaymentMethods().first()
        val expenses = db.expenseDao().getAllExpenses().first()
        val expById = expenses.associateBy { it.id }
        val splits = db.expenseSplitDao().getAllSplitParticipants().first()
        val incomes = db.incomeDao().getAllIncomes().first()
        val incById = incomes.associateBy { it.id }
        val budgets = db.budgetDao().getAllBudgets().first()
        val goals = db.financialGoalDao().getAllGoals().first()
        val goalById = goals.associateBy { it.id }
        val contributions = db.goalContributionDao().getAllContributions().first()
        val reminders = db.reminderDao().getAllReminders().first()

        var seqCursor = meta.localOpSeq
        val toInsert = mutableListOf<EntityRevisionEntity>()
        val now = System.currentTimeMillis()

        fun addIfMissing(
            type: SyncEntityType,
            syncUuid: String,
            contentHash: String,
            isSeedCatalog: Boolean = false
        ) {
            if (syncUuid.isBlank()) return
            val key = "${type.name}:$syncUuid"
            if (existingRevisions.containsKey(key)) return
            val (writerId, writerSeq, token) = if (isSeedCatalog) {
                Triple("seed", 0L, "1:seed:0")
            } else {
                seqCursor += 1L
                Triple(meta.deviceId, seqCursor, CausalLineageEngine.formatToken(1L, meta.deviceId, seqCursor))
            }
            toInsert.add(
                EntityRevisionEntity(
                    entityType = type.name,
                    syncUuid = syncUuid,
                    rev = 1L,
                    writerDeviceId = writerId,
                    writerOpSeq = writerSeq,
                    currentToken = token,
                    ancestorTokensJson = "[]",
                    historyTruncated = false,
                    contentHash = contentHash,
                    updatedAtMillis = now,
                    localModOpSeq = if (isSeedCatalog) seqCursor else writerSeq,
                    originSourceId = null,
                    linkedAliasesJson = "{}"
                )
            )
        }

        for (cat in categories) {
            val parentRef = cat.parentId?.let { catById[it]?.syncUuid }
            val expectedSeed = CanonicalEntityHasher.seedSyncUuid("cat:${cat.type}:${cat.name}")
            addIfMissing(
                SyncEntityType.CATEGORY,
                cat.syncUuid,
                CanonicalEntityHasher.hashCategory(cat, parentRef),
                isSeedCatalog = cat.syncUuid == expectedSeed
            )
        }
        for (card in cards) {
            val expectedSeed = CanonicalEntityHasher.seedSyncUuid("card:${card.name}")
            addIfMissing(
                SyncEntityType.CREDIT_CARD,
                card.syncUuid,
                CanonicalEntityHasher.hashCreditCard(card),
                isSeedCatalog = card.syncUuid == expectedSeed
            )
        }
        for (pm in pms) {
            val expectedSeed = CanonicalEntityHasher.seedSyncUuid("pm:${pm.code}")
            addIfMissing(
                SyncEntityType.PAYMENT_METHOD,
                pm.syncUuid,
                CanonicalEntityHasher.hashPaymentMethod(pm),
                isSeedCatalog = pm.syncUuid == expectedSeed
            )
        }
        for (exp in expenses) {
            val catRef = catById[exp.categoryId]?.let { c ->
                if (CanonicalEntityHasher.isAuthoritativeSyncUuid(c.syncUuid)) c.syncUuid
                else "cat:${c.type.lowercase()}:${c.name.lowercase()}"
            }
            val cardRef = exp.creditCardId?.let { cid ->
                cardById[cid]?.let { k ->
                    if (CanonicalEntityHasher.isAuthoritativeSyncUuid(k.syncUuid)) k.syncUuid
                    else k.name.lowercase()
                }
            } ?: exp.creditCardName?.lowercase()
            val masterRef = exp.masterExpenseId?.takeIf { it != exp.id }?.let { expById[it]?.syncUuid }
            val origRecRef = exp.originalRecurringExpenseId?.takeIf { it != exp.id }?.let { expById[it]?.syncUuid }
            addIfMissing(
                SyncEntityType.EXPENSE,
                exp.syncUuid,
                CanonicalEntityHasher.hashExpense(exp, catRef, cardRef, masterRef, origRecRef)
            )
        }
        for (sp in splits) {
            val expUuid = expById[sp.expenseId]?.syncUuid ?: continue
            addIfMissing(
                SyncEntityType.EXPENSE_SPLIT_PARTICIPANT,
                sp.syncUuid,
                CanonicalEntityHasher.hashSplitParticipant(sp, expUuid)
            )
        }
        for (inc in incomes) {
            val catRef = inc.categoryId?.let { catById[it]?.syncUuid }
            val origRecRef = inc.originalRecurringIncomeId?.takeIf { it != inc.id }?.let { incById[it]?.syncUuid }
            addIfMissing(
                SyncEntityType.INCOME,
                inc.syncUuid,
                CanonicalEntityHasher.hashIncome(inc, catRef, origRecRef)
            )
        }
        for (b in budgets) {
            val catRef = b.categoryId?.let { catById[it]?.syncUuid }
            addIfMissing(
                SyncEntityType.BUDGET,
                b.syncUuid,
                CanonicalEntityHasher.hashBudget(b, catRef)
            )
        }
        for (g in goals) {
            addIfMissing(
                SyncEntityType.FINANCIAL_GOAL,
                g.syncUuid,
                CanonicalEntityHasher.hashFinancialGoal(g)
            )
        }
        for (gc in contributions) {
            val goalUuid = goalById[gc.goalId]?.syncUuid ?: continue
            addIfMissing(
                SyncEntityType.GOAL_CONTRIBUTION,
                gc.syncUuid,
                CanonicalEntityHasher.hashGoalContribution(gc, goalUuid)
            )
        }
        for (rem in reminders) {
            val expUuid = expById[rem.expenseId]?.syncUuid ?: continue
            addIfMissing(
                SyncEntityType.EXPENSE_REMINDER,
                expUuid,
                CanonicalEntityHasher.hashReminder(rem, expUuid)
            )
        }

        if (toInsert.isNotEmpty()) {
            if (seqCursor > meta.localOpSeq) {
                syncDao.updateLocalOpSeq(seqCursor)
            }
            syncDao.upsertRevisions(toInsert)
        }
    }
}

object LegacySyncPrefsMigrator {
    private const val TAG = "LegacySyncPrefsMigrator"
    const val LEGACY_PREFS_NAME = "deleted_sync_items"

    /**
     * Atomically migrates any tombstones stored in `deleted_sync_items.xml` into Room's
     * `sync_tombstones` table once, ignoring UUIDs that are currently active in Room, and clears
     * the XML file ONLY after the Room transaction commits.
     */
    suspend fun migrateIfNeeded(context: Context, db: AppDatabase) {
        try {
            val syncDao = db.syncMetadataDao()
            val currentMeta = syncDao.getMetadata()
            if (currentMeta?.legacyPrefsMigrated == true) return

            val prefs = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
            val allEntries = prefs.all

            db.withTransaction {
                val tracker = SyncRevisionTracker(db)
                val meta = tracker.ensureMetadataInTransaction()
                if (meta.legacyPrefsMigrated) return@withTransaction

                val extracted = extractLegacyTombstoneCandidates(allEntries)
                if (extracted.isNotEmpty()) {
                    val activeByType = collectActiveUuidsByType(db)
                    val allActiveFlat = activeByType.values.flatten().toSet()
                    var seqCursor = meta.localOpSeq
                    val now = System.currentTimeMillis()
                    val tombstonesToInsert = mutableListOf<SyncTombstoneEntity>()

                    for ((explicitType, rawUuid) in extracted) {
                        val uuid = rawUuid.trim()
                        if (uuid.isEmpty()) continue
                        if (explicitType != null) {
                            if (activeByType[explicitType]?.contains(uuid) == true) continue
                            if (syncDao.getTombstone(explicitType.name, uuid) != null) continue
                            seqCursor += 1L
                            val delToken = CausalLineageEngine.formatToken(1L, meta.deviceId, seqCursor)
                            tombstonesToInsert.add(
                                SyncTombstoneEntity(
                                    entityType = explicitType.name,
                                    syncUuid = uuid,
                                    naturalSignatureHash = null,
                                    deletedRev = 1L,
                                    deletedByDeviceId = meta.deviceId,
                                    deletedWriterOpSeq = seqCursor,
                                    deleteToken = delToken,
                                    ancestorTokensJson = "[]",
                                    historyTruncated = false,
                                    originSourceId = null,
                                    linkedAliasesJson = "{}",
                                    dismissedCandidateKeysJson = "[]",
                                    deletedAtMillis = now,
                                    deleteOpSeq = seqCursor
                                )
                            )
                        } else {
                            // Untyped legacy UUID: ignore if alive in ANY active financial table
                            if (allActiveFlat.contains(uuid)) continue
                            // Record across primary user-deletable ledger types so resurrection is blocked
                            val targetTypes = listOf(
                                SyncEntityType.EXPENSE,
                                SyncEntityType.INCOME,
                                SyncEntityType.FINANCIAL_GOAL,
                                SyncEntityType.GOAL_CONTRIBUTION,
                                SyncEntityType.EXPENSE_SPLIT_PARTICIPANT,
                                SyncEntityType.BUDGET,
                                SyncEntityType.CREDIT_CARD,
                                SyncEntityType.CATEGORY
                            )
                            for (tType in targetTypes) {
                                if (syncDao.getTombstone(tType.name, uuid) != null) continue
                                seqCursor += 1L
                                val delToken = CausalLineageEngine.formatToken(1L, meta.deviceId, seqCursor)
                                tombstonesToInsert.add(
                                    SyncTombstoneEntity(
                                        entityType = tType.name,
                                        syncUuid = uuid,
                                        naturalSignatureHash = null,
                                        deletedRev = 1L,
                                        deletedByDeviceId = meta.deviceId,
                                        deletedWriterOpSeq = seqCursor,
                                        deleteToken = delToken,
                                        ancestorTokensJson = "[]",
                                        historyTruncated = false,
                                        originSourceId = null,
                                        linkedAliasesJson = "{}",
                                        dismissedCandidateKeysJson = "[]",
                                        deletedAtMillis = now,
                                        deleteOpSeq = seqCursor
                                    )
                                )
                            }
                        }
                    }

                    if (tombstonesToInsert.isNotEmpty()) {
                        syncDao.updateLocalOpSeq(seqCursor)
                        syncDao.upsertTombstones(tombstonesToInsert)
                    }
                }

                syncDao.updateLegacyPrefsMigrated(true)
            }

            // Clear legacy XML ONLY after Room transaction has durably committed
            if (allEntries.isNotEmpty()) {
                prefs.edit().clear().apply()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed migrating legacy deleted_sync_items prefs", e)
        }
    }

    private suspend fun collectActiveUuidsByType(db: AppDatabase): Map<SyncEntityType, Set<String>> {
        val expList = db.expenseDao().getAllExpenses().first()
        val expById = expList.associateBy { it.id }
        return mapOf(
            SyncEntityType.CATEGORY to db.categoryDao().getAllCategories().first().map { it.syncUuid }.toSet(),
            SyncEntityType.CREDIT_CARD to db.creditCardDao().getAllCreditCards().first().map { it.syncUuid }.toSet(),
            SyncEntityType.PAYMENT_METHOD to db.paymentMethodDao().getAllPaymentMethods().first().map { it.syncUuid }.toSet(),
            SyncEntityType.EXPENSE to expList.map { it.syncUuid }.toSet(),
            SyncEntityType.EXPENSE_SPLIT_PARTICIPANT to db.expenseSplitDao().getAllSplitParticipants().first().map { it.syncUuid }.toSet(),
            SyncEntityType.INCOME to db.incomeDao().getAllIncomes().first().map { it.syncUuid }.toSet(),
            SyncEntityType.BUDGET to db.budgetDao().getAllBudgets().first().map { it.syncUuid }.toSet(),
            SyncEntityType.FINANCIAL_GOAL to db.financialGoalDao().getAllGoals().first().map { it.syncUuid }.toSet(),
            SyncEntityType.GOAL_CONTRIBUTION to db.goalContributionDao().getAllContributions().first().map { it.syncUuid }.toSet(),
            SyncEntityType.EXPENSE_REMINDER to db.reminderDao().getAllReminders().first().mapNotNull { expById[it.expenseId]?.syncUuid }.toSet()
        )
    }

    internal fun extractLegacyTombstoneCandidates(allEntries: Map<String, Any?>): List<Pair<SyncEntityType?, String>> {
        val results = mutableListOf<Pair<SyncEntityType?, String>>()

        fun parseToken(raw: String) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return
            val colonIdx = trimmed.indexOf(':')
            if (colonIdx > 0) {
                val prefix = trimmed.substring(0, colonIdx)
                val rest = trimmed.substring(colonIdx + 1).trim()
                val mappedType = parseLegacyTypePrefix(prefix)
                if (mappedType != null && rest.isNotEmpty()) {
                    results.add(mappedType to rest)
                    return
                }
            }
            results.add(null to trimmed)
        }

        for ((key, value) in allEntries) {
            when (value) {
                is Set<*> -> {
                    val keyType = parseLegacyTypePrefix(key)
                    for (elem in value) {
                        val s = (elem as? String)?.trim().orEmpty()
                        if (s.isNotEmpty()) {
                            if (keyType != null && !s.contains(':')) {
                                results.add(keyType to s)
                            } else {
                                parseToken(s)
                            }
                        }
                    }
                }
                is Boolean -> {
                    if (value) parseToken(key)
                }
                is Long, is Int -> {
                    parseToken(key)
                }
                is String -> {
                    val vTrim = value.trim()
                    if (vTrim.startsWith("[")) {
                        try {
                            val arr = JSONArray(vTrim)
                            val keyType = parseLegacyTypePrefix(key)
                            for (i in 0 until arr.length()) {
                                val item = arr.optString(i).trim()
                                if (item.isNotEmpty()) {
                                    if (keyType != null && !item.contains(':')) {
                                        results.add(keyType to item)
                                    } else {
                                        parseToken(item)
                                    }
                                }
                            }
                        } catch (_: Exception) {
                            parseToken(key)
                        }
                    } else {
                        val mappedType = parseLegacyTypePrefix(value)
                        if (mappedType != null) {
                            results.add(mappedType to key.trim())
                        } else {
                            parseToken(key)
                        }
                    }
                }
            }
        }
        return results.distinct()
    }

    private fun parseLegacyTypePrefix(raw: String): SyncEntityType? {
        SyncEntityType.fromNameOrNull(raw)?.let { return it }
        return when (raw.trim().lowercase()) {
            "expenses", "expense", "deleted_expenses", "exp" -> SyncEntityType.EXPENSE
            "incomes", "income", "deleted_incomes", "inc" -> SyncEntityType.INCOME
            "categories", "category", "deleted_categories", "cat" -> SyncEntityType.CATEGORY
            "credit_cards", "creditcards", "card", "cards", "deleted_cards" -> SyncEntityType.CREDIT_CARD
            "budgets", "budget", "deleted_budgets" -> SyncEntityType.BUDGET
            "financial_goals", "goals", "goal", "deleted_goals" -> SyncEntityType.FINANCIAL_GOAL
            "goal_contributions", "contributions", "contribution", "gc" -> SyncEntityType.GOAL_CONTRIBUTION
            "expense_split_participants", "splits", "split", "sp" -> SyncEntityType.EXPENSE_SPLIT_PARTICIPANT
            "payment_methods", "paymentmethods", "pm" -> SyncEntityType.PAYMENT_METHOD
            "reminders", "expense_reminders", "reminder" -> SyncEntityType.EXPENSE_REMINDER
            else -> null
        }
    }
}
