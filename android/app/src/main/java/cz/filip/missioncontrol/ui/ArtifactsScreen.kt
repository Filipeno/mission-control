package cz.filip.missioncontrol.ui

import android.content.ContentValues
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.WebSettings
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import cz.filip.missioncontrol.data.ArtifactMeta
import cz.filip.missioncontrol.data.DeskResult
import cz.filip.missioncontrol.data.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File

/*
 * Artifacts of one chat (FEATURE-SPECS #4): list -> preview, version picker,
 * download (MediaStore Downloads) and share/open intents via the FileProvider.
 * HTML previews in a sandboxed WebView: opaque origin (null base URL, so never
 * same-origin), scripts allowed, no file/content access, no DOM storage, and
 * NO network by default - every http(s)/ws request is intercepted and emptied,
 * and a CSP meta (default-src 'none') is injected. Only when the daemon marks
 * the artifact network_allowed may Filip flip the per-preview network switch
 * (default off, resets per artifact/version); the origin stays opaque either way.
 * Markdown/diff/code/image render natively; pdf/other offer download/share.
 */

private const val MAX_PREVIEW_CHARS = 512 * 1024

fun artifactSizeText(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KiB"
    else -> String.format(java.util.Locale.US, "%.1f MiB", bytes / (1024.0 * 1024))
}

private fun safeFilename(meta: ArtifactMeta): String {
    val cleaned = meta.filename.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim(' ', '.')
    return cleaned.ifBlank { "artifact-${meta.id}" }.take(120)
}

