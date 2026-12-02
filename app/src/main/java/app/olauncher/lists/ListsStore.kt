package app.olauncher.lists

import android.content.Context
import app.olauncher.data.store.Backup
import java.io.File

/**
 * Durable store of the Lists feature state in `filesDir/lists.json`, written
 * atomically through [Backup.writeFileAtomically] and included in backups
 * ([Backup.EXPORTED_FILES]). All reads and updates of every instance guard on
 * one shared lock, so concurrent writers cannot interleave read-modify-write
 * cycles.
 */
class ListsStore(private val file: File) {

    constructor(context: Context) : this(File(context.filesDir, "lists.json"))

    /** Reads the state; a missing or corrupt file reads as an empty state. */
    fun read(): ListsState = synchronized(LOCK) {
        readLocked()
    }

    /**
     * Applies [transform] to the current state and persists the result — but
     * only writes when the state actually changed. Returns the new state.
     */
    fun update(transform: (ListsState) -> ListsState): ListsState = synchronized(LOCK) {
        val current = readLocked()
        val updated = transform(current)
        if (updated != current) {
            Backup.writeFileAtomically(file, ListsCodec.encode(updated))
        }
        updated
    }

    private fun readLocked(): ListsState {
        if (!file.exists() || !file.isFile) return ListsState()
        return try {
            ListsCodec.decode(file.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            ListsState()
        }
    }

    companion object {
        /** One lock shared by every [ListsStore] instance. */
        private val LOCK = Any()
    }
}
