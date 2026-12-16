package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.diagnosticsSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "diagnostics_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

@Singleton
class DiagnosticsSettingsDataStore @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val dataStore = context.diagnosticsSettingsDataStore
    private val latinoDiagnosticsEnabledKey = booleanPreferencesKey("latino_diagnostics_enabled")

    val latinoDiagnosticsEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[latinoDiagnosticsEnabledKey] ?: false
    }

    suspend fun isLatinoDiagnosticsEnabled(): Boolean = latinoDiagnosticsEnabled.first()

    suspend fun setLatinoDiagnosticsEnabled(value: Boolean) {
        dataStore.edit { prefs ->
            prefs[latinoDiagnosticsEnabledKey] = value
        }
    }
}
