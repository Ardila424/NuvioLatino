package com.nuvio.tv.core.diagnostics

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Holds a lazy JSON snapshot provider published by `StreamScreenViewModel` when
 * diagnostics are enabled. The last published provider is kept after leaving
 * the stream screen so the user can open Settings and share the capture over LAN.
 */
@Singleton
class DiagnosticsSnapshotHolder @Inject constructor() {

    @Volatile
    private var snapshotProvider: (() -> String)? = null

    fun publish(provider: () -> String) {
        snapshotProvider = provider
    }

    fun get(): String? = runCatching { snapshotProvider?.invoke() }.getOrNull()

    fun clear() {
        snapshotProvider = null
    }
}
