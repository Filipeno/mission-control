package cz.filip.missioncontrol.data

import cz.filip.missioncontrol.Pages
import cz.filip.missioncontrol.Tabs

/**
 * The app's own screens, as rows of Find. The PC cannot know them, so they are matched here:
 * by their name on screen, by part of it, or by a mistyped word of it.
 */
object PhonePages {
    private fun page(title: String, place: Int, page: String, words: String = "") = PaletteItem(
        id = "phone:${page.ifBlank { title.lowercase() }}", kind = "page", title = title, subtitle = words, score = null,
        tier = "0", actionType = "open_page", targetId = page, params = mapOf("place" to place.toString()),
    )

    private fun under(place: Int, page: String, words: String = "") = page(Pages.title(page), place, page, words)

    val all: List<PaletteItem> = listOf(
        page("Home", Tabs.OVERVIEW, ""), page("Chats", Tabs.CHATS, ""),
        page("Projects", Tabs.PROJECTS, ""), page("More", Tabs.MORE, ""),
        under(Tabs.OVERVIEW, Pages.NEEDS), under(Tabs.OVERVIEW, Pages.ACTIVITY),
        under(Tabs.PROJECTS, Pages.DOCS), under(Tabs.PROJECTS, Pages.PLAN), under(Tabs.PROJECTS, Pages.IDEAS, "brainstorm"),
        under(Tabs.MORE, Pages.QUEUE), under(Tabs.MORE, Pages.AGENTS, "agents"), under(Tabs.MORE, Pages.TODO, "todo"),
        under(Tabs.MORE, Pages.INBOX), under(Tabs.MORE, Pages.SCHOOL), under(Tabs.MORE, Pages.HARDWARE, "devices hardware"),
        under(Tabs.MORE, Pages.USAGE, "limits quota"), under(Tabs.MORE, Pages.RULES, "rules"),
        under(Tabs.MORE, Pages.SETTINGS), under(Tabs.MORE, Pages.ROUTINES, "routines"),
        under(Tabs.MORE, Pages.OFFLOAD, "offload"), under(Tabs.MORE, Pages.GRAPHIFY, "memory graph"),
        under(Tabs.MORE, Pages.EXTRAS),
    )

    /**
     * The list Find shows: [ranked] rows plus the screens that match [query]. A screen whose name
     * or word holds the query comes first; one that only looks like a mistyped query comes last,
     * so it never pushes a real hit down.
     */
    fun merge(ranked: List<PaletteItem>, query: String): List<PaletteItem> {
        val q = PaletteFuzzy.fold(query.trim())
        if (q.isEmpty()) return ranked
        val (direct, rest) = all.partition { PaletteFuzzy.fold("${it.title} ${it.subtitle}").contains(q) }
        val close = rest.filter { p -> PaletteFuzzy.near(q, p.title) || PaletteFuzzy.near(q, p.subtitle) }
        return direct + ranked + close
    }
}
