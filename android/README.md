# Saleh Downloader (Android)

A personal Android app that downloads videos from YouTube, TikTok, Instagram, X/Twitter, Facebook, Snapchat, Reddit, Vimeo and 1,000+ other sites **directly on the phone**, with no computer or server involved.

## Install on your phone
Open this link on your Android phone:

**https://github.com/1324Sa/video-downloader/releases/latest/download/SalehDownloader.apk**

Then open the downloaded file and tap **Install**. The first time, Android asks you to allow installs from your browser or Files app. Allow it.

## Use it
- In YouTube, TikTok, Instagram or another app, tap **Share**, then choose **Saleh Downloader**.
- Or copy a link, open the app, and tap **Paste**.
- Pick **Best / 1080p / 720p / …** or **Audio (MP3 / M4A)**, then tap **Download**.
- Videos are saved to **Movies/Saleh Downloader** (they show in your Gallery). Audio is saved to **Music/Saleh Downloader**.

The download engine (yt-dlp) updates itself once a day. If a site stops working, tap **⋮ → Update download engine**.

## How it's built
Every push to `main` makes GitHub Actions build a signed APK and publish it as a new Release. New versions install over the old one without losing anything.

- Kotlin, Material 3
- [youtubedl-android](https://github.com/yausername/youtubedl-android) (yt-dlp + Python + ffmpeg bundled for Android)
- Android 10 or newer

Can't download DRM-protected services (Netflix, Shahid VIP, Disney+, Spotify). Only download content you have the right to save.
