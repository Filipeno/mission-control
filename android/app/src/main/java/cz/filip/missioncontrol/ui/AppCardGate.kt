package cz.filip.missioncontrol.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.filip.missioncontrol.data.Api
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Short name of a tool for labels: "mcp__ccd_session__start_session" -> "start_session". */
fun toolShort(tool: String) = tool.replace(Regex("^mcp__.+?__"), "")

/** One-line preview of a gate input: description/command/file/title first line, never raw JSON. */
fun gatePreview(tool: String, inp: JSONObject): String {
    val raw = listOf("description", "command", "file_path", "title", "prompt", "plan")
        .firstNotNullOfOrNull { k -> inp.optString(k).takeIf { it.isNotBlank() } } ?: ""
    val first = raw.lineSequence().firstOrNull()?.trim().orEmpty()
    val base = if (first.contains('\\') || first.contains('/')) first.substringAfterLast('\\').substringAfterLast('/') else first
    return base.take(80)
}

/**
 * Declutter: a gate's detail collapsed to one tappable line
 * "▸ ⚙ run_command · <preview> · <folder>"; the full body (JSON/diff/content,
 * cwd, screenshot) shows only expanded. Allow/Deny stay visible either way.
 */
@Composable
internal fun GateDetail(g: JSONObject, tool: String, inp: JSONObject, body: @Composable () -> Unit) {
    var open by rememberSaveable(g.optString("id")) { mutableStateOf(false) }
    val preview = gatePreview(tool, inp)
    val folder = g.optString("cwd").substringAfterLast('\\').substringAfterLast('/')
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).mcTag(keyedTag("mc-gate-detail-toggle", g.optString("id"))).clickable { open = !open }
            .padding(vertical = 6.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(if (open) "▾" else "▸", color = Mc.Idle, fontSize = 13.sp, modifier = Modifier.width(16.dp))
            Text("⚙ ${toolShort(tool)}", color = Mc.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, softWrap = false)
            val tail = listOf(preview, folder).filter { it.isNotBlank() }.joinToString(" · ")
            if (tail.isNotBlank()) Text(" · $tail", color = Mc.Muted, fontSize = 13.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        }
        if (open) body()
    }
}

/**
 * One of the Claude desktop app's own approval cards (stage 11a-1): tool, session, the full input (scrollable),
 * the PC screenshot taken when the card appeared, and Allow once / Deny (one tap each) at opposite ends. When the Pi says
 * [can_always] (not for question/plan tools, only with a known folder) a lone "Always for this folder" button below remembers the
 * tool + folder until the rule is removed (Systems > Always-allow); one tap, like every approval answer. Same rule shape as chats.
 * Once answered, it shows what the PC did: sent, waiting for unlock, clicked, or refused with the reason.
 */
