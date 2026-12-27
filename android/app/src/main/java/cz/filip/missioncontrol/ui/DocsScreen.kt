package cz.filip.missioncontrol.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import cz.filip.missioncontrol.data.Api
import cz.filip.missioncontrol.data.ApiError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

private fun JSONArray?.objs(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

private fun itemOf(doc: JSONObject, id: Int): JSONObject {
    val items = doc.optJSONObject("items") ?: JSONObject().also { doc.put("items", it) }
    return items.optJSONObject(id.toString()) ?: JSONObject().also { items.put(id.toString(), it) }
}

private fun addComment(doc: JSONObject, c: JSONObject) {
    val arr = doc.optJSONArray("comments") ?: JSONArray().also { doc.put("comments", it) }
    arr.put(c.put("id", "local-${System.nanoTime()}").put("resolved", false))
}

private fun resolveComment(doc: JSONObject, id: String) {
    val arr = doc.optJSONArray("comments") ?: return
    for (i in 0 until arr.length()) arr.optJSONObject(i)?.takeIf { it.optString("id") == id }?.put("resolved", true)
}

/** Markdown marks that would show raw: **bold**, `code`. */
/** A document being edited: what it said when Edit was tapped ([base]) and what is typed now. Kept in app settings, so a
 *  rotation or a killed app does not lose it (too large for saved state). Gone on Save, Cancel or Back. */
internal data class DocDraft(val base: String, val text: String) {
    fun toJson(): String = JSONObject().put("base", base).put("text", text).toString()
    companion object {
        fun parse(raw: String?): DocDraft? = raw?.let { runCatching { JSONObject(it).let { o -> DocDraft(o.getString("base"), o.getString("text")) } }.getOrNull() }
    }
}

private fun docDrafts(ctx: Context) = ctx.getSharedPreferences("mc-docdraft", Context.MODE_PRIVATE)
private fun keepDocDraft(ctx: Context, slug: String, d: DocDraft?) =
    docDrafts(ctx).edit().apply { if (d == null) remove(slug) else putString(slug, d.toJson()) }.apply()

private fun plain(s: String) = s.replace("**", "").replace("`", "")

private fun ago(t: Double): String {
    val s = (System.currentTimeMillis() / 1000 - t).toLong()
    return when { s < 90 -> "just now"; s < 3600 -> "${s / 60} min ago"; s < 86400 -> "${s / 3600} h ago"; else -> "${s / 86400} d ago" }
}

@Composable
fun DocsScreen(onSettings: () -> Unit, onLoggedOut: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var list by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var resumed by remember { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }

    // A notification tap or a plan card opened a doc: show it.
    val wantDoc = cz.filip.missioncontrol.MainActivity.wantDoc.value
    LaunchedEffect(wantDoc) { if (wantDoc.isNotBlank()) { open = wantDoc; cz.filip.missioncontrol.MainActivity.wantDoc.value = "" } }
    LaunchedEffect(reload, open, resumed) {
        if (open != null) return@LaunchedEffect
        while (resumed) {      // plans waiting for approval appear without a tap
            try { list = withContext(Dispatchers.IO) { Api.get(ctx, "/api/docs") }; error = null }
            catch (e: ApiError) { if (e.code == 401) onLoggedOut() else error = e.message }
            delay(8000)
        }
    }
    open?.let { slug ->
        DocDetail(slug, onBack = { open = null; reload++ }, modifier = modifier)
        return
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Spacer(Modifier.weight(1f))
            Text("On the Pi", color = Mc.Good, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = 8.dp).clip(RoundedCornerShape(50)).background(Mc.GoodBg).padding(horizontal = 12.dp, vertical = 6.dp))
        }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).border(1.dp, Mc.Border, RoundedCornerShape(16.dp)).background(Mc.Card).padding(5.dp)) {
            val waitingPlans = list?.optJSONArray("plans").objs().count { it.optBoolean("waiting") }
            listOf("Lists", "Docs", if (waitingPlans > 0) "Plans · $waitingPlans" else "Plans", "School").forEachIndexed { i, t ->
                Box(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(if (tab == i) Mc.ButtonDark else Color.Transparent)
                    .mcTag(keyedTag("mc-docs-tab", t)).clickable { tab = i }.padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                    CapFontScale {
                        Text(t, color = if (tab == i) Mc.Text else if (i == 2 && waitingPlans > 0) Mc.Warn else Mc.Muted, fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        error?.let { McCard { Text(it, color = Mc.Bad) } }
        val l = list ?: return@Column
        if (tab == 0) {
            val cl = l.optJSONArray("checklists").objs()
            if (cl.isEmpty()) Text(wholeDrive("No checklists yet. Claude sends them through D:\\ai-hub\\to-phone\\checklists."), color = Mc.Muted, fontSize = 14.sp)
            cl.forEach { c ->
                McCard(onClick = { open = c.getString("slug") }) {
                    Label(c.optString("title"))
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                        Text("${c.optInt("done")} of ${c.optInt("total")} done", color = Mc.Text, fontSize = 24.sp,
                            fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        if (c.optInt("failed") > 0) Text("${c.optInt("failed")} failed", color = Mc.Warn, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(Mc.WarnBg).padding(horizontal = 10.dp, vertical = 5.dp))
                        else if (!c.isNull("finished_at")) Text("finished", color = Mc.Good, fontSize = 13.sp)
                    }
                    Progress(c.optInt("done"), c.optInt("total"))
                }
            }
        } else if (tab == 1) {
            val docs = l.optJSONArray("docs").objs()
            if (docs.isEmpty()) Text(wholeDrive("No docs yet. Claude sends them with mc-doc.ps1 or through D:\\ai-hub\\to-phone\\docs."), color = Mc.Muted, fontSize = 14.sp)
            DocRows(docs) { open = it }
        } else if (tab == 2) {
            val plans = l.optJSONArray("plans").objs()
            if (plans.isEmpty()) Text("No plans yet. Every plan Claude writes in plan mode shows up here.", color = Mc.Muted, fontSize = 14.sp)
            plans.forEach { p ->
                McCard(onClick = { open = p.getString("slug") }, modifier = if (p.optBoolean("waiting")) Modifier.border(1.dp, Mc.WarnBorder, McCardShape) else Modifier) {
                    if (p.optBoolean("waiting")) Label("Waiting for your decision", Mc.Warn)
                    Text(p.optString("title"), color = Mc.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp))
                    OwnerLine(p.optJSONObject("owner"))
                    val oc = p.optInt("open_comments")
                    Text((if (oc > 0) "$oc open comment${if (oc > 1) "s" else ""} · " else "") + "updated ${ago(p.optDouble("updated"))}", color = Mc.Muted, fontSize = 13.sp)
                }
            }
        } else {
            val items = l.optJSONArray("skola").objs()
            if (items.isEmpty()) Text("No school outputs yet. After skola-kontrola, Claude publishes them here as a PDF with the review.", color = Mc.Muted, fontSize = 14.sp)
            items.groupBy { it.optString("subject") }.toSortedMap(String.CASE_INSENSITIVE_ORDER).forEach { (subject, rows) ->
                Label(subject, Mc.Accent)
                McCard {
                    rows.forEachIndexed { i, d ->
                        Column(Modifier.fillMaxWidth().mcTag(keyedTag("mc-docs-school-row", d.optString("slug"))).clickable { open = d.getString("slug") }.padding(vertical = 10.dp)) {
                            Text(d.optString("title"), color = Mc.Text, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val oc = d.optInt("open_comments")
                            val note = when {
                                !d.optBoolean("pdf") && d.optString("pdf_failed").isNotBlank() -> "PDF failed (${d.optString("file")}): ${d.optString("pdf_failed")}"
                                oc > 0 -> "$oc open comment${if (oc > 1) "s" else ""}"
                                else -> "PDF + review · ${ago(d.optDouble("updated"))}"
                            }
                            Text(note, color = if (d.optString("pdf_failed").isNotBlank() && !d.optBoolean("pdf")) Mc.Warn else Mc.Muted, fontSize = 13.sp)
                        }
                        if (i < rows.size - 1) HorizontalDivider(color = Mc.Border)
                    }
                }
            }
        }
    }
}

@Composable
private fun DocRows(docs: List<JSONObject>, onOpen: (String) -> Unit) {
    docs.forEachIndexed { i, d ->
        Row(Modifier.fillMaxWidth().mcTag(keyedTag("mc-docs-row", d.optString("slug"))).clickable { onOpen(d.getString("slug")) }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.List, null, tint = Mc.Text, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(16.dp))
            Column {
                Text(d.optString("title"), color = Mc.Text, fontSize = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val oc = d.optInt("open_comments")
                Text(if (oc > 0) "$oc open comment${if (oc > 1) "s" else ""}" else "Edited by ${d.optString("by")} · ${ago(d.optDouble("updated"))}",
                    color = Mc.Muted, fontSize = 14.sp)
            }
        }
        if (i < docs.size - 1) HorizontalDivider(color = Mc.Border)
    }
}

@Composable
/** Fill starts at 8% so an empty bar does not look broken; the "X of Y done" text is the real number. */
private fun Progress(done: Int, total: Int) =
    LinearProgressIndicator(progress = { if (total == 0) 0f else maxOf(done.toFloat() / total, 0.08f).coerceAtMost(1f) }, color = Mc.Accent, trackColor = Mc.ButtonDark,
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(8.dp).clip(RoundedCornerShape(4.dp)))

/** A checklist or doc on its own screen (the to-do tab opens the checklist attached to an item with it). */
@Composable
fun DocDetailScreen(slug: String, onBack: () -> Unit, modifier: Modifier = Modifier) = DocDetail(slug, onBack, modifier)

@Composable
private fun DocDetail(slug: String, onBack: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var d by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var pdf by remember { mutableStateOf(false) }
    LaunchedEffect(tick) {
        try { d = withContext(Dispatchers.IO) { Api.get(ctx, "/api/docs/$slug") }; error = null } catch (e: ApiError) { error = e.message }
    }
    val lock = remember { kotlinx.coroutines.sync.Mutex() }     // calls go to the Pi in tap order
    var pending by remember { mutableIntStateOf(0) }
    // A plan waits for his decision: keep the bar right (answered at the PC first = it disappears).
    val kind = d?.optString("kind")
    LaunchedEffect(slug, kind) {
        while (kind == "plan") {
            delay(4000)
            if (pending == 0) runCatching { d = withContext(Dispatchers.IO) { Api.get(ctx, "/api/docs/$slug") } }
        }
    }
    /** Edits the doc on screen at once ([patch] runs on a copy), then tells the Pi; the real doc is re-read when the queue is empty or a call failed. */
    fun post(path: String, body: JSONObject = JSONObject(), ok: String? = null, patch: ((JSONObject) -> Unit)? = null): kotlinx.coroutines.Job {
        ok?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }
        if (patch != null) d?.let { cur -> d = JSONObject(cur.toString()).also(patch) }
        pending++
        return scope.launch {
            var failed = false
            try {
                lock.withLock { withContext(Dispatchers.IO) { Api.post(ctx, "/api/docs/$slug$path", body) } }
            } catch (e: ApiError) { failed = true; Toast.makeText(ctx, e.message, Toast.LENGTH_LONG).show() }
            finally { pending-- }
            if (failed || pending == 0) tick++
        }
    }

    /** Save waits for the answer: null when the Pi has the text, else what went wrong (the editor then stays open). */
    suspend fun saveText(text: String): String? = try {
        lock.withLock { withContext(Dispatchers.IO) { Api.post(ctx, "/api/docs/$slug/text", JSONObject().put("text", text)) } }
        d?.let { cur -> d = JSONObject(cur.toString()).put("text", text) }
        Toast.makeText(ctx, "Saved", Toast.LENGTH_SHORT).show()
        tick++
        null
    } catch (e: ApiError) { e.plain }

    BackHandler { keepDocDraft(ctx, slug, null); onBack() }      // the top bar's arrow and system Back; no arrow of its own
    if (pdf) { PdfViewer(slug, d?.optString("title").orEmpty(), onBack = { pdf = false }); return }
    Column(modifier.fillMaxSize().imePadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp)) {
            Text(d?.optString("title") ?: "…", color = Mc.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        error?.let { Text(it, color = Mc.Bad, modifier = Modifier.padding(16.dp)) }
        val doc = d ?: return@Column
        if (doc.optString("kind") == "checklist") Checklist(slug, doc, ::post) { tick++ }
        else DocText(slug, doc, ::post, ::saveText, onPdf = { pdf = true }, onChanged = { tick++ })
    }
}

internal fun shrinkJpeg(ctx: Context, uri: Uri): ByteArray {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1600) sample *= 2
    val bmp = ctx.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        ?: throw IllegalArgumentException("Not a picture")
    val scale = minOf(1f, 1600f / maxOf(bmp.width, bmp.height))
    val out = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
    return ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
}

@Composable
private fun Checklist(slug: String, doc: JSONObject, post: (String, JSONObject, String?, ((JSONObject) -> Unit)?) -> kotlinx.coroutines.Job, refresh: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val blocks = doc.optJSONArray("blocks").objs()
    val items = doc.optJSONObject("items") ?: JSONObject()
    val comments = doc.optJSONArray("comments").objs()
    val total = blocks.count { it.optString("t") == "item" }
    val done = blocks.count { it.optString("t") == "item" && items.optJSONObject(it.optInt("id").toString())?.optString("status") in setOf("pass", "fail", "skip") }
    val failed = blocks.count { it.optString("t") == "item" && items.optJSONObject(it.optInt("id").toString())?.optString("status") == "fail" }
    var shotFor by remember { mutableStateOf<Int?>(null) }
    var commentsFor by rememberSaveable { mutableStateOf<Int?>(null) }
    var viewShots by remember { mutableStateOf<List<String>?>(null) }
    val camFile = remember { File(ctx.cacheDir, "shot.jpg") }

    fun upload(uri: Uri) {
        val id = shotFor ?: return
        Toast.makeText(ctx, "Adding screenshot…", Toast.LENGTH_SHORT).show()
        shotFor = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Api.bytes(ctx, "/api/docs/$slug/item/$id/shot", shrinkJpeg(ctx, uri), "image/jpeg") }
                refresh()
            } catch (e: Exception) { Toast.makeText(ctx, e.message, Toast.LENGTH_LONG).show() }
        }
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(::upload) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) upload(FileProvider.getUriForFile(ctx, ctx.packageName + ".files", camFile))
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        McCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$done of $total done", color = Mc.Text, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (failed > 0) Text("$failed failed", color = Mc.Warn, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Progress(done, total)
        }
        blocks.forEach { b ->
            when (b.optString("t")) {
                "h" -> Text(plain(b.optString("text")), color = Mc.Text, fontSize = if (b.optInt("level") <= 2) 19.sp else 16.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
                "p" -> Text(plain(b.optString("text")), color = Mc.Muted, fontSize = 14.sp)
                else -> {
                    val id = b.optInt("id")
                    val it = items.optJSONObject(id.toString()) ?: JSONObject()
                    ItemRow(id, plain(b.optString("text")), it, comments.count { c -> c.optInt("item", -1) == id },
                        setStatus = { s ->
                            val next = if (s == it.optString("status")) "" else s
                            post("/item/$id", JSONObject().put("status", next), null) { dd -> itemOf(dd, id).put("status", next) }
                        },
                        saveNote = { n -> post("/item/$id", JSONObject().put("note", n), null) { dd -> itemOf(dd, id).put("note", n) } },
                        onShot = { shotFor = id }, onShots = { viewShots = it.optJSONArray("shots")?.let { a -> (0 until a.length()).map(a::getString) } },
                        onComments = { commentsFor = id })
                }
            }
        }
        var finishing by remember { mutableStateOf(false) }
        Button(enabled = !finishing, onClick = {
            finishing = true
            post("/finish", JSONObject(), "Sent to Claude", null).invokeOnCompletion { finishing = false }
        }, shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
            modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp).heightIn(min = 52.dp).mcTag("mc-docs-finish-send")) { Text("Finish and send to Claude", fontSize = 16.sp) }
    }

    shotFor?.let {
        AlertDialog(modifier = Modifier.mcTag("mc-dialog-add-screenshot"), onDismissRequest = { shotFor = null }, containerColor = Mc.Card, title = { Text("Add a screenshot") },
            confirmButton = {
                TextButton(modifier = Modifier.mcTag("mc-docs-shot-camera"), onClick = { camera.launch(FileProvider.getUriForFile(ctx, ctx.packageName + ".files", camFile)) }) { Text("Camera") }
            },
            dismissButton = {
                TextButton(modifier = Modifier.mcTag("mc-docs-shot-gallery"), onClick = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("Gallery") }
            })
    }
    viewShots?.let { files ->
        AlertDialog(modifier = Modifier.mcTag("mc-dialog-view-screenshots"), onDismissRequest = { viewShots = null }, containerColor = Mc.Card,
            confirmButton = { TextButton(modifier = Modifier.mcTag("mc-docs-shots-close"), onClick = { viewShots = null }) { Text("Close") } },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                files.forEach { f -> ShotImage(slug, f) } } })
    }
    commentsFor?.let { id ->
        CommentsDialog(comments.filter { it.optInt("item", -1) == id }, onDismiss = { commentsFor = null },
            onAdd = { t -> post("/comment", JSONObject().put("text", t).put("item", id), null) { dd -> addComment(dd, JSONObject().put("text", t).put("item", id)) } },
            onResolve = { c -> post("/comment/$c/resolve", JSONObject(), null) { dd -> resolveComment(dd, c) } })
    }
}

