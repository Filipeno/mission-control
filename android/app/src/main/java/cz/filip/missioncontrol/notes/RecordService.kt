package cz.filip.missioncontrol.notes

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import cz.filip.missioncontrol.MainActivity
import cz.filip.missioncontrol.R
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class RecordStatus {
    IDLE,
    RECORDING,
    PAUSED,
}

object RecordState {
    var status by mutableStateOf(RecordStatus.IDLE)
    var elapsedMs by mutableLongStateOf(0L)
    var subject by mutableStateOf("")
    var transcribeMode by mutableStateOf(TranscribeMode.Auto)
    var lastError by mutableStateOf<String?>(null)
}

/**
 * Foreground service that records AAC/m4a mono (48 kbps) so recording continues with the screen off.
 */
class RecordService : Service() {
    companion object {
        private const val NOTIF_ID = 42
        private const val CH_RECORD = "notes_rec"

        const val ACTION_START = "cz.filip.missioncontrol.notes.START"
        const val ACTION_PAUSE = "cz.filip.missioncontrol.notes.PAUSE"
        const val ACTION_RESUME = "cz.filip.missioncontrol.notes.RESUME"
        const val ACTION_STOP = "cz.filip.missioncontrol.notes.STOP"
        const val EXTRA_SUBJECT = "subject"
        const val EXTRA_TRANSCRIBE = "transcribe_mode"

        fun start(c: Context, subject: String = "", transcribeMode: TranscribeMode = TranscribeMode.Auto) {
            val i = Intent(c, RecordService::class.java).setAction(ACTION_START).putExtra(EXTRA_SUBJECT, subject)
                .putExtra(EXTRA_TRANSCRIBE, transcribeMode.id)
            c.startForegroundService(i)
        }

        fun pause(c: Context) {
            c.startService(Intent(c, RecordService::class.java).setAction(ACTION_PAUSE))
        }

        fun resume(c: Context) {
            c.startService(Intent(c, RecordService::class.java).setAction(ACTION_RESUME))
        }

        fun stop(c: Context) {
            c.startService(Intent(c, RecordService::class.java).setAction(ACTION_STOP))
        }

        fun formatElapsed(ms: Long): String {
            val totalSec = (ms / 1000L).coerceAtLeast(0L)
            val h = totalSec / 3600
            val m = (totalSec % 3600) / 60
            val s = totalSec % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var startedAtIso: String = ""
    private var accumulatedMs: Long = 0L
    private var segmentStartMs: Long = 0L
    private var lastNotifSec: Long = -1L

    private val tick = object : Runnable {
        override fun run() {
            if (RecordState.status == RecordStatus.RECORDING) {
                val nowElapsed = accumulatedMs + (SystemClock.elapsedRealtime() - segmentStartMs)
                RecordState.elapsedMs = nowElapsed
                val sec = nowElapsed / 1000L
                if (sec != lastNotifSec) {
                    lastNotifSec = sec
                    updateNotification()
                }
                handler.postDelayed(this, 250L)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CH_RECORD, "Class recording", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (RecordState.status == RecordStatus.IDLE) {
                    startRecording(intent.getStringExtra(EXTRA_SUBJECT).orEmpty(), TranscribeMode.of(intent.getStringExtra(EXTRA_TRANSCRIBE)))
                }
            }
            ACTION_PAUSE -> pauseRecording()
            ACTION_RESUME -> resumeRecording()
            ACTION_STOP -> stopRecordingAndQueue()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        releaseRecorder()
        super.onDestroy()
    }

    private fun startRecording(subj: String, mode: TranscribeMode) {
        RecordState.lastError = null
        RecordState.subject = subj.trim()
        RecordState.transcribeMode = mode
        startedAtIso = NotesTime.nowIsoLocal()

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        val file = File(NotesQueue.recordingsDir(this), "class_$stamp.m4a")
        outputFile = file

        val notif = buildNotification("Recording class · 00:00", paused = false)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        try {
            val mr = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioChannels(1)
            mr.setAudioSamplingRate(44_100)
            mr.setAudioEncodingBitRate(48_000)
            mr.setOutputFile(file.absolutePath)
            mr.prepare()
            mr.start()
            recorder = mr
            accumulatedMs = 0L
            segmentStartMs = SystemClock.elapsedRealtime()
            lastNotifSec = 0L
            RecordState.elapsedMs = 0L
            RecordState.status = RecordStatus.RECORDING
            handler.removeCallbacks(tick)
            handler.postDelayed(tick, 250L)
        } catch (e: Exception) {
            RecordState.lastError = e.message ?: "Failed to start recording"
            RecordState.status = RecordStatus.IDLE
            releaseRecorder()
            runCatching { file.delete() }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun pauseRecording() {
        if (RecordState.status != RecordStatus.RECORDING) return
        runCatching { recorder?.pause() }
        accumulatedMs += SystemClock.elapsedRealtime() - segmentStartMs
        RecordState.elapsedMs = accumulatedMs
        RecordState.status = RecordStatus.PAUSED
        handler.removeCallbacks(tick)
        updateNotification()
    }

    private fun resumeRecording() {
        if (RecordState.status != RecordStatus.PAUSED) return
        runCatching { recorder?.resume() }
        segmentStartMs = SystemClock.elapsedRealtime()
        RecordState.status = RecordStatus.RECORDING
        updateNotification()
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 250L)
    }

    private fun stopRecordingAndQueue() {
        handler.removeCallbacks(tick)
        if (RecordState.status == RecordStatus.RECORDING) {
            accumulatedMs += SystemClock.elapsedRealtime() - segmentStartMs
        }
        val mr = recorder
        recorder = null
        val stopOk = runCatching {
            mr?.stop()
            true
        }.getOrDefault(false)
        runCatching { mr?.release() }

        val file = outputFile
        outputFile = null
        val subj = RecordState.subject
        val recAt = startedAtIso.ifBlank { NotesTime.nowIsoLocal() }

        RecordState.status = RecordStatus.IDLE
        RecordState.elapsedMs = 0L

        if (stopOk && file != null && file.exists() && file.length() > 0L) {
            NotesQueue.enqueueAndUpload(
                c = this,
                file = file,
                fileName = file.name,
                mimeType = "audio/mp4",
                recordedAt = recAt,
                subject = subj,
                transcribeMode = RecordState.transcribeMode,
            )
        } else {
            runCatching { file?.delete() }
            if (!stopOk) RecordState.lastError = "Recording was too short"
        }

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releaseRecorder() {
        val mr = recorder
        recorder = null
        runCatching { mr?.release() }
    }

    private fun updateNotification() {
        val paused = RecordState.status == RecordStatus.PAUSED
        val label = if (paused) "Paused" else "Recording class"
        val n = buildNotification("$label · ${formatElapsed(RecordState.elapsedMs)}", paused = paused)
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
    }

    private fun buildNotification(text: String, paused: Boolean): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val toggleAction = if (paused) ACTION_RESUME to "Resume" else ACTION_PAUSE to "Pause"
        val togglePi = PendingIntent.getService(
            this,
            101,
            Intent(this, RecordService::class.java).setAction(toggleAction.first),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopPi = PendingIntent.getService(
            this,
            102,
            Intent(this, RecordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CH_RECORD)
            .setSmallIcon(R.drawable.ic_stat_mc)
            .setColor(getColor(R.color.mc_notif))
            .setContentTitle("Mission Control")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp)
            .addAction(Notification.Action.Builder(null, toggleAction.second, togglePi).build())
            .addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
            .build()
    }
}
