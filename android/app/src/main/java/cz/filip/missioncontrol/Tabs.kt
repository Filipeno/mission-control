package cz.filip.missioncontrol

/**
 * The six tabs (Muse's twin shell): Overview, Needs, Chats, Board, Systems, More. Every intent extra, widget tile, notification
 * and deep link names a tab through these constants; no raw tab number appears anywhere else.
 */
object Tabs {
    const val OVERVIEW = 0
    const val NEEDS = 1
    const val CHATS = 2
    const val BOARD = 3
    const val SYSTEMS = 4
    const val MORE = 5
    const val QUEUE = 6
    const val COUNT = 7
    val titles = listOf("Overview", "Home", "Chats", "Board", "Systems", "More", "Queue")

    /** The bottom bar, left to right. Needs is the Home screen; Overview and Board are reached from More. */
    val bar = listOf(NEEDS, CHATS, QUEUE, SYSTEMS, MORE)

    /** The bar item lit while [tab] shows. */
    fun barFor(tab: Int): Int = if (tab in bar) tab else MORE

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