@Composable
fun ArtifactsScreen(chatId: String, chatTitle: String, onBack: () -> Unit,
                    onLoggedOut: () -> Unit = {}, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember(chatId) { mutableStateOf<List<ArtifactMeta>?>(null) }
    var error by remember(chatId) { mutableStateOf<String?>(null) }
    var refreshing by remember(chatId) { mutableStateOf(false) }
    var selected by remember(chatId) { mutableStateOf<ArtifactMeta?>(null) }

    suspend fun load() {
        when (val r = Palette.artifacts(ctx, chatId)) {
            is DeskResult.Ok -> { items = r.value; error = null }
            is DeskResult.NotConfigured -> error = "Artifacts are not set up yet: the Pi has no mc-desk relay configured."
            is DeskResult.Unauthorized -> onLoggedOut()
            is DeskResult.Offline -> error = r.message
            is DeskResult.Cancelled -> error = r.reason
            is DeskResult.Error -> error = r.detail.ifBlank {
                if (r.status == 404) "This Pi/daemon does not offer artifacts yet."
                else "Artifacts not loaded: ${r.code} (${r.status})"
            }
        }
    }
    LaunchedEffect(chatId) { load() }

    val sel = selected
    if (sel != null) {
        ArtifactPreview(sel, onBack = { selected = null }, onLoggedOut = onLoggedOut, modifier = modifier)
        return
    }
    BackHandler(onBack = onBack)
    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.mcTag("mc-artifacts-back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Mc.Accent)
            }
            Column(Modifier.weight(1f)) {
                Text("Artifacts", color = Mc.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                if (chatTitle.isNotBlank()) Text(chatTitle, color = Mc.Muted, fontSize = 13.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (refreshing) CircularProgressIndicator(Modifier.size(22.dp), color = Mc.Accent, strokeWidth = 2.dp)
            else IconButton(onClick = {
                refreshing = true
                scope.launch { load(); refreshing = false }
            }, modifier = Modifier.mcTag("mc-artifacts-refresh")) { Icon(Icons.Filled.Refresh, "Refresh artifacts", tint = Mc.Muted) }
        }
        HorizontalDivider(color = Mc.Border, modifier = Modifier.padding(top = 8.dp))
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            error?.let { McCard { Text(it, color = Mc.Bad, fontSize = 14.sp) } }
            val list = items
            when {
                list == null && error == null -> SkeletonCards()
                list != null && list.isEmpty() && error == null ->
                    Text("No artifacts in this chat yet. Reports, HTML, diffs and images the AI " +
                        "produces will land here, versioned.", color = Mc.Muted, fontSize = 14.sp)
                list != null -> list.forEach { meta ->
                    McCard(onClick = { selected = meta }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(meta.kind.uppercase(), color = Mc.Accent, fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.clip(RoundedCornerShape(50)).background(Mc.NavSelected)
                                    .padding(horizontal = 8.dp, vertical = 3.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("v${meta.version}", color = Mc.Muted, fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold)
                            if (meta.versions.size > 1)
                                Text(" · ${meta.versions.size} versions", color = Mc.Muted, fontSize = 12.sp)
                        }
                        Text(meta.title, color = Mc.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 6.dp))
                        Text(listOf(artifactSizeText(meta.size), meta.mime,
                            meta.updatedAt.take(16).replace('T', ' '))
                            .filter { it.isNotBlank() }.joinToString(" · "),
                            color = Mc.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtifactPreview(meta0: ArtifactMeta, onBack: () -> Unit,
                            onLoggedOut: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var meta by remember(meta0.id) { mutableStateOf(meta0) }
    var version by remember(meta0.id) { mutableStateOf(meta0.version) }
    var bytes by remember(meta0.id) { mutableStateOf<ByteArray?>(null) }
    var loading by remember(meta0.id) { mutableStateOf(true) }
    var error by remember(meta0.id) { mutableStateOf<String?>(null) }
    var busyAction by remember(meta0.id) { mutableStateOf<String?>(null) }   // share|download|open
    var networkOn by remember(meta0.id) { mutableStateOf(false) }            // default: no network

    suspend fun fetch(v: Int): ByteArray? {
        loading = true; error = null
        // Metadata for the picked version first (size/mime/filename of that version).
        when (val m = Palette.artifact(ctx, meta0.id, v, meta0.chatId)) {
            is DeskResult.Ok -> meta = m.value
            is DeskResult.Unauthorized -> { onLoggedOut(); loading = false; return null }
            else -> Unit   // keep list metadata; the byte fetch below is the real test
        }
        val result = when (val r = Palette.download(ctx, meta0.id, v, meta0.chatId)) {
            is DeskResult.Ok -> r.value
            is DeskResult.NotConfigured -> { error = "Artifacts are not set up on the Pi yet."; null }
            is DeskResult.Unauthorized -> { onLoggedOut(); null }
            is DeskResult.Offline -> { error = r.message; null }
            is DeskResult.Cancelled -> { error = r.reason; null }
            is DeskResult.Error -> {
                error = if (r.status == 413) "This artifact is over the 25 MiB cap."
                else r.detail.ifBlank { "Download failed: ${r.code} (${r.status})" }
                null
            }
        }
        bytes = result; loading = false
        return result
    }
    LaunchedEffect(meta0.id, version) { networkOn = false; fetch(version) }
    BackHandler(onBack = onBack)

    suspend fun ensureBytes(): ByteArray? = bytes ?: fetch(version)

    fun shareOrOpen(open: Boolean) {
        if (busyAction != null) return
        busyAction = if (open) "open" else "share"
        scope.launch {
            val data = ensureBytes()
            busyAction = null
            if (data == null) return@launch
            try {
                val file = withContext(Dispatchers.IO) {
                    val dir = File(ctx.cacheDir, "artifacts").apply { mkdirs() }
                    File(dir, safeFilename(meta)).apply { writeBytes(data) }
                }
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
                val intent = if (open) Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, meta.mime)
                else Intent(Intent.ACTION_SEND).setType(meta.mime)
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_SUBJECT, meta.title)
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                ctx.startActivity(Intent.createChooser(intent,
                    if (open) "Open artifact" else "Share artifact"))
            } catch (e: Exception) {
                Toast.makeText(ctx, "No app could take this file: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun download() {
        if (busyAction != null) return
        busyAction = "download"
        scope.launch {
            val data = ensureBytes()
            if (data == null) { busyAction = null; return@launch }
            val name = safeFilename(meta)
            val done = withContext(Dispatchers.IO) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= 29) {
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, name)
                            put(MediaStore.Downloads.MIME_TYPE, meta.mime)
                            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                            put(MediaStore.Downloads.IS_PENDING, 1)
                        }
                        val uri = ctx.contentResolver.insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                            ?: error("Downloads refused the file")
                        ctx.contentResolver.openOutputStream(uri)?.use { it.write(data) }
                            ?: error("Downloads refused the file")
                        values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
                        ctx.contentResolver.update(uri, values, null, null)
                    } else {
                        val dir = File(ctx.cacheDir, "artifacts").apply { mkdirs() }
                        File(dir, name).writeBytes(data)
                    }
                }
            }
            busyAction = null
            Toast.makeText(ctx,
                if (done.isSuccess) "Saved to Downloads: $name"
                else "Download failed: ${done.exceptionOrNull()?.message}",
                Toast.LENGTH_LONG).show()
        }
    }

    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 10.dp),
            verticalAlignment = Alignment.Top) {
            IconButton(onClick = onBack, modifier = Modifier.mcTag("mc-artifacts-detail-back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to artifacts", tint = Mc.Accent)
            }
            Column(Modifier.weight(1f).padding(top = 8.dp)) {
                Text(meta.title, color = Mc.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 22.sp)
                Text("${meta.kind} · ${meta.mime} · ${artifactSizeText(meta.size)} · v$version",
                    color = Mc.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        // Version picker + actions, instant pending feedback on every tap.
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            meta.versionNumbers().forEach { v ->
                val picked = v == version
                Text("v$v", color = if (picked) Mc.OnAccent else Mc.Text, fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(50))
                        .background(if (picked) Mc.Accent else Mc.Chip)
                        .mcTag(keyedTag("mc-artifact-version", "$v")).clickable(enabled = !loading && v != version) { version = v }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                        .semantics { contentDescription = "Version $v" })
            }
            Spacer(Modifier.width(8.dp))
            Button(onClick = { shareOrOpen(open = false) }, enabled = busyAction == null,
                modifier = Modifier.heightIn(min = 44.dp).mcTag("mc-artifact-share"), shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent)) {
                if (busyAction == "share") CircularProgressIndicator(
                    Modifier.size(16.dp), color = Mc.OnAccent, strokeWidth = 2.dp)
                else Icon(Icons.Filled.Share, contentDescription = null, tint = Mc.OnAccent,
                    modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (busyAction == "share") "Preparing…" else "Share", fontSize = 14.sp, maxLines = 1)
            }
            OutlinedButton(onClick = { download() }, enabled = busyAction == null,
                modifier = Modifier.heightIn(min = 44.dp).mcTag("mc-artifact-download"), shape = RoundedCornerShape(12.dp)) {
                if (busyAction == "download") CircularProgressIndicator(
                    Modifier.size(16.dp), color = Mc.Accent, strokeWidth = 2.dp)
                Text(if (busyAction == "download") "Saving…" else "Download", fontSize = 14.sp, maxLines = 1)
            }
            OutlinedButton(onClick = { shareOrOpen(open = true) }, enabled = busyAction == null,
                modifier = Modifier.heightIn(min = 44.dp).mcTag("mc-artifact-open"), shape = RoundedCornerShape(12.dp)) {
                Text(if (busyAction == "open") "Opening…" else "Open with…", fontSize = 14.sp, maxLines = 1)
            }
        }
        if (meta.kind == "html") Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Network", color = Mc.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(if (meta.networkAllowed)
                    "Off by default. On lets this preview load https resources; it stays sandboxed."
                else "Off. This artifact may not use the network.",
                    color = Mc.Muted, fontSize = 12.sp)
            }
            Switch(checked = networkOn, enabled = meta.networkAllowed,
                onCheckedChange = { networkOn = it }, modifier = Modifier.mcTag("mc-artifact-network"))
        }
        HorizontalDivider(color = Mc.Border, modifier = Modifier.padding(top = 8.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val data = bytes
            when {
                loading -> Column(Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Mc.Accent)
                    Text("Loading v$version…", color = Mc.Muted, fontSize = 14.sp,
                        modifier = Modifier.padding(top = 10.dp))
                }
                error != null -> Column(Modifier.fillMaxSize().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    McCard { Text(error ?: "", color = Mc.Bad, fontSize = 14.sp) }
                    OutlinedButton(onClick = { scope.launch { fetch(version) } }, modifier = Modifier.mcTag("mc-artifact-retry")) { Text("Retry") }
                }
                data != null -> key(meta.id, version) {
                    ArtifactBody(meta, data, networkOn)
                }
            }
        }
    }
}

