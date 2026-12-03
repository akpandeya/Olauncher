package app.olauncher.lists

import android.content.Context
import app.olauncher.data.store.Backup
import java.io.File

/**
 * Durable store of the Lists feature state in `filesDir/lists.json`, written
 * atomically through [Backup.writeFileAtomically] and included in backups
 * ([Backup.EXPORTED_FILES]). All reads and updates of every instance guard on
 * one shared lock, so concurrent writers cannot interleave read-modify-write
 * cycles; backup restore ([Backup.writeFiles]) takes the same lock for its
 * `lists.json` writes and deletes.
 *
 * A failed or corrupt read never overwrites data: only a missing file reads
 * as empty, and a corrupt-but-present file is copied to
 * `lists.json.corrupt-<millis>` before the first write replaces it.
 */
class ListsStore(private val file: File) : ListsSyncStore {

    constructor(context: Context) : this(File(context.filesDir, "lists.json"))

    /**
     * Reads the state; a missing file reads as an empty state. A failed read
     * (the file exists but cannot be read) also reads as empty so UI callers
     * stay safe — it never leads to a write.
     */
    override fun read(): ListsState = synchronized(LOCK) {
        try {
            readLocked()
        } catch (_: Exception) {
            ListsState()
        }
    }

    /**
     * Applies [transform] to the current state and persists the result — but
     * only writes when the state actually changed. Returns the new state.
     *
     * A read failure here propagates, so a store over an unreadable file
     * throws instead of silently replacing its contents with an empty state.
     * When the file exists with text but decodes to an empty state (corrupt
     * or wiped content), it is copied to `lists.json.corrupt-<millis>` before
     * the first write, so the old bytes are never lost.
     */
    override fun update(transform: (ListsState) -> ListsState): ListsState = synchronized(LOCK) {
        val current = readLocked()
        val updated = transform(current)
        if (updated != current) {
            backUpEmptyStateLocked(current)
            Backup.writeFileAtomically(file, ListsCodec.encode(updated))
        }
        updated
    }

    private fun readLocked(): ListsState {
        if (!file.exists()) return ListsState()
        return ListsCodec.decode(file.readText(Charsets.UTF_8))
    }

    /**
     * Before the first write over a present-but-empty state, preserves the
     * existing bytes (if the file has any text) in a `.corrupt-<millis>` copy.
     */
    private fun backUpEmptyStateLocked(current: ListsState) {
        if (corruptBackedUp || current != ListsState()) return
        corruptBackedUp = true
        if (!file.exists() || !file.isFile) return
        val text = file.readText(Charsets.UTF_8)
        if (text.isBlank()) return
        val target = File(file.parentFile, file.name + ".corrupt-" + System.currentTimeMillis())
        file.copyTo(target, overwrite = false)
    }

    /** Whether this instance already preserved a pre-existing empty-state file. */
    private var corruptBackedUp = false

    companion object {
        /**
         * One lock shared by every [ListsStore] instance; internal so
         * [Backup.writeFiles] can guard its own `lists.json` access with it.
         */
        internal val LOCK = Any()
    }
}
