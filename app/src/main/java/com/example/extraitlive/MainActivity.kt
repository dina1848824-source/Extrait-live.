package com.example.extraitlive

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var url: EditText
    private lateinit var load: Button
    private lateinit var web: WebView
    private lateinit var btn: Button
    private lateinit var log: TextView
    private var recording = false
    private var stopRequested = false
    private val pid = "rec"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val pad = (8 * d).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        url = EditText(this).apply { hint = "Lien du live YouTube"; maxLines = 1 }
        load = Button(this).apply { text = "Charger" }
        row.addView(url, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(load)

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
        }

        btn = Button(this).apply { text = "▶ DÉBUT"; textSize = 22f; isEnabled = false }
        log = TextView(this).apply { text = "Initialisation…" }

        root.addView(row)
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (90 * d).toInt()))
        root.addView(ScrollView(this).apply { addView(log) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (120 * d).toInt()))
        setContentView(root)

        handleShare(intent)
        load.setOnClickListener { loadVideo() }
        btn.setOnClickListener { onButton() }

        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    YoutubeDL.getInstance().init(application)
                    FFmpeg.getInstance().init(application)
                }
                btn.isEnabled = true
                log.text = "Mise à jour du moteur de téléchargement…"
                try {
                    withContext(Dispatchers.IO) { YoutubeDL.getInstance().updateYoutubeDL(application) }
                } catch (e: Exception) { }
                log.text = "Prêt. Charge le live, puis appuie sur DÉBUT un peu avant le passage voulu."
            } catch (e: Exception) { log.text = "Erreur d'initialisation : ${e.message}" }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleShare(intent) }

    private fun handleShare(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) {
            i.getStringExtra(Intent.EXTRA_TEXT)?.let { url.setText(it.trim()); web.post { loadVideo() } }
        }
    }

    private fun loadVideo() {
        var link = url.text.toString().trim()
        if (link.isEmpty()) { log.text = "Colle d'abord le lien du live."; return }
        if (!link.startsWith("http")) link = "https://$link"
        web.loadUrl(link)
    }

    private fun onButton() {
        val link = url.text.toString().trim()
        if (link.isEmpty() && !recording) { log.text = "Colle d'abord le lien du live."; return }
        if (!recording) startRecording(link) else stopRecording()
    }

    private fun startRecording(link: String) {
        recording = true
        stopRequested = false
        btn.text = "⏹ FIN"
        log.text = "Enregistrement en cours… Appuie sur FIN quand le passage se termine."
        val outDir = getExternalFilesDir(Environment.DIRECTORY_MOVIES)!!.apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(outDir, "extrait_$stamp.ts")
        lifecycleScope.launch {
            val msg = withContext(Dispatchers.IO) { record(link, outFile) }
            recording = false
            btn.text = "▶ DÉBUT"
            btn.isEnabled = true
            log.text = msg
        }
    }

    private fun stopRecording() {
        stopRequested = true
        btn.isEnabled = false
        log.text = "Arrêt et sauvegarde du fichier…"
        YoutubeDL.getInstance().destroyProcessById(pid)
    }

    private fun shortError(ex: Exception): String {
        val msg = ex.message ?: return "erreur inconnue"
        val errs = msg.lines().filter { it.startsWith("ERROR") }
        return if (errs.isNotEmpty()) errs.joinToString("\n") else msg.takeLast(300)
    }

    private fun record(link: String, outFile: File): String {
        val attempts = listOf<String?>(
            "youtube:player_client=web_safari,mweb",
            null,
            "youtube:player_client=tv"
        )
        val errors = StringBuilder()
        for ((i, c) in attempts.withIndex()) {
            val t0 = System.currentTimeMillis()
            try {
                val req = YoutubeDLRequest(link).apply {
                    addOption("--no-warnings")
                    addOption("--no-part")
                    addOption("--hls-use-mpegts")
                    addOption("-f", "best[protocol*=m3u8]/best")
                    if (c != null) addOption("--extractor-args", c)
                    addOption("-o", outFile.absolutePath)
                }
                YoutubeDL.getInstance().execute(req, processId = pid) { _, _, _ -> }
                return finish(outFile)
            } catch (ex: Exception) {
                val ran = System.currentTimeMillis() - t0
                if (stopRequested || ran > 20000) return finish(outFile)
                errors.append("Essai ${i + 1} : ").append(shortError(ex)).append("\n")
            }
        }
        return "Échec :\n$errors"
    }

    private fun finish(f: File): String {
        if (!f.exists() || f.length() < 50_000) return "Rien d'enregistré (extrait trop court ou échec)."
        if (Build.VERSION.SDK_INT >= 29) {
            return try {
                val v = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, f.name)
                    put(MediaStore.Downloads.MIME_TYPE, "video/mp2t")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ExtraitLive")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)!!
                contentResolver.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
                "Terminé. Fichier dans Téléchargements/ExtraitLive :\n${f.name}"
            } catch (e: Exception) {
                "Terminé, mais la copie a échoué. Fichier : ${f.absolutePath}"
            }
        }
        return "Terminé. Fichier : ${f.absolutePath}"
    }
}
