package cz.filip.missioncontrol.notes

/**
 * Where a recording is transcribed (voice picker B, Filip 2026-12-23).
 * [id] is the `transcribe_mode` field of mc-desk `/api/notes/upload`; the server refuses any other value.
 */
enum class TranscribeMode(val id: String, val label: String, val detail: String) {
    Auto("auto", "Auto", "Mission Control picks the computer that is free. Normal choice."),
    Laptop("laptop", "Laptop", "Leaves this PC alone. If the laptop is off, the PC does it."),
    Pc("pc", "PC", "Normal model on the PC. Waits until the PC is free."),
    Best("big", "Best quality", "Biggest models on the PC. Waits until the PC is idle."),
    Memory("ram", "Memory only", "Big model without the graphics card. Slower.");

    companion object {
        /** Unknown or missing (queue files from older versions) is Auto. */
        fun of(id: String?): TranscribeMode = entries.firstOrNull { it.id == id } ?: Auto
    }
}
