package com.example.extraitlive

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.os.Environment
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
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var url: EditText
    private lateinit var load: Button
    private lateinit var web: WebView
    private lateinit var btn: Button
    private lateinit var cancel: Button
    private lateinit var log: TextView
    private var startMark = 0L
    private val latency = 10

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
        cancel = Button(this).apply { text = "Annuler le début"; isEnabled = false }
        log = TextView(this).apply { text = "Initialisation…" }

        root.addView(row)
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (90 * d).toInt()))
        root.addView(cancel)
        root.addView(ScrollView(this).apply { addView(log) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (110 * d).toInt()))
        setContentView(root)

        handleShare(intent)
        load.setOnClickListener { loadVideo() }
        btn.setOnClickListener { onButton() }
        cancel.setOnClickListener { resetMark(); log.text = "Début annulé." }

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
                log.text = "Prêt. Charge le live, puis appuie sur DÉBUT quand le passage commence."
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

    private fun resetMark() { startMark = 0L; btn.text = "▶ DÉBUT"; cancel.isEnabled = false }

    private fun onButton() {
        val link = url.text.toString().trim()
        if (link.isEmpty()) { log.text = "Colle d'abord le lien du live."; return }
        val now = System.currentTimeMillis()
        if (startMark == 0L) {
            startMark = now
            btn.text = "⏹ FIN"
            cancel.isEnabled = true
            log.text = "Début marqué à ${SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(now))}. Appuie sur FIN quand le passage se termine."
        } else {
            val s = startMark; val e = now
            resetMark()
            if ((e - s) < 2000) { log.text = "Extrait trop court."; return }
            btn.isEnabled = false
            lifecycleScope.launch {
                try {
                    val outDir = getExternalFilesDir(Environment.DIRECTORY_MOVIES)!!.apply { mkdirs() }
                    log.text = withContext(Dispatchers.IO) { download(link, s / 1000, e / 1000, outDir) }
                } catch (ex: Exception) {
                    log.text = "Échec : ${shortError(ex)}"
                } finally { btn.isEnabled = true }
            }
        }
    }

    private fun shortError(ex: Exception): String {
        val msg = ex.message ?: return "erreur inconnue"
        val errs = msg.lines().filter { it.startsWith("ERROR") }
        return if (errs.isNotEmpty()) errs.joinToString("\n") else msg.takeLast(300)
    }

    private fun download(link: String, s: Long, e: Long, outDir: File): String {
        val attempts = listOf<String?>(
            null,
            "youtube:player_client=android_vr",
            "youtube:player_client=web_safari,mweb"
        )
        val errors = StringBuilder()
        for ((i, c) in attempts.withIndex()) {
            try {
                runOnUiThread { log.text = "Essai ${i + 1}/${attempts.size} : lecture des infos…" }
                val infoReq = YoutubeDLRequest(link).apply {
                    addOption("--dump-json"); addOption("--no-warnings")
                    if (c != null) addOption("--extractor-args", c)
                }
                val json = JSONObject(YoutubeDL.getInstance().execute(infoReq).out)
                val liveStart = json.optLong("release_timestamp", 0L)
                if (liveStart == 0L) return "Impossible de connaître l'heure de début du live."
                val from = maxOf(0L, s - liveStart - latency)
                val to = e - liveStart - latency
                runOnUiThread { log.text = "Essai ${i + 1}/${attempts.size} : téléchargement de ${from}s à ${to}s…" }
                val req = YoutubeDLRequest(link).apply {
                    addOption("--no-warnings")
                    if (c != null) addOption("--extractor-args", c)
                    addOption("--live-from-start")
                    addOption("--download-sections", "*$from-$to")
                    addOption("--force-keyframes-at-cuts")
                    addOption("-o", outDir.absolutePath + "/extrait_%(id)s_${from}-${to}.%(ext)s")
                }
                YoutubeDL.getInstance().execute(req) { p, _, _ ->
                    runOnUiThread { log.text = "Essai ${i + 1}/${attempts.size} : ${p.toInt()}%" }
                }
                return "Terminé. Fichier dans :\n${outDir.absolutePath}"
            } catch (ex: Exception) {
                errors.append("Essai ${i + 1} : ").append(shortError(ex)).append("\n")
            }
        }
        return "Échec :\n$errors"
    }
}
