package cz.filip.missioncontrol

/**
 * The places of the app (layout v2): Home, Chats, Projects, Devices on the bottom bar, plus the gear. Every intent extra, widget
 * tile, notification and deep link names a tab through these constants; no raw tab number appears anywhere else. The numbers are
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
    /** NEEDS is Home, SYSTEMS is Devices, MORE is the gear (Settings). OVERVIEW, BOARD and QUEUE are only old names. */
    val titles = listOf("Overview", "Home", "Chats", "Board", "Devices", "Settings", "Queue", "Projects")

    /** The bottom bar, left to right. */
    val bar = listOf(NEEDS, CHATS, PROJECTS, SYSTEMS)

    /** Where a tab number lands: a bar place (or MORE, the gear) and the page opened on it ("" = the place itself). */
    data class Route(val place: Int, val page: String = "")

    fun route(tab: Int, board: Int = -1, systems: Int = -1): Route = when (tab) {
        CHATS -> Route(CHATS)
        QUEUE -> Route(CHATS, Pages.QUEUE)
        PROJECTS -> Route(PROJECTS)
        BOARD -> when (board) {
            BOARD_TODO -> Route(NEEDS, Pages.TODO)
            BOARD_PLAN -> Route(PROJECTS, Pages.PLAN)
            else -> Route(PROJECTS, Pages.DOCS)
        }
        SYSTEMS -> when (systems) {
            SYS_HARDWARE -> Route(SYSTEMS, Pages.HARDWARE)
            SYS_RULES -> Route(MORE, Pages.RULES)
            SYS_USAGE -> Route(MORE, Pages.USAGE)
            SYS_QUOTA -> Route(MORE, Pages.QUOTA)
            else -> Route(SYSTEMS)
        }
        MORE -> Route(MORE)
        else -> Route(NEEDS)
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

    /**
     * Which tab the app opens on: a deep link / widget / notification target first; else Home when anything waits;
     * else the bar tab the user left last.
     */
    fun startTab(target: Int, waiting: Int, last: Int): Int = when {
        valid(target) -> target
        waiting > 0 -> NEEDS
        last in bar -> last
        else -> NEEDS
    }

    /** Needs badge: mc-desk's badge_total (still-decidable items; total on an old daemon) plus what the Pi's own gates/approvals/helper questions hold. */
    fun badge(deskTotal: Int, legacy: Int): Int = maxOf(0, deskTotal) + maxOf(0, legacy)
}

/** The pages under a place. A project's page is [PROJECT] + its folder name. */
object Pages {
    const val QUEUE = "queue"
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

    /** Where Back goes from [page]: the three usage pages sit under Limits, everything else under its place. */
    fun parent(page: String): String = if (page == USAGE || page == QUOTA || page == HELPERS) LIMITS else ""

    fun title(page: String): String = when {
        page.startsWith(PROJECT) -> page.removePrefix(PROJECT)
        page == QUEUE -> "Queue"
        page == AGENTS -> "Helper jobs"
        page == TODO -> "To-do"
        page == ACTIVITY -> "Activity"
        page == INBOX -> "Claude's inbox"
        page == DOCS -> "Documents"
        page == PLAN -> "Plans"
        page == IDEAS -> "Ideas"
        page == SCHOOL -> "School"
        page == HARDWARE -> "PC and services"
        page == LIMITS -> "Limits"
        page == USAGE -> "Usage guard"
        page == QUOTA -> "Quota"
        page == HELPERS -> "Usage and helpers"
        page == RULES -> "Allowed without asking"
        page == SETTINGS -> "App settings"
        page == ROUTINES -> "Repeating jobs"
        page == OFFLOAD -> "Where new chats run"
        page == GRAPHIFY -> "Graphify"
        page == EXTRAS -> "Extras"
        else -> ""
    }
}
