package app.olauncher.helper

/**
 * Removes data left by the retired on-device Notes feature. The `notesJson`
 * preference key and property stay so an old backup still restores; the value
 * is cleared on every app start, including a start after such a restore.
 */
object LegacyNotesCleanup {

    fun clearStoredNotes(read: () -> String, write: (String) -> Unit) {
        if (read().isNotEmpty()) write("")
    }
}
