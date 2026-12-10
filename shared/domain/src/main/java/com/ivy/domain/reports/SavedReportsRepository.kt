package com.ivy.domain.reports

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.ivy.data.datastore.IvyDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the user's saved Reports filters, in the order they were saved.
 * They live in the app's DataStore, so they aren't part of backups.
 */
@Singleton
class SavedReportsRepository @Inject constructor(
    private val dataStore: IvyDataStore,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val listSerializer = ListSerializer(SavedReport.serializer())

    val savedReports: Flow<List<SavedReport>> = dataStore.data.map { it.readReports() }

    suspend fun findById(id: SavedReportId): SavedReport? =
        savedReports.first().firstOrNull { it.id == id }

    /** Adds the report, or replaces the one with the same id and keeps its place in the list. */
    suspend fun save(report: SavedReport) {
        dataStore.edit { prefs ->
            val reports = prefs.readReports()
            val index = reports.indexOfFirst { it.id == report.id }
            val updated = if (index >= 0) {
                reports.toMutableList().apply { set(index, report) }
            } else {
                reports + report
            }
            prefs[SAVED_REPORTS] = json.encodeToString(listSerializer, updated)
        }
    }

    suspend fun delete(id: SavedReportId) {
        dataStore.edit { prefs ->
            prefs[SAVED_REPORTS] = json.encodeToString(
                listSerializer,
                prefs.readReports().filter { it.id != id }
            )
        }
    }

    /**
     * Decodes each report on its own, so one that can't be read (e.g. written by a newer
     * version of the app) is skipped instead of hiding all the others.
     */
    private fun Preferences.readReports(): List<SavedReport> {
        val raw = this[SAVED_REPORTS] ?: return emptyList()
        val array = runCatching { json.parseToJsonElement(raw).jsonArray }
            .getOrElse {
                Timber.e(it, "Couldn't read the saved reports")
                JsonArray(emptyList())
            }
        return array.mapNotNull { element ->
            runCatching { json.decodeFromJsonElement(SavedReport.serializer(), element) }
                .onFailure { Timber.e(it, "Skipping a saved report that couldn't be read") }
                .getOrNull()
        }
    }

    companion object {
        private val SAVED_REPORTS = stringPreferencesKey("saved_reports")
    }
}