@Composable
internal fun AppCardGate(g: JSONObject, pending: CardPending?, onAllow: () -> Unit, onDeny: () -> Unit, onAlways: () -> Unit = {}) {
    val ctx = LocalContext.current
    val inp = g.optJSONObject("input") ?: JSONObject()
    val tool = g.optString("tool")
    val gid = g.optString("id")
    McCard(modifier = Modifier.border(1.dp, Mc.WarnBorder, McCardShape)) {
        Label("Claude app card · ${toolShort(tool)}", Mc.Warn)
        Text(g.optString("card_title").ifBlank { g.optString("session") }, color = Mc.Muted, fontSize = 13.sp)
        GateDetail(g, tool, inp) {
            if (tool == "mcp__ccd_session__start_session") {
                Text("Start a new session: “${inp.optString("title")}”", color = Mc.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 6.dp))
                val meta = listOf(inp.optString("cwd").ifBlank { inp.optString("folder") }, inp.optString("model"), inp.optString("effort"),
                    inp.optString("context"), inp.optString("initiation")).filter { it.isNotBlank() }
                if (meta.isNotEmpty()) Text(meta.joinToString(" · "), color = Mc.Muted, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                CodeBox(inp.optString("prompt").ifBlank { inp.toString(2) })
            } else if (inp.length() > 0) CodeBox(inp.toString(2))
            if (g.optString("cwd").isNotBlank()) Text("Folder: ${g.optString("cwd")}", color = Mc.Muted, fontSize = 13.sp,
                fontFamily = FontFamily.Monospace, modifier = Modifier.padding(top = 6.dp))
            Text("The PC clicks the card for you. If it is locked, the answer waits for unlock (up to 8 h).",
                color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        }
        if (!g.optBoolean("input_found", true)) Text("The request's details were not found in the session's transcript: check the screenshot or the PC.",
            color = Mc.Warn, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        if (g.optBoolean("truncated")) Text("Too long to show fully here: check it at the PC before allowing.", color = Mc.Warn, fontSize = 13.sp)

        GateShot(g)
        Spacer(Modifier.height(10.dp))

        val ans = g.optJSONObject("answer")
        val ok = ans?.opt("ok")
        if (ans != null && ok != false) {
            // Sent (ok null: on its way or waiting for unlock) or clicked (ok true).
            val what = if (ans.optString("decision") == "allow") "Allow once" else "Deny"
            Text(if (ok == true) "✓ ${ans.optString("detail")}" else "$what sent · ${ans.optString("detail")}",
                color = if (ok == true) Mc.Good else Mc.Accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            return@McCard
        }
        if (ans != null) Text(ans.optString("detail").ifBlank { "Refused at the PC" } + " · you can try again.", color = Mc.Bad, fontSize = 14.sp,
            modifier = Modifier.padding(bottom = 8.dp))
        if (!g.optBoolean("answerable", true)) {
            Text("Mission Control does not know this kind of card yet: answer it at the PC.", color = Mc.Warn, fontSize = 14.sp)
            return@McCard
        }
        // Deny left outlined / Allow right primary, Always alone below (D01); the tapped side
        // shows spinner + verb and both sides disable, Deny included (D09). A card decided on
        // this phone (here or in another copy) shows its receipt instead of live buttons.
        ApprovalFooter(
            content = "$gid|${g.opt("input")}|${g.opt("tool")}",
            denyLabel = "Deny", allowLabel = "Allow once",
            pending = pending,
            decidedLabel = if (ans == null) DecidedCards.label(decidedKey("gate", gid)) else null,
            onDeny = onDeny, onAllow = onAllow,
            alwaysLabel = if (g.optBoolean("can_always")) "Always for this folder" else null,
            onAlways = onAlways,
        )
    }
}

/** The PC screenshot taken when a card appeared (any gate kind, stage 11e): a small thumbnail, tap for full screen.
 *  A locked PC has no picture: it says so. Nothing is shown while the PC helper has not sent one yet. */
@Composable
fun GateShot(g: JSONObject) {
    val ctx = LocalContext.current
    val gid = g.optString("id")
    var shot by remember(gid) { mutableStateOf<ImageBitmap?>(null) }
    var full by remember { mutableStateOf(false) }
    val hasShot = g.optBoolean("has_shot")
    LaunchedEffect(gid, hasShot) {
        if (hasShot && shot == null) shot = withContext(Dispatchers.IO) {
            runCatching { Api.bytes(ctx, "/api/appcard/$gid/shot").let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }.getOrNull()
        }
    }
    when {
        shot != null -> Row(Modifier.padding(top = 8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Image(shot!!, "PC screenshot", Modifier.width(120.dp).heightIn(max = 80.dp).clip(RoundedCornerShape(8.dp))
                .border(1.dp, Mc.Border, RoundedCornerShape(8.dp)).mcTag(keyedTag("mc-gate-shot", gid)).clickable { full = true }, contentScale = ContentScale.Crop)
            Text("PC screen when this was asked · tap to open", color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(start = 10.dp))
            if (full) FullScreenShot(shot!!) { full = false }
        }
        g.optBoolean("shot_locked") -> Text("PC locked: no screenshot taken.", color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        hasShot -> Text("Loading the PC screenshot…", color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
    }
}
