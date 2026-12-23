package cz.filip.missioncontrol.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import cz.filip.missioncontrol.notes.MediaImport
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import cz.filip.missioncontrol.notes.NoteUploadItem
import cz.filip.missioncontrol.notes.NotesQueue
import cz.filip.missioncontrol.notes.NotesUploadWorker
import cz.filip.missioncontrol.notes.RecordService
import cz.filip.missioncontrol.notes.RecordState
import cz.filip.missioncontrol.notes.RecordStatus
import cz.filip.missioncontrol.notes.TranscribeMode
import cz.filip.missioncontrol.notes.UploadState

@Composable
fun RecordClassCard(onOpen: () -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { NotesQueue.refresh(ctx) }
    val items = NotesQueue.items
    val status = RecordState.status

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) RecordService.start(ctx)
        else Toast.makeText(ctx, "Microphone permission is needed to record", Toast.LENGTH_LONG).show()
    }

    fun startWithPerm() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            RecordService.start(ctx)
        } else {
            permLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    McCard(onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Label("Class notes")
                if (status != RecordStatus.IDLE) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                        Box(
                            Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(if (status == RecordStatus.RECORDING) Mc.Bad else Mc.Warn)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            RecordService.formatElapsed(RecordState.elapsedMs),
                            color = Mc.Text,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            if (status == RecordStatus.RECORDING) "Recording" else "Paused",
                            color = Mc.Muted,
                            fontSize = 14.sp,
                        )
                    }
                } else {
                    Text(
                        "Record class",
                        color = Mc.Text,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    val summary = queueSummary(items)
                    if (summary != null) {
                        Text(summary, color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
            if (status == RecordStatus.IDLE) {
                Button(modifier = Modifier.mcTag("mc-record-card-start"), 
                    onClick = { startWithPerm() },
                    colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text("Record", fontWeight = FontWeight.SemiBold)
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(modifier = Modifier.mcTag("mc-record-card-pause"), 
                        onClick = {
                            if (status == RecordStatus.RECORDING) RecordService.pause(ctx)
                            else RecordService.resume(ctx)
                        },
                        colors = ButtonDefaults.outlinedButtonColors(containerColor = Mc.ButtonDark, contentColor = Mc.Text),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(if (status == RecordStatus.RECORDING) "Pause" else "Resume")
                    }
                    Button(modifier = Modifier.mcTag("mc-record-card-stop"), 
                        onClick = { RecordService.stop(ctx) },
                        colors = ButtonDefaults.buttonColors(containerColor = Mc.Bad, contentColor = Mc.OnBad),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text("Stop", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

private fun queueSummary(items: List<NoteUploadItem>): String? {
    if (items.isEmpty()) return null
    val queued = items.count { it.state == UploadState.QUEUED || it.state == UploadState.UPLOADING }
    val failed = items.count { it.state == UploadState.FAILED }
    val sent = items.count { it.state == UploadState.SENT }
    val parts = buildList {
        if (queued > 0) add("$queued queued")
        if (failed > 0) add("$failed failed")
        if (sent > 0) add("$sent sent")
    }
    return parts.joinToString(" · ").takeIf { it.isNotBlank() }
}

@Composable
fun RecordClassScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { NotesQueue.refresh(ctx) }
    val items = NotesQueue.items
    val status = RecordState.status
    var subject by remember { mutableStateOf(RecordState.subject) }
    // Every new recording starts on Auto; saveable so rotating or the file picker does not lose the choice.
    var mode by rememberSaveable { mutableStateOf(TranscribeMode.Auto) }
    var modeSheet by rememberSaveable { mutableStateOf(false) }
    var lastStatus by rememberSaveable { mutableStateOf(status) }
    LaunchedEffect(status) {
        if (status != lastStatus && status == RecordStatus.IDLE) mode = TranscribeMode.Auto
        lastStatus = status
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) RecordService.start(ctx, subject, mode)
        else Toast.makeText(ctx, "Microphone permission is needed to record", Toast.LENGTH_LONG).show()
    }

    val scope = rememberCoroutineScope()
    var playingId by remember { mutableStateOf<String?>(null) }
    val player = remember { arrayOfNulls<MediaPlayer>(1) }
    fun stopPlayback() {
        runCatching { player[0]?.release() }
        player[0] = null
        playingId = null
    }
    DisposableEffect(Unit) { onDispose { stopPlayback() } }
    fun play(item: NoteUploadItem) {
        stopPlayback()
        val f = File(item.filePath)
        if (!f.exists()) { Toast.makeText(ctx, "File is gone", Toast.LENGTH_SHORT).show(); return }
        if (item.mimeType.startsWith("video/")) {
            // Video: hand it to the phone's player through the FileProvider.
            runCatching {
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
                ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, item.mimeType)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { Toast.makeText(ctx, "No app can play this video", Toast.LENGTH_SHORT).show() }
            return
        }
        runCatching {
            val mp = MediaPlayer()
            player[0] = mp
            mp.setDataSource(f.absolutePath)
            mp.setOnCompletionListener { stopPlayback() }
            mp.setOnErrorListener { _, _, _ -> stopPlayback(); true }
            mp.prepare()
            mp.start()
            playingId = item.id
        }.onFailure {
            stopPlayback()
            Toast.makeText(ctx, "Cannot play this file", Toast.LENGTH_SHORT).show()
        }
    }

    val addLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) { MediaImport.enqueue(ctx.applicationContext, uri, subject.trim(), mode) }
                mode = TranscribeMode.Auto
                NotesQueue.refresh(ctx)
                Toast.makeText(ctx, "Queued for upload", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(ctx, "Could not add: ${e.message ?: "error"}", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun startWithPerm() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            RecordService.start(ctx, subject, mode)
        } else {
            permLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.mcTag("mc-record-class-back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Mc.Text)
            }
            Header("Record class")
        }

        McCard {
            Label("Recorder")
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(
                            when (status) {
                                RecordStatus.RECORDING -> Mc.Bad
                                RecordStatus.PAUSED -> Mc.Warn
                                RecordStatus.IDLE -> Mc.Idle
                            }
                        )
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    RecordService.formatElapsed(RecordState.elapsedMs),
                    color = Mc.Text,
                    fontSize = 42.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                )
            }
            Text(
                when (status) {
                    RecordStatus.RECORDING -> "Recording · AAC/m4a mono 48 kbps (continues with screen off)"
                    RecordStatus.PAUSED -> "Paused"
                    RecordStatus.IDLE -> "Ready · AAC/m4a mono 48 kbps"
                },
                color = Mc.Muted,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
            RecordState.lastError?.let { err ->
                Text(err, color = Mc.Bad, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = if (status == RecordStatus.IDLE) subject else RecordState.subject,
                onValueChange = { if (status == RecordStatus.IDLE && it.length <= 80) subject = it },
                enabled = status == RecordStatus.IDLE,
                label = { Text("Subject (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().mcTag("mc-record-subject"),
            )
            Spacer(Modifier.height(12.dp))
            TranscribeLine(
                mode = if (status == RecordStatus.IDLE) mode else RecordState.transcribeMode,
                enabled = status == RecordStatus.IDLE,
                onClick = { modeSheet = true },
            )
            Spacer(Modifier.height(14.dp))
            if (status == RecordStatus.IDLE) {
                Button(
                    onClick = { startWithPerm() },
                    colors = ButtonDefaults.buttonColors(containerColor = Mc.Accent, contentColor = Mc.OnAccent),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).mcTag("mc-record-start"),
                ) {
                    Text("Start recording", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = {
                            if (status == RecordStatus.RECORDING) RecordService.pause(ctx)
                            else RecordService.resume(ctx)
                        },
                        colors = ButtonDefaults.outlinedButtonColors(containerColor = Mc.ButtonDark, contentColor = Mc.Text),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp).mcTag("mc-record-pause"), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text(if (status == RecordStatus.RECORDING) "Pause" else "Resume", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    }
                    Button(
                        onClick = { RecordService.stop(ctx) },
                        colors = ButtonDefaults.buttonColors(containerColor = Mc.Bad, contentColor = Mc.OnBad),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp).mcTag("mc-record-stop"), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text("Stop & queue", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
        }

        McCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Label("Upload queue") }
                TextButton(modifier = Modifier.mcTag("mc-record-add-file"), onClick = { addLauncher.launch(arrayOf("audio/*", "video/*")) }) {
                    Text("Add file", color = Mc.Accent)
                }
                if (items.any { it.state == UploadState.QUEUED }) {
                    TextButton(modifier = Modifier.mcTag("mc-record-sync-now"), onClick = { NotesUploadWorker.schedule(ctx) }) {
                        Text("Sync now", color = Mc.Accent)
                    }
                }
            }
            if (items.isEmpty()) {
                Text(
                    "No recordings queued yet. Record a class above or share an audio/video file to Mission Control.",
                    color = Mc.Muted,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            } else {
                items.forEachIndexed { idx, item ->
                    QueueItemRow(
                        item = item,
                        playing = playingId == item.id,
                        onPlay = { if (playingId == item.id) stopPlayback() else play(item) },
                        onRetry = { NotesQueue.retryAndUpload(ctx, item.id) },
                        onRemove = { NotesQueue.store(ctx).remove(item.id, deleteFile = true) },
                    )
                    if (idx < items.lastIndex) HorizontalDivider(color = Mc.Border)
                }
            }
        }
    }
    if (modeSheet) TranscribeSheet(current = mode, onPick = { mode = it }, onClose = { modeSheet = false })
}

/** Closed picker: one line, "Transcribe on" and the current choice. */
@Composable
private fun TranscribeLine(mode: TranscribeMode, enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(1.dp, Mc.Field, shape)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Choose where to transcribe", onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .mcTag("mc-record-transcribe"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Transcribe on", color = if (enabled) Mc.Text else Mc.Muted, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Text(
            if (enabled) "${mode.label} ▾" else mode.label,
            color = if (enabled) Mc.Accent else Mc.Muted,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** Open picker: every choice with its explanation. One tap picks and closes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TranscribeSheet(current: TranscribeMode, onPick: (TranscribeMode) -> Unit, onClose: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheet, containerColor = Mc.Card, modifier = Modifier.mcTag("mc-sheet-transcribe")) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(start = 18.dp, end = 18.dp, bottom = 16.dp),
        ) {
            Text("Transcribe on", color = Mc.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 6.dp))
            TranscribeMode.entries.forEach { m ->
                HorizontalDivider(color = Mc.Border)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = m == current, role = Role.RadioButton) {
                            onPick(m)
                            scope.launch { sheet.hide() }.invokeOnCompletion { onClose() }
                        }
                        .heightIn(min = 62.dp)
                        .padding(vertical = 11.dp)
                        .mcTag(keyedTag("mc-record-transcribe", m.id)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = m == current,
                        onClick = null,
                        colors = RadioButtonDefaults.colors(selectedColor = Mc.Accent, unselectedColor = Mc.Muted),
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(m.label, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(m.detail, color = Mc.Muted, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueItemRow(
    item: NoteUploadItem,
    playing: Boolean,
    onPlay: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
) {
    val (stateText, stateColor) = when (item.state) {
        UploadState.QUEUED -> "queued" to Mc.Warn
        UploadState.UPLOADING -> "uploading" to Mc.Accent
        UploadState.SENT -> "sent" to Mc.Good
        UploadState.FAILED -> "failed" to Mc.Bad
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                item.fileName,
                color = Mc.Text,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                stateText.uppercase(),
                color = stateColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        val meta = listOfNotNull(
            item.subject.takeIf { it.isNotBlank() },
            item.recordedAt.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
        if (meta.isNotBlank()) {
            Text(meta, color = Mc.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(top = 2.dp))
        }
        item.lastError?.let { err ->
            Text(err, color = if (item.state == UploadState.FAILED) Mc.Bad else Mc.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
        }
        val canPlay = item.state != UploadState.SENT && File(item.filePath).exists()
        if (canPlay || item.state == UploadState.FAILED || item.state == UploadState.SENT) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canPlay) {
                    TextButton(modifier = Modifier.mcTag(keyedTag("mc-record-queue-play", item.id.toString())), onClick = onPlay) { Text(if (playing) "Stop" else "Play", color = Mc.Accent) }
                }
                if (item.state == UploadState.FAILED) {
                    TextButton(modifier = Modifier.mcTag(keyedTag("mc-record-queue-retry", item.id.toString())), onClick = onRetry) { Text("Retry", color = Mc.Accent) }
                }
                if (item.state == UploadState.FAILED || item.state == UploadState.SENT) {
                    TextButton(modifier = Modifier.mcTag(keyedTag("mc-record-queue-remove", item.id.toString())), onClick = onRemove) { Text("Remove", color = Mc.Muted) }
                }
            }
        }
    }
}
