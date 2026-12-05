package net.nover.android.data

import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import net.nover.android.core.api.NoverJson
import net.nover.android.core.history.HISTORY_MAX
import net.nover.android.core.history.HistoryEntry
import net.nover.android.core.history.plusNewest
import java.io.File
import java.io.IOException

/**
 * The connection history, in a private file on this device (not backed
 * up, never sent anywhere). Call from the main thread; files are written on
 * [io].
 */
class ConnectionHistory(context: Context, private val scope: CoroutineScope, private val io: CoroutineDispatcher) {
    private val file = File(context.noBackupFilesDir, "connection_history.json")
    private val serializer = ListSerializer(HistoryEntry.serializer())
    private val writeLock = Mutex()

    private val _entries = MutableStateFlow<List<HistoryEntry>>(emptyList())

    /** Newest first. */
    val entries: StateFlow<List<HistoryEntry>> = _entries.asStateFlow()

    /** Cleared before the file was read: what the file holds is discarded. */
    private var clearedWhileLoading = false

    private val load: Job = scope.launch {
        val loaded = withContext(io) { read() }
        // Entries recorded while loading come first.
        if (!clearedWhileLoading) _entries.value = (_entries.value + loaded).take(HISTORY_MAX)
    }

    fun add(entry: HistoryEntry) {
        _entries.value = _entries.value.plusNewest(entry)
        persist()
    }

    fun clear() {
        if (!load.isCompleted) clearedWhileLoading = true
        _entries.value = emptyList()
        persist()
    }

    private fun persist() {
        scope.launch(io) {
            // Never write before the file was read, or older entries would be lost.
            load.join()
            writeLock.withLock {
                val snapshot = _entries.value
                try {
                    if (snapshot.isEmpty()) {
                        file.delete()
                    } else {
                        val tmp = File(file.parentFile, file.name + ".tmp")
                        tmp.writeText(NoverJson.encodeToString(serializer, snapshot))
                        if (!tmp.renameTo(file)) tmp.delete()
                    }
                } catch (_: IOException) {
                    // The history is a convenience; losing a write is acceptable.
                }
            }
        }
    }

    private fun read(): List<HistoryEntry> = try {
        if (file.isFile) NoverJson.decodeFromString(serializer, file.readText()) else emptyList()
    } catch (_: IOException) {
        emptyList()
    } catch (_: SerializationException) {
        emptyList()
    } catch (_: IllegalArgumentException) {
        emptyList()
    }
}
