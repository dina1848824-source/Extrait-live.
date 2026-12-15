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

    private var engineReady = false
    private var recording = false
    private var stopRequested = false
    private var busy = false
    private var detecting = false
    private var vodStart: Double? = null
    private var vodLink: String = ""
    private var modeLink: String? = null
    private var status: String? = null
    private val pid = "rec"

    private val clients = listOf<String?>(
        "youtube:player_client=web_safari,mweb",
        null,
        "youtube:player_client=tv"
    )

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val pad = (8 * d).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        url = EditText(this).apply { hint = "Lien de la vidéo ou du live YouTube"; maxLines = 1 }
        load = Button(this).apply { text = "Charger" }
        row.addView(url, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(load)

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, u: String?) { refreshMode() }
                override fun doUpdateVisitedHistory(view: WebView?, u: String?, isReload: Boolean) { refreshMode() }
            }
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
                engineReady = true
                btn.isEnabled = true
                log.text = "Mise à jour du moteur de téléchargement…"
                try {
                    withContext(Dispatchers.IO) { YoutubeDL.getInstance().updateYoutubeDL(application) }
                } catch (e: Exception) { }
                log.text = "Prêt. Charge une vidéo ou un live : l'application reconnaît toute seule le type. " +
                    "Live en cours : appuie sur DÉBUT un peu avant le passage voulu. " +
                    "Vidéo terminée : lance la lecture, marque DÉBUT puis FIN."
                refreshMode()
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
        if (link.isEmpty()) { log.text = "Colle d'abord le lien de la vidéo."; return }
        if (!link.startsWith("http")) link = "https://$link"
        web.loadUrl(link)
    }

    // Lien de la vidéo actuellement affichée (ou, à défaut, celui de la zone de texte)
    private fun currentLink(): String {
        val w = web.url
        if (w != null && (w.contains("watch?v=") || w.contains("/live/") || w.contains("/shorts/"))) return w
        val t = url.text.toString().trim()
        return if (t.isNotEmpty() && !t.startsWith("http")) "https://$t" else t
    }

    // ---------- Détection automatique : live en cours ou vidéo terminée ----------

    private fun describe(st: String): String = when (st) {
        "is_live" -> "Live en cours détecté. Appuie sur DÉBUT un peu avant le passage voulu."
        "is_upcoming" -> "Ce live n'a pas encore commencé."
        else -> "Vidéo terminée détectée. Lance la lecture, puis marque DÉBUT et FIN."
    }

    private fun detectStatus(link: String): String? {
        for (c in clients) {
            try {
                val req = YoutubeDLRequest(link).apply {
                    addOption("--no-warnings")
                    addOption("--no-playlist")
                    addOption("--skip-download")
                    addOption("--print", "%(live_status)s")
                    if (c != null) addOption("--extractor-args", c)
                }
                val out = YoutubeDL.getInstance().execute(req).out
                val last = out.lines().map { it.trim() }.lastOrNull { it.isNotEmpty() }
                if (last != null) return last
            } catch (ex: Exception) { }
        }
        return null
    }

    private fun refreshMode() {
        if (!engineReady || detecting || recording || busy || vodStart != null) return
        val link = currentLink()
        if (link.isEmpty() || link == modeLink) return
        detecting = true
        lifecycleScope.launch {
            val st = withContext(Dispatchers.IO) { detectStatus(link) }
            detecting = false
            if (st != null) {
                modeLink = link
                status = st
                if (!recording && !busy && vodStart == null) log.text = describe(st)
            }
        }
    }

    // ---------- Bouton unique ----------

    private fun onButton() {
        if (busy) return
        if (recording) { stopRecording(); return }
        val s = vodStart
        if (s != null) { markVodEnd(s); return }

        val link = currentLink()
        if (link.isEmpty()) { log.text = "Colle d'abord le lien de la vidéo."; return }
        val known = if (link == modeLink) status else null
        if (known != null) { begin(link, known); return }

        // Type pas encore reconnu : on l'analyse maintenant
        busy = true
        btn.isEnabled = false
        log.text = "Analyse de la vidéo…"
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { detectStatus(link) }
            busy = false
            btn.isEnabled = true
            if (r == null) {
                log.text = "Impossible d'analyser cette vidéo. Vérifie le lien et la connexion, puis réessaie."
                return@launch
            }
            modeLink = link
            status = r
            begin(link, r)
        }
    }

    private fun begin(link: String, st: String) {
        when (st) {
            "is_live" -> startRecording(link)
            "is_upcoming" -> log.text = "Ce live n'a pas encore commencé."
            else -> startVod(link)
        }
    }

    // ---------- Vidéo terminée : début / fin lus dans le lecteur ----------

    private fun fmt(sec: Double): String {
        val s = sec.toInt()
        val h = s / 3600
        val m = (s % 3600) / 60
        val x = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, x)
        else String.format(Locale.US, "%d:%02d", m, x)
    }

    private fun readTime(cb: (Double) -> Unit) {
        val js = "(function(){var v=document.querySelector('video');return v?v.currentTime:-1;})()"
        web.evaluateJavascript(js) { r -> cb(r?.trim('"')?.toDoubleOrNull() ?: -1.0) }
    }

    private fun startVod(link: String) {
        readTime { t ->
            if (t < 0) {
                log.text = "Impossible de lire la position de la vidéo. Lance la lecture dans la page, puis réessaie."
                return@readTime
            }
            vodStart = t
            vodLink = link
            btn.text = "⏹ FIN"
            log.text = "Début marqué à ${fmt(t)}. Laisse la vidéo avancer, puis appuie sur FIN à la fin du passage."
        }
    }

    private fun markVodEnd(s: Double) {
        readTime { t ->
            if (t < 0) {
                log.text = "Impossible de lire la position de la vidéo. Réessaie."
                return@readTime
            }
            if (t <= s + 1) {
                log.text = "La fin doit être après le début (début : ${fmt(s)}). Avance la vidéo, puis appuie sur FIN."
                return@readTime
            }
            vodStart = null
            busy = true
            btn.isEnabled = false
            log.text = "Téléchargement de ${fmt(s)} à ${fmt(t)}…"
            val outDir = getExternalFilesDir(Environment.DIRECTORY_MOVIES)!!.apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val outFile = File(outDir, "extrait_$stamp.mp4")
            val link = vodLink
            lifecycleScope.launch {
                val msg = withContext(Dispatchers.IO) { downloadSection(link, s, t, outFile) }
                busy = false
                btn.text = "▶ DÉBUT"
                btn.isEnabled = true
                log.text = msg
            }
        }
    }

    private fun downloadSection(link: String, start: Double, end: Double, outFile: File): String {
        val errors = StringBuilder()
        for ((i, c) in clients.withIndex()) {
            try {
                val req = YoutubeDLRequest(link).apply {
                    addOption("--no-warnings")
                    addOption("--no-part")
                    addOption("--no-playlist")
                    addOption("--download-sections", String.format(Locale.US, "*%.1f-%.1f", start, end))
                    addOption("-f", "bv*[ext=mp4][height<=720]+ba[ext=m4a]/b[ext=mp4][height<=720]/b")
                    addOption("--merge-output-format", "mp4")
                    if (c != null) addOption("--extractor-args", c)
                    addOption("-o", outFile.absolutePath)
                }
                YoutubeDL.getInstance().execute(req) { p, _, _ ->
                    if (p >= 0) runOnUiThread { log.text = "Téléchargement… ${p.toInt()} %" }
                }
                return finish(outFile, "video/mp4")
            } catch (ex: Exception) {
                errors.append("Essai ${i + 1} : ").append(shortError(ex)).append("\n")
            }
        }
        return "Échec :\n$errors"
    }

    // ---------- Live en cours : enregistrement entre DÉBUT et FIN ----------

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
        val errors = StringBuilder()
        for ((i, c) in clients.withIndex()) {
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

    private fun finish(f: File, mime: String = "video/mp2t"): String {
        if (!f.exists() || f.length() < 50_000) return "Rien d'enregistré (extrait trop court ou échec)."
        if (Build.VERSION.SDK_INT >= 29) {
            return try {
                val v = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, f.name)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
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
