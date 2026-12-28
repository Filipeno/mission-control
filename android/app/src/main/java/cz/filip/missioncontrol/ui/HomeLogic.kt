package cz.filip.missioncontrol.ui

/** Home's rules that need no screen, so they are unit tested. */
object HomeLogic {
    const val ROWS = 3

    /**
     * Which "Needs you" rows Home shows: [live] (can be answered) before [dead] (expired, stopped, failed note), at most [limit].
     * [wanted] (a tapped notification) goes first, wherever it was. Keys are the screen's own; the count of all is the heading.
     */
    fun pick(live: List<String>, dead: List<String>, wanted: String?, limit: Int = ROWS): Set<String> {
        val all = live + dead
        val first = listOfNotNull(wanted?.takeIf { it in all })
        return (first + all.filter { it !in first }).take(limit).toSet()
    }

    /** "resets 14:00" today, "resets Thu 17:00" later; "" when unknown or already past. */
    fun resetWords(atSec: Double?, nowMs: Long = System.currentTimeMillis(), zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
        if (atSec == null || atSec * 1000 <= nowMs) return ""
        val at = java.time.Instant.ofEpochSecond(atSec.toLong()).atZone(zone)
        val today = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val pattern = if (at.toLocalDate() == today) "HH:mm" else "EEE HH:mm"
        return "resets " + java.time.format.DateTimeFormatter.ofPattern(pattern, java.util.Locale.ENGLISH).format(at)
    }

    /** The usage line: "5 h 64%, resets 14:00 · week 38% · 2nd 5 h 12%". The reset stands by the fuller limit. Null: nothing known. */
    fun usageWords(five: Double?, week: Double?, fiveResets: Double?, weekResets: Double?, second: Int?,
                   nowMs: Long = System.currentTimeMillis(), zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String? {
        if (five == null && week == null && second == null) return null
        val fiveFuller = (five ?: -1.0) >= (week ?: -1.0)
        fun part(name: String, pct: Double?, resets: Double?, fuller: Boolean): String? = pct?.let { p ->
            listOf("$name ${p.toInt()}%", if (fuller) resetWords(resets, nowMs, zone) else "").filter { it.isNotEmpty() }.joinToString(", ")
        }
        return listOfNotNull(part("5 h", five, fiveResets, fiveFuller), part("week", week, weekResets, !fiveFuller), second?.let { "2nd 5 h $it%" }).joinToString(" · ")
    }
}
