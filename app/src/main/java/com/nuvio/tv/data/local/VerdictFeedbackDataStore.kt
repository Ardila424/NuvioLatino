package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.nuvio.tv.domain.model.Stream
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

private val Context.verdictFeedbackDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "verdict_feedback",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

@Serializable
data class VerdictFeedbackEntry(
    val nameHash: String,
    val releaseName: String,
    val verdict: String,
    val userSays: String,
    val provenance: String,
    val ts: Long
)

@Singleton
class VerdictFeedbackDataStore @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val dataStore = context.verdictFeedbackDataStore
    private val entriesKey = stringPreferencesKey("entries_json")
    private val writeMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun record(
        stream: Stream,
        verdict: String,
        userSays: String,
        provenance: String,
        tsMs: Long = System.currentTimeMillis()
    ) {
        val releaseName = extractReleaseName(stream)
        val entry = VerdictFeedbackEntry(
            nameHash = sha256Prefix(releaseName),
            releaseName = releaseName,
            verdict = verdict.take(80),
            userSays = userSays.take(80),
            provenance = provenance.take(80),
            ts = tsMs
        )
        writeMutex.withLock {
            dataStore.edit { prefs ->
                val existing = parseEntries(prefs[entriesKey])
                val updated = (existing + entry).takeLast(MAX_ENTRIES)
                prefs[entriesKey] = json.encodeToString(updated)
            }
        }
    }

    suspend fun recent(limit: Int = 50): List<VerdictFeedbackEntry> {
        val raw = dataStore.data.first()[entriesKey]
        val entries = parseEntries(raw)
        return if (entries.size <= limit) entries else entries.takeLast(limit)
    }

    private fun parseEntries(raw: String?): List<VerdictFeedbackEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<VerdictFeedbackEntry>>(raw)
        }.getOrDefault(emptyList())
    }

    companion object {
        const val MAX_ENTRIES = 200

        internal fun extractReleaseName(stream: Stream): String =
            (stream.behaviorHints?.filename
                ?: stream.clientResolve?.filename
                ?: stream.clientResolve?.torrentName
                ?: stream.title
                ?: stream.name
                ?: "")
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim()
                .take(200)

        internal fun sha256Prefix(value: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
                .take(12)
    }
}
