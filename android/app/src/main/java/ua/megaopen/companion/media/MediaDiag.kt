package ua.megaopen.companion.media

/**
 * What the «Музика з планшета» block shows (Service › Media): whether the app may
 * read the media sessions, whether its listener is bound, which sessions it
 * sees, and the last track. Kept by [MediaWatch]; the text helpers are pure
 * (MediaDiagTest).
 */
data class MediaDiag(
    /** The user switched our notification listener on (NotificationManagerCompat). */
    val access: Boolean = false,
    /** The system bound [MediaListener] (onListenerConnected, until onListenerDisconnected). */
    val connected: Boolean = false,
    /** The active media sessions' packages, as the system lists them (most recent first). */
    val sessions: List<String> = emptyList(),
    /** Reading the sessions failed: the SecurityException's text; "" when it did not. */
    val error: String = "",
    /** The last track seen: "App — Artist - Title"; "" before any. */
    val lastTrack: String = "",
    /** System.currentTimeMillis when [lastTrack] was seen; 0 before any. */
    val lastAtMs: Long = 0,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
) {
    companion object {
        /** The adb lines that give the access on a head unit whose settings refuse it ("restricted setting"). */
        fun adbCommands(pkg: String, component: String): String =
            "adb shell appops set $pkg ACCESS_RESTRICTED_SETTINGS allow\n" +
                "adb shell cmd notification allow_listener $component\n" +
                "adb shell settings get secure enabled_notification_listeners"

        /** "2: com.spotify.music, com.syu.music"; "0" for none. */
        fun sessionsText(list: List<String>): String = if (list.isEmpty()) "0" else "${list.size}: " + list.joinToString(", ")

        /** "1:23 / 3:45", "1:23" without a length; "" without either. */
        fun timeText(posMs: Long, durMs: Long): String {
            fun t(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }
            return when {
                durMs > 0 -> t(posMs.coerceIn(0, durMs)) + " / " + t(durMs)
                posMs > 0 -> t(posMs)
                else -> ""
            }
        }

        /**
         * The app's log line for a track ("media: …"): the three texts, and how far the
         * cover got on the head unit: which bitmap the session gave ([bitmap]: its key and
         * size, "" for none), the picture addresses it named instead ([uris], keys only),
         * and the 48×48 cover made of it. Said once a change by [MediaWatch].
         */
        fun trackLine(np: NowPlaying, bitmap: String, uris: List<String>): String {
            val cover = np.cover
            val picture = when {
                bitmap.isEmpty() && uris.isEmpty() -> "none (the session gives no bitmap and no address)"
                bitmap.isEmpty() -> "none (the session gives no bitmap, only " + uris.joinToString(", ") + ")"
                cover == null -> "$bitmap, not converted"
                else -> "$bitmap -> cover ${cover.hash}"
            }
            return "media: ${np.app}: \"${np.title}\" / \"${np.artist}\" / \"${np.album}\"; picture: $picture"
        }

        fun trackText(np: NowPlaying): String {
            val song = listOf(np.artist, np.title).filter { it.isNotEmpty() }.joinToString(" - ")
            return if (song.isEmpty()) np.app else "${np.app} — $song"
        }
    }
}