@Composable
private fun ArtifactBody(meta: ArtifactMeta, data: ByteArray, networkOn: Boolean) {
    when (meta.kind) {
        "html" -> key(networkOn) { SandboxedHtml(data.toString(Charsets.UTF_8), networkOn) }
        "image" -> {
            val bitmap = remember(meta.id, meta.version, data.size) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 4096 || bounds.outHeight / sample > 4096) sample *= 2
                BitmapFactory.decodeByteArray(data, 0, data.size,
                    BitmapFactory.Options().apply { inSampleSize = sample })
            }
            if (bitmap == null) PreviewNote("This image could not be decoded. Download or share it instead.")
            else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
                Image(bitmap.asImageBitmap(), contentDescription = meta.title,
                    modifier = Modifier.fillMaxWidth())
            }
        }
        "md" -> MarkdownPreview(previewText(data))
        "diff" -> DiffPreview(previewText(data))
        "code", "text", "table" -> MonoPreview(previewText(data))
        else -> PreviewNote("No preview for ${meta.kind} (${meta.mime}). " +
            "Use Download, Share or Open with… above.")
    }
}

private fun previewText(data: ByteArray): String {
    val text = data.toString(Charsets.UTF_8)
    return if (text.length > MAX_PREVIEW_CHARS)
        text.take(MAX_PREVIEW_CHARS) + "\n\n… preview truncated; download for the full file."
    else text
}

