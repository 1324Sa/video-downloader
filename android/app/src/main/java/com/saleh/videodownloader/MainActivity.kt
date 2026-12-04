package com.saleh.videodownloader

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.saleh.videodownloader.databinding.ActivityMainBinding
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URL

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private var meta: VideoMeta? = null
    private var findJob: Job? = null

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.toolbar.inflateMenu(R.menu.main)
        b.toolbar.setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.menu_update -> updateEngine()
                R.id.menu_guide -> showGuide()
            }
            true
        }

        b.pasteBtn.setOnClickListener { pasteFromClipboard() }
        b.findBtn.setOnClickListener { find() }
        b.urlInput.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_GO) { find(); true } else false
        }
        b.downloadBtn.setOnClickListener { startDownload() }
        b.cancelBtn.setOnClickListener { DownloadService.cancel() }
        b.openBtn.setOnClickListener { openResult(share = false) }
        b.shareBtn.setOnClickListener { openResult(share = true) }

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { DownloadService.state.collect { render(it) } }
                launch { App.engineStatus.collect { b.engineText.text = it } }
                launch {
                    App.engine.collect {
                        if (it is EngineState.Failed) showError("Download engine failed to start: ${it.message}")
                    }
                }
            }
        }

        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    /** Called when you tap Share → Saleh Downloader in YouTube, TikTok, Instagram, etc. */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        val url = Formats.extractUrl(text)
        if (url == null) {
            showError("No link was found in what you shared.")
            return
        }
        b.urlInput.setText(url)
        setIntent(Intent())
        find()
    }

    private fun pasteFromClipboard() {
        val cm = getSystemService(ClipboardManager::class.java)
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        val url = Formats.extractUrl(text)
        if (url == null) {
            Toast.makeText(this, "No link in clipboard. Copy the video link first.", Toast.LENGTH_SHORT).show()
            return
        }
        b.urlInput.setText(url)
        find()
    }

    private fun find() {
        val url = Formats.extractUrl(b.urlInput.text?.toString())
        if (url == null) {
            showError("Paste a link that starts with http:// or https://")
            return
        }
        hideKeyboard()
        showError(null)
        b.resultCard.visibility = View.GONE
        b.findProgress.visibility = View.VISIBLE
        b.findBtn.isEnabled = false
        findJob?.cancel()
        findJob = lifecycleScope.launch {
            try {
                val engine = App.engine.first { it !is EngineState.Loading }
                if (engine is EngineState.Failed) throw IllegalStateException(engine.message)
                val m = withContext(Dispatchers.IO) {
                    val req = YoutubeDLRequest(url)
                    req.addOption("--dump-single-json")
                    req.addOption("--no-playlist")
                    req.addOption("--skip-download")
                    Formats.parse(YoutubeDL.execute(req, null, null).out, url)
                }
                showMeta(m)
            } catch (t: Throwable) {
                if (t !is kotlinx.coroutines.CancellationException) showError(Formats.friendlyError(t.message))
            } finally {
                b.findProgress.visibility = View.GONE
                b.findBtn.isEnabled = true
            }
        }
    }

    private fun showMeta(m: VideoMeta) {
        meta = m
        b.title.text = m.title
        b.details.text = listOfNotNull(m.site, m.uploader, m.duration).joinToString(" · ")
        b.thumb.setImageDrawable(null)
        b.choices.removeAllViews()
        m.choices.forEachIndexed { i, c ->
            val chip = Chip(this).apply {
                id = View.generateViewId()
                text = "${c.label} · ${c.sub}"
                isCheckable = true
                tag = c
                isChecked = i == 0
            }
            b.choices.addView(chip)
        }
        b.resultCard.visibility = View.VISIBLE
        if (!DownloadService.isBusy) {
            b.progressBox.visibility = View.GONE
            b.doneBox.visibility = View.GONE
        }
        m.thumbnail?.let { thumbUrl ->
            lifecycleScope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    runCatching {
                        URL(thumbUrl).openConnection().apply { connectTimeout = 10000; readTimeout = 10000 }
                            .getInputStream().use { BitmapFactory.decodeStream(it) }
                    }.getOrNull()
                }
                if (meta === m && bmp != null) b.thumb.setImageBitmap(bmp)
            }
        }
    }

    private fun startDownload() {
        val m = meta ?: return
        if (DownloadService.isBusy) {
            Toast.makeText(this, "Wait for the current download to finish.", Toast.LENGTH_SHORT).show()
            return
        }
        val chip = b.choices.findViewById<Chip>(b.choices.checkedChipId) ?: return
        val c = chip.tag as Choice
        showError(null)
        DownloadService.start(this, m.url, c.id, m.title, c.audio)
    }

    private fun render(s: Dl) {
        val busy = s is Dl.Running || s is Dl.Processing
        b.downloadBtn.isEnabled = !busy
        b.progressBox.visibility = if (busy) View.VISIBLE else View.GONE
        b.doneBox.visibility = if (s is Dl.Done) View.VISIBLE else View.GONE
        if (busy || s is Dl.Done) b.resultCard.visibility = View.VISIBLE
        when (s) {
            is Dl.Running -> {
                if (meta == null) b.title.text = s.title
                if (s.percent < 0) {
                    b.progressText.text = getString(R.string.starting)
                    setIndeterminate(true)
                } else {
                    val eta = if (s.eta > 0) " · ${s.eta}s left" else ""
                    b.progressText.text = "Downloading… ${s.percent.toInt()}%$eta"
                    setIndeterminate(false)
                    b.progressBar.setProgressCompat(s.percent.toInt(), true)
                }
            }
            is Dl.Processing -> {
                b.progressText.text = getString(R.string.processing)
                setIndeterminate(true)
            }
            is Dl.Done -> b.doneText.text = getString(R.string.saved, s.fileName)
            is Dl.Failed -> showError(s.message)
            is Dl.Cancelled -> {
                Toast.makeText(this, R.string.cancelled, Toast.LENGTH_SHORT).show()
                DownloadService.state.value = Dl.Idle
            }
            Dl.Idle -> {}
        }
    }

    private fun setIndeterminate(on: Boolean) {
        val bar = b.progressBar
        if (bar.isIndeterminate == on) return
        val vis = bar.visibility
        bar.visibility = View.INVISIBLE
        bar.isIndeterminate = on
        bar.visibility = vis
    }

    private fun openResult(share: Boolean) {
        val s = DownloadService.state.value as? Dl.Done ?: return
        val i = if (share) {
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType(s.mime).putExtra(Intent.EXTRA_STREAM, s.uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null
            )
        } else {
            Intent(Intent.ACTION_VIEW).setDataAndType(s.uri, s.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(i) }.onFailure {
            Toast.makeText(this, "No app found to open this file.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateEngine() {
        Toast.makeText(this, "Updating download engine…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            App.engine.first { it !is EngineState.Loading }
            val msg = withContext(Dispatchers.IO) { App.instance.updateEngine() }
            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun showGuide() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.guide_title)
            .setMessage(R.string.guide_body)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showError(msg: String?) {
        b.errorText.text = msg
        b.errorText.visibility = if (msg.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(b.urlInput.windowToken, 0)
        b.urlInput.clearFocus()
    }
}
