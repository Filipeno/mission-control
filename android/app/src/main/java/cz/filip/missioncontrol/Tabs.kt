package cz.filip.missioncontrol

/**
 * The places of the app ("Chats first"): Chats, Projects, More on the bottom bar. Every intent extra, widget tile,
 * notification and deep link names a tab through these constants; no raw tab number appears anywhere else. The numbers are
 * the ones the old tabs had (pinned widgets and posted notifications keep them), [route] turns them into a place and a page.
 */
object Tabs {
    const val OVERVIEW = 0
    const val NEEDS = 1
    const val CHATS = 2
    const val BOARD = 3
    const val SYSTEMS = 4
    const val MORE = 5
    const val QUEUE = 6
    const val PROJECTS = 7
    const val COUNT = 8
    /** OVERVIEW, NEEDS, BOARD, SYSTEMS and QUEUE are only old names: [route] says where they go now. */
    val titles = listOf("Home", "Needs you", "Chats", "Board", "Devices", "More", "Queue", "Projects")

    /** The bottom bar, left to right. */
    val bar = listOf(OVERVIEW, CHATS, PROJECTS, MORE)

    /** Where a tab number lands: a bar place and the page opened on it ("" = the place itself). */
    data class Route(val place: Int, val page: String = "")

    fun route(tab: Int, board: Int = -1, systems: Int = -1): Route = when (tab) {
        QUEUE -> Route(MORE, Pages.QUEUE)
        PROJECTS -> Route(PROJECTS)
        BOARD -> when (board) {
            BOARD_TODO -> Route(MORE, Pages.TODO)
            BOARD_PLAN -> Route(PROJECTS, Pages.PLAN)
            else -> Route(PROJECTS, Pages.DOCS)
        }
        SYSTEMS -> when (systems) {
            SYS_HARDWARE -> Route(MORE, Pages.HARDWARE)
            SYS_RULES -> Route(MORE, Pages.RULES)
            SYS_USAGE -> Route(MORE, Pages.USAGE)
            SYS_QUOTA -> Route(MORE, Pages.QUOTA)
            // The widget's Sleep question is asked over Home; the PC is in its top line.
            else -> Route(OVERVIEW)
        }
        MORE -> Route(MORE)
        CHATS -> Route(CHATS)
        // A Pi card's notification names no request: the whole list, so it cannot sit behind "N more".
        NEEDS -> Route(OVERVIEW, Pages.NEEDS)
        else -> Route(OVERVIEW)
    }

    /** Board segments. */
    const val BOARD_DOCS = 0
    const val BOARD_TODO = 1
    const val BOARD_PLAN = 2
    /** Systems segments. */
    const val SYS_DEVICES = 0
    const val SYS_HARDWARE = 1
    const val SYS_RULES = 2
    const val SYS_USAGE = 3
    const val SYS_QUOTA = 4

    /** A tab plus (for Board) the segment to show; -1 = leave the segment as it is. */
    class Dest(val tab: Int, val board: Int = -1, val systems: Int = -1)

    /**
     * mc-pi (still the pre-regroup layout) puts a raw `tab` int into notification events:
     * 0 Home, 1 Claude (approvals, helper news), 2 Docs, 3 System, 4 To-do, 5 Usage guard warnings. Mapped here and only here.
     */
    fun fromPi(t: Int): Dest? = when (t) {
        0 -> Dest(OVERVIEW)
        1 -> Dest(NEEDS)
        2 -> Dest(BOARD, board = BOARD_DOCS)
        3 -> Dest(SYSTEMS, systems = SYS_HARDWARE)
        4 -> Dest(BOARD, board = BOARD_TODO)
        5 -> Dest(SYSTEMS, systems = SYS_USAGE)
        else -> null
    }

    fun valid(t: Int) = t in 0 until COUNT

    /** Which place the app opens on: a deep link / widget / notification target first, else Home. */
    fun startTab(target: Int): Int = if (valid(target)) target else OVERVIEW

    /** Needs badge: mc-desk's badge_total (still-decidable items; total on an old daemon) plus what the Pi's own gates/approvals/helper questions hold. */
    fun badge(deskTotal: Int, legacy: Int): Int = maxOf(0, deskTotal) + maxOf(0, legacy)
}

/** The pages under a place. A project's page is [PROJECT] + its folder name. */
object Pages {
    const val QUEUE = "queue"
    /** The whole "Needs you" list, behind Home's "N more". */
    const val NEEDS = "needs"
    const val AGENTS = "agents"
    const val TODO = "todo"
    const val ACTIVITY = "activity"
    const val INBOX = "inbox"
    const val DOCS = "docs"
    const val PLAN = "plan"
    const val IDEAS = "ideas"
    const val SCHOOL = "school"
    const val PROJECT = "project:"
    const val HARDWARE = "hardware"
    const val LIMITS = "limits"
    const val USAGE = "usage"
    const val QUOTA = "quota"
    const val HELPERS = "helpers"
    const val RULES = "rules"
    const val SETTINGS = "settings"
    const val ROUTINES = "routines"
    const val OFFLOAD = "offload"
    const val GRAPHIFY = "graphify"
    const val EXTRAS = "extras"

    /** The older, waiting-to-start and archived chats. */
    const val OLDER = "older"

    /** Where Back goes from [page]: always to its place. */
    fun parent(@Suppress("UNUSED_PARAMETER") page: String): String = ""

    fun title(page: String): String = when {
        page.startsWith(PROJECT) -> page.removePrefix(PROJECT)
        page == QUEUE -> "Queue"
        page == NEEDS -> "Needs you"
        page == AGENTS -> "Helper jobs"
        page == TODO -> "To-do"
        page == ACTIVITY -> "Activity"
        page == INBOX -> "Claude's inbox"
        page == DOCS -> "Documents"
        page == PLAN -> "Plans"
        page == IDEAS -> "Ideas"
        page == SCHOOL -> "School"
        page == HARDWARE -> "PC and services"
        page == LIMITS || page == USAGE || page == QUOTA || page == HELPERS -> "Usage"
        page == OLDER -> "Older chats"
        page == RULES -> "Allowed without asking"
        page == SETTINGS -> "Settings"
        page == ROUTINES -> "Repeating jobs"
        page == OFFLOAD -> "Where new chats run"
        page == GRAPHIFY -> "Graphify"
        page == EXTRAS -> "Extras"
        else -> ""
    }
}
