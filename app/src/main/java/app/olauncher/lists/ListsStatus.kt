package app.olauncher.lists

import app.olauncher.helper.Notes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Context-free policy for the sync line at the top of the Lists overview. The
 * screen turns the [Kind] into the dot colour and passes the user-facing
 * strings in through [Format]; everything else is decided here so it can be
 * unit tested without an Android Context.
 */
object ListsStatus {

    /** Which of the six sync states the line is in. */
    enum class Kind {
        /** No server paired: everything lives on this phone. */
        LOCAL_ONLY,

        /** Paired, signed in, nothing waiting. */
        SYNCED,

        /** A sync is running right now. */
        SYNCING,

        /** Paired but local changes have not been pushed yet. */
        PENDING,

        /** The server revoked the token; the user must sign in again. */
        SIGN_IN,

        /** The last sync failed; tapping retries. */
        ERROR,
    }

    /**
     * User-facing strings for [line], resolved by the caller. The dynamic ones
     * are lambdas so plurals and formatting stay in resources.
     */
    data class Format(
        val synced: (String) -> String,
        val justNow: String,
        val minutesAgo: (Long) -> String,
        val todayAt: (String) -> String,
        val syncing: String,
        val pending: (Int) -> String,
        val local: String,
        val signIn: String,
        val error: String,
    )

    /** The finished line: its state, the text to show and whether a tap retries. */
    data class Line(val kind: Kind, val text: String, val retryable: Boolean)

    /**
     * The line for the current facts. Priority: local only first (a missing
     * server makes every other fact irrelevant), then error, then a lapsed
     * sign-in, then an in-flight sync, then pending changes, then synced.
     */
    fun line(
        hasServer: Boolean,
        signedIn: Boolean,
        syncing: Boolean,
        pending: Int,
        error: Boolean,
        lastSync: Long?,
        now: Long,
        format: Format,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Line {
        if (!hasServer) return Line(Kind.LOCAL_ONLY, format.local, retryable = false)
        if (error) return Line(Kind.ERROR, format.error, retryable = true)
        if (!signedIn) return Line(Kind.SIGN_IN, format.signIn, retryable = true)
        if (syncing) return Line(Kind.SYNCING, format.syncing, retryable = false)
        if (pending > 0) return Line(Kind.PENDING, format.pending(pending), retryable = false)
        val ago = relative(lastSync, now, zone, format)
        return Line(Kind.SYNCED, format.synced(ago), retryable = false)
    }

    /**
     * Relative label for the last successful sync: "just now", "5 min ago",
     * "today 09:14" or the short date ("4 Dec") once it is an older day.
     */
    fun relative(lastSync: Long?, now: Long, zone: ZoneId, format: Format): String {
        if (lastSync == null) return format.justNow
        val ago = (now - lastSync).coerceAtLeast(0L)
        val minutes = ago / 60_000L
        if (minutes < 1L) return format.justNow
        if (minutes < 60L) return format.minutesAgo(minutes)
        val then = Instant.ofEpochMilli(lastSync).atZone(zone)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return if (then.toLocalDate() == today) {
            format.todayAt(then.format(TIME))
        } else {
            Notes.dateLabel(then.toLocalDate())
        }
    }

    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
}
