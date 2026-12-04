package com.saleh.videodownloader

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

sealed class EngineState {
    data object Loading : EngineState()
    data object Ready : EngineState()
    data class Failed(val message: String) : EngineState()
}

class App : Application() {

    companion object {
        const val CHANNEL_ID = "downloads"
        val engine = MutableStateFlow<EngineState>(EngineState.Loading)
        val engineStatus = MutableStateFlow("")
        lateinit var instance: App
            private set
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        instance = this
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
        )
        scope.launch { startEngine() }
    }

    private fun startEngine() {
        try {
            YoutubeDL.init(this)
            FFmpeg.init(this)
            engine.value = EngineState.Ready
        } catch (t: Throwable) {
            engine.value = EngineState.Failed(t.message ?: t.toString())
            return
        }
        // YouTube changes often: keep the download engine (yt-dlp) fresh, at most once a day.
        val prefs = getSharedPreferences("app", Context.MODE_PRIVATE)
        val last = prefs.getLong("last_update", 0L)
        if (System.currentTimeMillis() - last > 24L * 60 * 60 * 1000) {
            updateEngine()
        } else {
            engineStatus.value = "Engine ${YoutubeDL.version(this) ?: ""}"
        }
    }

    /** Downloads the newest yt-dlp. Returns a short status text. */
    fun updateEngine(): String {
        engineStatus.value = "Updating engine…"
        val text = try {
            val status = YoutubeDL.updateYoutubeDL(this, YoutubeDL.UpdateChannel.STABLE)
            getSharedPreferences("app", Context.MODE_PRIVATE).edit()
                .putLong("last_update", System.currentTimeMillis()).apply()
            val v = YoutubeDL.version(this) ?: ""
            if (status == YoutubeDL.UpdateStatus.DONE) "Engine updated to $v" else "Engine up to date ($v)"
        } catch (t: Throwable) {
            "Engine update failed (will retry later)"
        }
        engineStatus.value = text
        return text
    }
}
