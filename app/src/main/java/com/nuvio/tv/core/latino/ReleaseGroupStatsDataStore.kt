package com.nuvio.tv.core.latino

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ReleaseGroupStatsDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) : ReleaseGroupStatsStore {

    @Serializable
    internal data class StoredGroup(
        val latino: Int = 0,
        val noLatino: Int = 0,
        val keys: List<String> = emptyList(),
        val lastUsedMs: Long = 0L
    )

    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    private var loadedProfileId: Int? = null
    private val memory = LinkedHashMap<String, StoredGroup>()
    private var flushJob: Job? = null

    private fun store(profileId: Int) = factory.get(profileId, FEATURE)

    override suspend fun snapshot(): Map<String, ReleaseGroupLatinoStats.GroupStat> = lock.withLock {
        val profileId = profileManager.activeProfileId.value
        ensureLoadedLocked(profileId)
        memory.mapValues { (_, group) ->
            ReleaseGroupLatinoStats.GroupStat(latino = group.latino, noLatino = group.noLatino)
        }
    }

    override fun record(group: String, cacheKey: String, hasLatino: Boolean) {
        val cleanGroup = group.trim().lowercase().replace(" ", "")
        if (cleanGroup.isEmpty() || cacheKey.isBlank()) return
        val profileId = profileManager.activeProfileId.value
        scope.launch {
            lock.withLock {
                ensureLoadedLocked(profileId)
                val existing = memory[cleanGroup]
                if (existing != null && cacheKey in existing.keys) {
                    return@withLock
                }
                val now = System.currentTimeMillis()
                val updatedKeys = ((existing?.keys.orEmpty()) + cacheKey).takeLast(MAX_KEYS_PER_GROUP)
                val updated = StoredGroup(
                    latino = (existing?.latino ?: 0) + if (hasLatino) 1 else 0,
                    noLatino = (existing?.noLatino ?: 0) + if (hasLatino) 0 else 1,
                    keys = updatedKeys,
                    lastUsedMs = now
                )
                memory[cleanGroup] = updated
                evictLruLocked()
                scheduleFlushLocked(profileId)
            }
        }
    }

    private suspend fun ensureLoadedLocked(profileId: Int) {
        if (loadedProfileId == profileId) return
        val raw = runCatching { store(profileId).data.first()[STATS_KEY] }.getOrNull()
        memory.clear()
        if (!raw.isNullOrBlank()) {
            runCatching {
                json.decodeFromString<Map<String, StoredGroup>>(raw)
            }.getOrNull()?.let { decoded ->
                memory.putAll(decoded)
            }
        }
        loadedProfileId = profileId
    }

    private fun evictLruLocked() {
        if (memory.size <= MAX_GROUPS) return
        val overflow = memory.size - MAX_GROUPS
        memory.entries
            .sortedBy { it.value.lastUsedMs }
            .take(overflow)
            .map { it.key }
            .forEach { memory.remove(it) }
    }

    private fun scheduleFlushLocked(profileId: Int) {
        flushJob?.cancel()
        flushJob = scope.launch {
            delay(FLUSH_DEBOUNCE_MS)
            val serialized = lock.withLock {
                if (loadedProfileId != profileId) return@launch
                json.encodeToString(memory.toMap())
            }
            runCatching {
                store(profileId).edit { prefs ->
                    prefs[STATS_KEY] = serialized
                }
            }
        }
    }

    private companion object {
        const val FEATURE = "release_group_latino_stats"
        const val MAX_GROUPS = 500
        const val MAX_KEYS_PER_GROUP = 50
        const val FLUSH_DEBOUNCE_MS = 1_500L
        val STATS_KEY = stringPreferencesKey("stats_json")
    }
}