@Composable
private fun ShotImage(slug: String, file: String) {
    val ctx = LocalContext.current
    val img by produceState<ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { runCatching { Api.bytes(ctx, "/api/docs/$slug/shot/$file").let { BitmapFactory.decodeByteArray(it, 0, it.size).asImageBitmap() } }.getOrNull() }
    }
    img?.let { Image(it, null, contentScale = ContentScale.FillWidth, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))) }
        ?: Text("Loading…", color = Mc.Muted)
}

@Composable
private fun ItemRow(id: Int, text: String, it: JSONObject, nComments: Int, setStatus: (String) -> Unit, saveNote: (String) -> Unit,
                    onShot: () -> Unit, onShots: () -> Unit, onComments: () -> Unit) {
    val status = it.optString("status").takeIf { s -> s != "null" } ?: ""
    var note by remember(id, it.optString("note")) { mutableStateOf(it.optString("note")) }
    var noteOpen by remember(id) { mutableStateOf(false) }
    LaunchedEffect(note) {
        if (note != it.optString("note")) { delay(900); saveNote(note) }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row {
            Text("${id + 1}", color = Mc.Muted, fontSize = 15.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(34.dp))
            Text(text, color = Mc.Text, fontSize = 16.sp, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            for ((s, label, fg, bg) in listOf(Quad("pass", "Pass", Mc.Good, Mc.GoodBg), Quad("fail", "Fail", Mc.Bad, Mc.BadBg),
                Quad("skip", "Skip", Mc.Text, Mc.Chip))) {
                val on = status == s
                OutlinedButton(onClick = { setStatus(s); if (s == "fail" && !on) noteOpen = true }, modifier = Modifier.weight(1f).heightIn(min = 46.dp).mcTag(keyedTag("mc-docs-item-status", "$id-$s")), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(12.dp), border = androidx.compose.foundation.BorderStroke(1.dp, if (on) fg else Mc.Border),
                    colors = ButtonDefaults.outlinedButtonColors(containerColor = if (on) bg else Mc.ButtonDark, contentColor = if (on) fg else Mc.Text)) {
                    Text(label, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }
            }
        }
        if (noteOpen || note.isNotBlank() || status == "fail") {
            FieldLabel("Note (what went wrong?)")
            OutlinedTextField(value = note, onValueChange = { v -> note = v }, placeholder = { Text("e.g. the button does nothing") },
                modifier = Modifier.fillMaxWidth().mcTag("mc-docs-note"), minLines = 1, maxLines = 5)
        }
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 8.dp)) {
            val nShots = it.optJSONArray("shots")?.length() ?: 0
            SmallButton(if (nShots > 0) "$nShots screenshot${if (nShots > 1) "s" else ""}" else "+ Screenshot", keyedTag("mc-docs-item-shots", id.toString())) { if (nShots > 0) onShots() else onShot() }
            if (nShots > 0) SmallButton("+", keyedTag("mc-docs-item-add-shot", id.toString())) { onShot() }
            SmallButton(if (nComments > 0) "$nComments comment${if (nComments > 1) "s" else ""}" else "Comment", keyedTag("mc-docs-item-comments", id.toString()), onComments)
            if (!noteOpen && note.isBlank() && status != "fail") SmallButton("Note", keyedTag("mc-docs-item-note", id.toString())) { noteOpen = true }
        }
        HorizontalDivider(color = Mc.Border, modifier = Modifier.padding(top = 10.dp))
    }
}

