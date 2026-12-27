package cz.filip.missioncontrol.ui

import cz.filip.missioncontrol.data.DeskChatSections
import cz.filip.missioncontrol.data.DeskChatSummary
import cz.filip.missioncontrol.data.WorkItem
import java.time.Instant

/** The Chats place: every chat is in exactly one group. Pure, unit tested. */
object ChatGroups {
    class Groups(
        val needs: List<DeskChatSummary>, val working: List<DeskChatSummary>, val pinned: List<DeskChatSummary>,
        val earlier: List<DeskChatSummary>, val archived: List<DeskChatSummary>,
    ) {
        val total: Int get() = needs.size + working.size + pinned.size + earlier.size + archived.size
    }

    private val workingStates = setOf("working", "running", "busy")
    private val waitingStates = setOf("waiting", "needs")

    fun isWorking(c: DeskChatSummary) = c.state.lowercase() in workingStates
    fun isNeeding(c: DeskChatSummary, needIds: Set<String>) = c.id in needIds || c.state.lowercase() in waitingStates

    /** [laterIds] are chats a waiting task already names: they show under "Starts later" instead. */
    fun group(chats: List<DeskChatSummary>, query: String, needIds: Set<String>, laterIds: Set<String> = emptySet()): Groups {
        val shown = chats.filter { DeskChatSections.matches(it, query) }
        val (archived, open) = shown.partition { it.archived }
        val (needs, a) = open.partition { isNeeding(it, needIds) }
        val (working, b) = a.partition { isWorking(it) }
        val (pinned, earlier) = b.filter { it.id !in laterIds }.partition { it.pinned }
        return Groups(needs, working, pinned, earlier, archived)
    }
}

/** "Starts later": only a task that has not started and will by itself. Failed, stuck and "needs you" ones stay on the Queue page. */
object LaterTasks {
    fun startsLater(items: List<WorkItem>, query: String): List<WorkItem> =
        items.filter { (it.state == "queued" || it.state == "limited") && (query.isBlank() || it.title.contains(query.trim(), ignoreCase = true)) }

    /**
     * [later] split into chats that moved here (each once, with its tasks) and tasks shown on their own: no known chat,
     * or one that is listed higher up or in the archive.
     */
    fun split(later: List<WorkItem>, chats: List<DeskChatSummary>, needIds: Set<String>): Pair<List<Pair<DeskChatSummary, List<WorkItem>>>, List<WorkItem>> {
        val movable = chats.filter { !it.archived && !ChatGroups.isNeeding(it, needIds) && !ChatGroups.isWorking(it) }.associateBy { it.id }
        val (with, loose) = later.partition { it.chatId in movable }
        return with.groupBy { it.chatId }.map { (id, tasks) -> movable.getValue(id) to tasks } to loose
    }
}

/** What mc-desk accepts, so the phone only offers buttons that can work. Pure, unit tested. */
object ServerRules {
    /** mc-desk's statuses are open, applied and dismissed. */
    fun waiting(status: String) = status != "applied" && status != "dismissed"

    /** An idea can only be marked "talked through" from these states (mc-desk ideas.Route). */
    fun canTalk(state: String) = state in setOf("new", "kept", "needs_filip", "needs_tool")

    /** Keep, Skip, Needs me and Process are refused once an idea is routed, processing or skipped. */
    fun canTriage(state: String) = state in setOf("new", "queued", "kept", "needs_filip", "needs_tool")

    /** The stage a talk can be moved to by hand: "sent" needs a chat, critique and merge need something written. */
    fun nextStep(stage: String, entries: Int): String? = when (stage) {
        "intake" -> "drafting"
        "drafting" -> "critique".takeIf { entries > 0 }
        "critique" -> "merge".takeIf { entries > 0 }
        "sent" -> "done"
        else -> null
    }

    /** A single web address is saved as a link, anything with words around it as text. */
    fun isLink(t: String) = (t.startsWith("http://") || t.startsWith("https://")) && t.none { it.isWhitespace() }
}

/** The Projects place: which project folders come first and what their one line says. Pure, unit tested. */
object ProjectList {
    class Row(val name: String, val needs: Int, val suggestions: Int, val working: Int, val recent: Boolean) {
        /** Shown without "Show all". */
        val active: Boolean get() = needs > 0 || suggestions > 0 || working > 0 || recent
        val line: String get() = when {
            needs > 0 -> if (needs == 1) "1 chat needs you" else "$needs chats need you"
            suggestions > 0 -> if (suggestions == 1) "1 suggestion" else "$suggestions suggestions"
            working > 0 -> if (working == 1) "1 chat working" else "$working chats working"
            else -> "Nothing new"
        }
    }

    fun folderName(folder: String): String = folder.replace('\\', '/').trimEnd('/').substringAfterLast('/')

    private fun seconds(at: String): Long? = runCatching { Instant.parse(at).epochSecond }.getOrNull() ?: at.toDoubleOrNull()?.toLong()

    /** [suggested] holds the project name of every open suggestion. Order: needs you, suggestions, working, recent, the rest. */
    fun rows(names: List<String>, suggested: List<String>, chats: List<DeskChatSummary>, needIds: Set<String>, nowS: Long): List<Row> =
        names.distinct().map { name ->
            val own = chats.filter { !it.archived && folderName(it.folder).equals(name, ignoreCase = true) }
            Row(name,
                needs = own.count { ChatGroups.isNeeding(it, needIds) },
                suggestions = suggested.count { it.equals(name, ignoreCase = true) },
                working = own.count { !ChatGroups.isNeeding(it, needIds) && ChatGroups.isWorking(it) },
                recent = own.any { c -> seconds(c.lastActivity)?.let { nowS - it < 14 * 86400 } == true })
        }.sortedWith(compareBy<Row> {
            when { it.needs > 0 -> 0; it.suggestions > 0 -> 1; it.working > 0 -> 2; it.recent -> 3; else -> 4 }
        }.thenBy { it.name.lowercase() })
}
