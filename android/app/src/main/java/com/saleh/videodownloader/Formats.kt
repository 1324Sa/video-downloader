package com.saleh.videodownloader

import org.json.JSONObject

data class Choice(val id: String, val label: String, val sub: String, val audio: Boolean)

data class VideoMeta(
    val url: String,
    val title: String,
    val thumbnail: String?,
    val site: String?,
    val uploader: String?,
    val duration: String?,
    val choices: List<Choice>,
)

object Formats {
    private val HEIGHTS = listOf(2160, 1440, 1080, 720, 480, 360, 240)
    private val URL_RE = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)

    /** Accepts a bare link or a whole share message ("Watch this! https://…"). */
    fun extractUrl(text: String?): String? =
        text?.let { URL_RE.find(it)?.value?.trimEnd('.', ',', ')', '!', '"', '\'') }

    fun parse(json: String, fallbackUrl: String): VideoMeta {
        var o = JSONObject(json)
        // playlists / multi-video posts: take the first entry
        o.optJSONArray("entries")?.let { if (it.length() > 0) o = it.getJSONObject(0) }

        val heights = mutableSetOf<Int>()
        var hasAudio = false
        val fmts = o.optJSONArray("formats")
        if (fmts != null && fmts.length() > 0) {
            for (i in 0 until fmts.length()) {
                val f = fmts.getJSONObject(i)
                val v = f.optString("vcodec", "")
                val h = f.optInt("height", 0)
                if (v != "none" && h > 0) heights += h
                if (f.optString("acodec", "") != "none") hasAudio = true
            }
        } else {
            o.optInt("height", 0).takeIf { it > 0 }?.let { heights += it }
            hasAudio = true
        }

        val choices = mutableListOf(Choice("best", "Best quality", "MP4", false))
        val maxH = heights.maxOrNull() ?: 0
        for (h in HEIGHTS) {
            if (h <= maxH && heights.any { it >= h * 0.9 }) {
                val name = when (h) { 2160 -> "4K"; 1440 -> "2K"; else -> "${h}p" }
                choices += Choice("h$h", name, "MP4", false)
            }
        }
        if (hasAudio) {
            choices += Choice("mp3", "Audio", "MP3", true)
            choices += Choice("m4a", "Audio HQ", "M4A", true)
        }

        val dur = o.optDouble("duration", 0.0).toInt()
        val durText = if (dur <= 0) null else if (dur >= 3600)
            "%d:%02d:%02d".format(dur / 3600, dur / 60 % 60, dur % 60)
        else "%d:%02d".format(dur / 60, dur % 60)

        return VideoMeta(
            url = o.optString("webpage_url").ifBlank { fallbackUrl },
            title = o.optString("title").ifBlank { "Video" },
            thumbnail = o.optString("thumbnail").ifBlank { null },
            site = o.optString("extractor_key").ifBlank { null },
            uploader = (o.optString("uploader").ifBlank { o.optString("channel") }).ifBlank { null },
            duration = durText,
            choices = choices,
        )
    }

    /** yt-dlp command-line options for a choice. */
    fun options(choiceId: String): List<Pair<String, String?>> {
        val list = mutableListOf<Pair<String, String?>>()
        when {
            choiceId == "best" || choiceId.startsWith("h") -> {
                val f = if (choiceId == "best") "bv*+ba/b" else {
                    val h = choiceId.drop(1)
                    "bv*[height<=$h]+ba/b[height<=$h]/bv*+ba/b"
                }
                list += "-f" to f
                // Prefer H.264 MP4 so it plays in the gallery, WhatsApp, etc.
                list += "-S" to "res,vcodec:h264,ext:mp4:m4a"
                list += "--merge-output-format" to "mp4"
            }
            choiceId == "mp3" -> {
                list += "-f" to "ba/b"
                list += "-x" to null
                list += "--audio-format" to "mp3"
                list += "--audio-quality" to "192K"
            }
            choiceId == "m4a" -> {
                list += "-f" to "ba[ext=m4a]/ba/b"
                list += "-x" to null
                list += "--audio-format" to "m4a"
                list += "--audio-quality" to "0"
            }
        }
        return list
    }

    fun friendlyError(raw: String?): String {
        val msg = (raw ?: "Unknown error").lines()
            .lastOrNull { it.contains("ERROR", true) }?.replace("ERROR: ", "")
            ?: (raw ?: "Unknown error").take(400)
        val low = msg.lowercase()
        return when {
            "unsupported url" in low -> "No video found at that link. Make sure the link opens a video."
            "drm" in low -> "This video is copy-protected (DRM) and can't be downloaded."
            "sign in to confirm" in low || "not a bot" in low ->
                "YouTube asked for a check. Tap ⋮ → Update engine, then try again."
            "private" in low || "login" in low || "log in" in low ->
                "This video is private or needs an account to view."
            "unable to download" in low && ("network" in low || "resolve" in low || "timed out" in low) ->
                "No internet connection, or the site didn't respond."
            else -> msg.take(400)
        }
    }
}