private data class Quad(val a: String, val b: String, val c: Color, val d: Color)

@Composable
private fun SmallButton(text: String, tag: String, onClick: () -> Unit) =
    OutlinedButton(onClick = onClick, modifier = Modifier.mcTag(tag), shape = RoundedCornerShape(12.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Mc.Border),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = Mc.ButtonDark, contentColor = Mc.Text)) { Text(text, fontSize = 14.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }

@Composable
private fun CommentsDialog(list: List<JSONObject>, onDismiss: () -> Unit, onAdd: (String) -> Unit, onResolve: (String) -> Unit, title: String = "Comments") {
    var text by rememberSaveable { mutableStateOf("") }
    AlertDialog(modifier = Modifier.mcTag("mc-dialog-picker"), onDismissRequest = onDismiss, containerColor = Mc.Card, title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                list.forEach { c ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(c.optString("text"), color = if (c.optBoolean("resolved")) Mc.Muted else Mc.Text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        if (!c.optBoolean("resolved")) TextButton(modifier = Modifier.mcTag(keyedTag("mc-docs-comment-done", c.optString("id"))), onClick = { onResolve(c.optString("id")) }) { Text("Done") }
                    }
                }
                FieldLabel("Add a comment")
                OutlinedTextField(value = text, onValueChange = { text = it }, placeholder = { Text("e.g. this step is unclear") }, modifier = Modifier.fillMaxWidth().mcTag("mc-docs-comment"))
            }
        },
        confirmButton = { TextButton(modifier = Modifier.mcTag("mc-docs-comment-add"), enabled = text.isNotBlank(), onClick = { onAdd(text.trim()); text = "" }) { Text("Add") } },
        dismissButton = { TextButton(modifier = Modifier.mcTag("mc-docs-comments-close"), onClick = onDismiss) { Text("Close") } })
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ColumnScope.DocText(slug: String, doc: JSONObject, post: (String, JSONObject, String?, ((JSONObject) -> Unit)?) -> kotlinx.coroutines.Job,
                    save: suspend (String) -> String?, onPdf: () -> Unit, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val kind = doc.optString("kind")
    val text = doc.optString("text")
    val lines = text.lines()
    val comments = doc.optJSONArray("comments").objs()
    val owner = doc.optJSONObject("owner")
    val unsent = doc.optInt("unsent")
    var draft by remember(slug) { mutableStateOf(DocDraft.parse(docDrafts(ctx).getString(slug, null))) }
    val editing = draft != null
    fun edit(d: DocDraft?) { draft = d; keepDocDraft(ctx, slug, d) }
    val scope = rememberCoroutineScope()
    var saving by remember(slug) { mutableStateOf(false) }
    var saveError by remember(slug) { mutableStateOf<String?>(null) }
    var lineFor by rememberSaveable { mutableStateOf<Int?>(null) }
    var starting by remember { mutableStateOf(false) }

    Column(Modifier.padding(horizontal = 16.dp, vertical = 2.dp)) {
        OwnerLine(owner)
        if (kind == "skola" && !doc.optBoolean("has_pdf") && doc.optString("pdf_failed").isNotBlank())
            Text("PDF failed (${doc.optString("file")}): ${doc.optString("pdf_failed")}. The review is below.", color = Mc.Warn, fontSize = 13.sp)
    }
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        if (editing) {
            SmallButton(if (saving) "Saving…" else "Save", "mc-docs-save") {
                val text = draft?.text
                if (!saving && text != null) {
                    saving = true; saveError = null
                    scope.launch {
                        saveError = save(text)
                        saving = false
                        if (saveError == null) edit(null)
                    }
                }
            }
            SmallButton("Cancel", "mc-docs-cancel") { if (!saving) { saveError = null; edit(null) } }
        } else {
            if (kind == "skola" && doc.optBoolean("has_pdf")) SmallButton("Open PDF", "mc-docs-open-pdf", onPdf)
            if (kind == "doc") SmallButton("Edit", "mc-docs-edit") { edit(DocDraft(text, text)) }
            if (kind == "plan" && doc.optJSONObject("gate") != null) { /* his decision goes through Approve / Reject below; the comments travel with a reject */ }
            else if (ownerReachable(owner)) {
                val who = owner?.optString("title").orEmpty().take(22)
                SmallButton(if (unsent > 0) "Send $unsent to $who" else "Send to session", "mc-docs-send") {
                    if (unsent == 0 && !doc.optBoolean("edited")) Toast.makeText(ctx, "Long-press a line to add a comment first", Toast.LENGTH_SHORT).show()
                    else post("/send", JSONObject(), "Sent to the session: it gets all your new comments as one message") { dd ->
                        dd.put("unsent", 0).put("edited", false)
                        dd.optJSONArray("comments")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.takeIf { c -> !c.optBoolean("resolved") && c.optDouble("sent", 0.0) == 0.0 }?.put("sent", System.currentTimeMillis() / 1000.0) }
                    }
                }
            } else SmallButton(if (unsent > 0) "Start a session ($unsent)" else "Start a session", "mc-docs-start-session") {
                if (unsent == 0) Toast.makeText(ctx, "Long-press a line to add a comment first", Toast.LENGTH_SHORT).show() else starting = true
            }
        }
    }
    draft?.let { d ->
        saveError?.let { Text("Not saved: $it", color = Mc.Bad, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp).mcTag("mc-docs-save-error")) }
        if (d.base != text && !saving) Text("The document changed after you started editing. Save replaces the newer text.", color = Mc.Warn, fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 16.dp))
        OutlinedTextField(value = d.text, onValueChange = { edit(d.copy(text = it)) }, readOnly = saving, textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = Mc.Text),
            modifier = Modifier.fillMaxSize().padding(16.dp).mcTag("mc-docs-editor"))
        return
    }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Long-press a line to comment on it." + if (kind == "plan") " Comments go to Claude when you reject the plan." else "", color = Mc.Muted, fontSize = 13.sp,
            modifier = Modifier.padding(bottom = 8.dp))
        lines.forEachIndexed { i, l ->
            val h = Regex("^(#{1,6})\\s+(.*)").find(l)
            val shown = h?.groupValues?.get(2) ?: l.replace(Regex("^\\s*[-*] "), "•  ").replace("**", "")
            Text(shown.ifEmpty { " " }, color = Mc.Text,
                fontSize = when (h?.groupValues?.get(1)?.length) { 1 -> 22.sp; 2 -> 19.sp; null -> 15.sp; else -> 16.sp },
                fontWeight = if (h != null) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.fillMaxWidth().mcTag(keyedTag("mc-docs-line", "$i")).combinedClickable(onClick = {}, onLongClick = { lineFor = i }).padding(vertical = 2.dp))
            comments.filter { it.optInt("line", -1) == i && !it.optBoolean("resolved") }.forEach { c ->
                val sent = c.optDouble("sent", 0.0) > 0
                Text("💬 ${c.optString("text")}" + if (sent) "  · sent" else "", color = if (sent) Mc.Muted else Mc.Warn, fontSize = 13.sp,
                    modifier = Modifier.padding(start = 12.dp, bottom = 4.dp).mcTag(keyedTag("mc-docs-comment", "$i")).clickable { lineFor = i })
            }
        }
    }
    if (kind == "plan") PlanBar(slug, doc, onChanged = onChanged)
    lineFor?.let { i ->
        CommentsDialog(comments.filter { it.optInt("line", -1) == i }, onDismiss = { lineFor = null }, title = "Line ${i + 1}",
            onAdd = { t -> post("/comment", JSONObject().put("text", t).put("line", i), null) { dd -> addComment(dd, JSONObject().put("text", t).put("line", i)); dd.put("unsent", dd.optInt("unsent") + 1) } },
            onResolve = { c -> post("/comment/$c/resolve", JSONObject(), null) { dd -> resolveComment(dd, c) } })
    }
    if (starting) StartSessionDialog(slug, doc) { started -> starting = false; if (started) onChanged() }
}
