package com.saleh.videodownloader

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File

sealed class Dl {
    data object Idle : Dl()
    data class Running(val title: String, val percent: Float, val eta: Long) : Dl()
    data class Processing(val title: String) : Dl()
    data class Done(val title: String, val uri: Uri, val mime: String, val fileName: String) : Dl()
    data class Failed(val message: String) : Dl()
    data object Cancelled : Dl()
}

class DownloadService : Service() {

    companion object {
        val state = MutableStateFlow<Dl>(Dl.Idle)
        private const val NOTIF_PROGRESS = 1
        private const val NOTIF_DONE = 2
        private const val PROCESS_ID = "main-download"
        private const val ACTION_CANCEL = "cancel"

        fun start(ctx: Context, url: String, choice: String, title: String, audio: Boolean) {
            val i = Intent(ctx, DownloadService::class.java)
                .putExtra("url", url).putExtra("choice", choice)
                .putExtra("title", title).putExtra("audio", audio)
            ctx.startForegroundService(i)
        }

        fun cancel() {
            YoutubeDL.destroyProcessById(PROCESS_ID)
        }

        val isBusy get() = state.value is Dl.Running || state.value is Dl.Processing
    }

    private var job: Job? = null
    private val nm by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            cancel(); return START_NOT_STICKY
        }
        val url = intent?.getStringExtra("url")
        val choice = intent?.getStringExtra("choice") ?: "best"
        val title = intent?.getStringExtra("title") ?: "Video"
        val audio = intent?.getBooleanExtra("audio", false) ?: false

        ServiceCompat.startForeground(
            this, NOTIF_PROGRESS, progressNotification(title, -1f),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
        if (url == null || job?.isActive == true) return START_NOT_STICKY

        state.value = Dl.Running(title, 0f, -1)
        job = App.instance.scope.launch {
            val result = runDownload(url, choice, title, audio)
            state.value = result
            ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            notifyResult(result)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun runDownload(url: String, choice: String, title: String, audio: Boolean): Dl {
        val work = File(cacheDir, "dl").apply { deleteRecursively(); mkdirs() }
        try {
            val req = YoutubeDLRequest(url)
            req.addOption("--no-playlist")
            req.addOption("--no-mtime")
            req.addOption("--newline")
            req.addOption("-o", "${work.absolutePath}/%(title).120B [%(id)s].%(ext)s")
            for ((k, v) in Formats.options(choice)) if (v == null) req.addOption(k) else req.addOption(k, v)

            var lastUpdate = 0L
            YoutubeDL.execute(req, PROCESS_ID) { progress, eta, line ->
                val now = System.currentTimeMillis()
                val post = line.contains("[Merger]") || line.contains("[ExtractAudio]") ||
                    line.contains("[VideoConvertor]") || line.contains("[FixupM")
                if (post) {
                    state.value = Dl.Processing(title)
                } else if (now - lastUpdate > 400) {
                    lastUpdate = now
                    state.value = Dl.Running(title, progress, eta)
                    nm.notify(NOTIF_PROGRESS, progressNotification(title, progress))
                }
            }

            val file = work.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
                ?.maxByOrNull { it.length() }
                ?: return Dl.Failed("Download finished but no file was produced.")
            state.value = Dl.Processing(title)
            val (uri, mime) = saveToGallery(file, audio)
            return Dl.Done(title, uri, mime, file.name)
        } catch (e: YoutubeDL.CanceledException) {
            return Dl.Cancelled
        } catch (t: Throwable) {
            return if (state.value is Dl.Cancelled || t is InterruptedException) Dl.Cancelled
            else Dl.Failed(Formats.friendlyError(t.message))
        } finally {
            work.deleteRecursively()
        }
    }

    /** Copies the finished file into Movies/ or Music/ "Saleh Downloader" so it shows in the gallery. */
    private fun saveToGallery(file: File, audio: Boolean): Pair<Uri, String> {
        val ext = file.extension.lowercase()
        val mime = when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "webm" -> if (audio) "audio/webm" else "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "mp3" -> "audio/mpeg"
            "m4a", "aac" -> "audio/mp4"
            "opus", "ogg" -> "audio/ogg"
            else -> "application/octet-stream"
        }
        val isAudio = audio || mime.startsWith("audio/")
        val isVideo = mime.startsWith("video/")
        val collection = when {
            isAudio -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            isVideo -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val folder = when {
            isAudio -> Environment.DIRECTORY_MUSIC
            isVideo -> Environment.DIRECTORY_MOVIES
            else -> Environment.DIRECTORY_DOWNLOADS
        } + "/Saleh Downloader"

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = contentResolver
        val uri = resolver.insert(collection, values) ?: error("Couldn't create the file in your gallery.")
        try {
            resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 16) } }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
        return uri to mime
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun progressNotification(title: String, progress: Float): Notification {
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, App.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(if (progress >= 0) "Downloading… ${progress.toInt()}%" else "Starting…")
            .setProgress(100, progress.coerceAtLeast(0f).toInt(), progress < 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent())
            .addAction(0, getString(R.string.cancel), cancel)
            .build()
    }

    private fun notifyResult(r: Dl) {
        val b = NotificationCompat.Builder(this, App.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setAutoCancel(true)
        when (r) {
            is Dl.Done -> {
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(r.uri, r.mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                b.setContentTitle("Saved ✓").setContentText(r.title)
                    .setContentIntent(PendingIntent.getActivity(this, 2, view, PendingIntent.FLAG_IMMUTABLE))
            }
            is Dl.Failed -> b.setContentTitle("Download failed").setContentText(r.message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(r.message))
                .setContentIntent(openAppIntent())
            else -> return
        }
        nm.notify(NOTIF_DONE, b.build())
    }
}