@Composable
private fun PreviewNote(text: String) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        McCard { Text(text, color = Mc.Muted, fontSize = 14.sp) }
    }
}

/**
 * Sandboxed HTML: opaque origin (null base URL), scripts on, file/content access off,
 * no storage, no navigation out, network intercepted away unless [networkOn].
 * A CSP meta is injected as the second line of defence.
 */
@Composable
private fun SandboxedHtml(html: String, networkOn: Boolean) {
    val wrapped = remember(html, networkOn) {
        val csp = if (networkOn)
            "default-src 'none'; script-src 'unsafe-inline' https:; style-src 'unsafe-inline' https:; " +
                "img-src data: blob: https:; font-src data: https:; connect-src https: wss:; " +
                "media-src data: blob: https:; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'"
        else
            "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; " +
                "img-src data: blob:; font-src data:; media-src data: blob:; connect-src 'none'; " +
                "frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'"
        val meta = "<meta http-equiv=\"Content-Security-Policy\" content=\"$csp\">" +
            "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
        val head = Regex("(?i)<head[^>]*>").find(html)
        if (head != null) html.replaceRange(head.range.last + 1, head.range.last + 1, meta)
        else "<!DOCTYPE html><html><head>$meta</head><body>$html</body></html>"
    }
    var webView by remember { mutableStateOf<WebView?>(null) }
    DisposableEffect(Unit) {
        onDispose { webView?.apply { stopLoading(); destroy() }; webView = null }
    }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            WebView(context).apply {
                webView = this
                settings.javaScriptEnabled = true            // allow-scripts, never same-origin
                settings.domStorageEnabled = false
                settings.databaseEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                @Suppress("DEPRECATION")
                settings.allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                settings.allowUniversalAccessFromFileURLs = false
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                settings.setSupportMultipleWindows(false)
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.safeBrowsingEnabled = true
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?, request: WebResourceRequest?,
                    ): WebResourceResponse? {
                        val scheme = request?.url?.scheme?.lowercase() ?: return empty()
                        return when {
                            scheme in setOf("data", "blob", "about") -> null
                            networkOn && scheme in setOf("https", "wss") -> null
                            else -> empty()                  // no network by default, no file/content ever
                        }
                    }
                    override fun shouldOverrideUrlLoading(
                        view: WebView?, request: WebResourceRequest?,
                    ): Boolean = true                       // never navigate out of the sandbox
                    private fun empty() = WebResourceResponse(
                        "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                // Null base URL = opaque origin: no same-origin access to anything.
                loadDataWithBaseURL(null, wrapped, "text/html", "utf-8", null)
            }
        },
    )
}

@Composable
private fun MonoPreview(text: String) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .horizontalScroll(rememberScrollState()).padding(14.dp)) {
        Text(text, color = Mc.Text, fontSize = 13.sp, fontFamily = FontFamily.Monospace,
            lineHeight = 18.sp, softWrap = false)
    }
}

