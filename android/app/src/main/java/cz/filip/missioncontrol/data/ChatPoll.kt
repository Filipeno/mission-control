package cz.filip.missioncontrol.data

/** How often an open chat asks the Pi: quickly while anything is going on, else every 4 s. */
const val CHAT_POLL_FAST_MS = 1500L
const val CHAT_POLL_IDLE_MS = 4000L

/** working: a turn runs. needsYou: a card is open. typing: the composer changed lately.
 *  waiting: something sent or queued has not landed yet. */
fun chatIsLively(working: Boolean, needsYou: Boolean, typing: Boolean, waiting: Boolean): Boolean =
    working || needsYou || typing || waiting
