package com.example.extraitlive

import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.text.InputType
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

class MainActivity : AppCompatActivity() {
    private lateinit var url: EditText
    private lateinit var secs: EditText
    private lateinit var btn: Button
    private lateinit var log: TextView
    private var ready = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        url = EditText(this).apply { hint = "Lien du live YouTube" }
        secs = EditText(this).apply {
            hint = "Durée à sauver (secondes)"; setText("60"); inputType = InputType.TYPE_CLASS_NUMBER
        }
        btn = Button(this).apply { text = "Sauver les dernières secondes"; isEnabled = false }
        log = TextView(this).apply { text = "Initialisation…" }
        root.addView(url); root.addView(secs); root.addView(btn)
        root.addView(ScrollView(this).apply { addView(log) })
        setContentView(root)

        handleShare(intent)
        btn.setOnClickListener { saveLast() }

        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    YoutubeDL.getInstance().init(application)
                    FFmpeg.getInstance().init(application)
                }
                ready = true; btn.isEnabled = true; log.text = "Prêt."
            } catch (e: Exception) { log.text = "Erreur d'initialisation : ${e.message}" }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleShare(intent) }

    private fun handleShare(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) i.getStringExtra(Intent.EXTRA_TEXT)?.let { url.setText(it.trim()) }
    }

    private fun saveLast() {
        val link = url.text.toString().trim()
        val n = secs.text.toString().toIntOrNull() ?: 60
        if (link.isEmpty()) { log.text = "Colle ou partage d'abord le lien du live."; return }
        btn.isEnabled = false
        lifecycleScope.launch {
            try {
                val outDir = getExternalFilesDir(Environment.DIRECTORY_MOVIES)!!.apply { mkdirs() }
                val result = withContext(Dispatchers.IO) { download(link, n, outDir) }
                log.text = result
            } catch (e: Exception) {
                log.text = "Échec : ${e.message}"
            } finally { btn.isEnabled = true }
        }
    }

    private fun download(link: String, n: Int, outDir: File): String {
        runOnUiThread { log.text = "Lecture des infos du live…" }
        val infoReq = YoutubeDLRequest(link).apply { addOption("--dump-json"); addOption("--no-warnings") }
        val json = JSONObject(YoutubeDL.getInstance().execute(infoReq).out)
        val start = json.optLong("release_timestamp", 0L)
        if (start == 0L) return "Impossible de connaître l'heure de début du live."
        val elapsed = (System.currentTimeMillis() / 1000 - start).toInt()
        val from = maxOf(0, elapsed - n)
        runOnUiThread { log.text = "Téléchargement de ${from}s à ${elapsed}s…" }
        val req = YoutubeDLRequest(link).apply {
            addOption("--live-from-start")
            addOption("--download-sections", "*$from-$elapsed")
            addOption("--force-keyframes-at-cuts")
            addOption("-o", outDir.absolutePath + "/extrait_%(id)s_${from}-${elapsed}.%(ext)s")
        }
        YoutubeDL.getInstance().execute(req) { p, _, _ -> runOnUiThread { log.text = "Téléchargement… ${p.toInt()}%" } }
        return "Terminé. Fichier dans :\n${outDir.absolutePath}"
    }
}