@Composable
private fun DiffPreview(text: String) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .horizontalScroll(rememberScrollState()).padding(14.dp)) {
        text.lineSequence().forEach { line ->
            val (color, bg) = when {
                line.startsWith("@@") -> Mc.Accent to Mc.NavSelected
                line.startsWith("+") && !line.startsWith("+++") -> Mc.Good to Mc.GoodBg
                line.startsWith("-") && !line.startsWith("---") -> Mc.Bad to Mc.BadBg
                line.startsWith("diff ") || line.startsWith("index ") ||
                    line.startsWith("+++") || line.startsWith("---") -> Mc.Muted to Mc.Chip
                else -> Mc.Text to Mc.Bg
            }
            Text(line.ifEmpty { " " }, color = color, fontSize = 13.sp,
                fontFamily = FontFamily.Monospace, lineHeight = 18.sp, softWrap = false,
                modifier = Modifier.fillMaxWidth().background(bg).padding(horizontal = 4.dp))
        }
    }
}

/** Small native Markdown renderer: headings, bullets, quotes, code fences, **bold**, `code`. */
@Composable
private fun MarkdownPreview(text: String) {
    // Parse first (pure), render second: no composable calls hide in local functions.
    val blocks = remember(text) {
        val out = mutableListOf<Pair<String, String>>()   // kind to text
        var inCode = false
        val code = StringBuilder()
        for (raw in text.lineSequence()) {
            val line = raw.trimEnd()
            when {
                line.trimStart().startsWith("```") -> {
                    if (inCode) { out += "code" to code.toString().trimEnd('\n'); code.clear(); inCode = false }
                    else inCode = true
                }
                inCode -> code.appendLine(line)
                line.isBlank() -> out += "blank" to ""
                line.startsWith("# ") -> out += "h1" to line.drop(2)
                line.startsWith("## ") -> out += "h2" to line.drop(3)
                line.startsWith("### ") -> out += "h3" to line.drop(4)
                line.trimStart().startsWith("- ") || line.trimStart().startsWith("* ") ->
                    out += "bullet" to line.trimStart().drop(2)
                Regex("^\\s*\\d+[.)]\\s+").containsMatchIn(line) -> out += "p" to line.trimStart()
                line.trimStart().startsWith("> ") -> out += "quote" to line.trimStart().drop(2)
                line.trim() == "---" || line.trim() == "***" -> out += "rule" to ""
                else -> out += "p" to line
            }
        }
        if (code.isNotEmpty()) out += "code" to code.toString().trimEnd('\n')
        out
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEach { (kind, line) ->
            when (kind) {
                "code" -> Text(line, color = Mc.Text, fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace, lineHeight = 18.sp,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(Mc.Chip).padding(10.dp))
                "blank" -> Spacer(Modifier.height(4.dp))
                "h1" -> Text(inlineMd(line), color = Mc.Text,
                    fontSize = 22.sp, fontWeight = FontWeight.Bold, lineHeight = 27.sp)
                "h2" -> Text(inlineMd(line), color = Mc.Text,
                    fontSize = 18.sp, fontWeight = FontWeight.Bold, lineHeight = 23.sp,
                    modifier = Modifier.padding(top = 8.dp))
                "h3" -> Text(inlineMd(line), color = Mc.Text,
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 21.sp,
                    modifier = Modifier.padding(top = 6.dp))
                "bullet" -> Row { Text("•  ", color = Mc.Accent, fontSize = 15.sp)
                    Text(inlineMd(line), color = Mc.Text, fontSize = 15.sp, lineHeight = 21.sp) }
                "quote" -> Text(inlineMd(line), color = Mc.Muted, fontSize = 15.sp,
                    lineHeight = 21.sp,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Mc.Chip)
                        .padding(horizontal = 10.dp, vertical = 6.dp))
                "rule" -> HorizontalDivider(color = Mc.Border)
                else -> Text(inlineMd(line), color = Mc.Text, fontSize = 15.sp, lineHeight = 21.sp)
            }
        }
    }
}

private fun inlineMd(text: String): AnnotatedString = buildAnnotatedString {
    var rest = text
    val pattern = Regex("(\\*\\*.+?\\*\\*|`[^`]+`)")
    while (rest.isNotEmpty()) {
        val m = pattern.find(rest)
        if (m == null) { append(rest); break }
        append(rest.substring(0, m.range.first))
        val token = m.value
        if (token.startsWith("**")) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
            append(token.removeSurrounding("**"))
        } else withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) {
            append(token.removeSurrounding("`"))
        }
        rest = rest.substring(m.range.last + 1)
    }
}
