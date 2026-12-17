package com.extv.player.player

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Bande-annonce. Selon [YOUTUBE_APP_FIRST], l'appli YouTube officielle de l'appareil est essayée d'abord,
 * sinon le lecteur YouTube intégré (WebView) avec plusieurs méthodes de secours.
 * Un texte à l'écran dit ce qui est tenté ; aucun écran noir sans fin : chaque essai a une limite de
 * temps indépendante de la page (même si la WebView ne répond plus), puis un message s'affiche.
 * RETOUR ferme la bande-annonce.
 */
class TrailerActivity : ComponentActivity() {

    private var web: WebView? = null
    private var status: TextView? = null
    private var videoId: String? = null
    private var rawTrailer = ""
    private var h264Script: ScriptHandler? = null
    private var attempt = 0
    private var playing = false
    private var finished = false
    private val handler = Handler(Looper.getMainLooper())
    private val log = ArrayList<String>()
    private val t0 = SystemClock.elapsedRealtime()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        rawTrailer = intent.getStringExtra(EXTRA_TRAILER)?.trim().orEmpty()
        note("bande-annonce=\"${rawTrailer.take(200)}\"")
        if (rawTrailer.isEmpty()) {
            giveUp()
            return
        }
        val id = youtubeId(rawTrailer)
        videoId = id
        note("id=$id")

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val label = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setShadowLayer(6f, 0f, 0f, Color.BLACK)
            setPadding(48, 32, 48, 32)
            text = "Chargement de la bande-annonce…"
        }
        status = label
        setContentView(root)

        // 1) Appli YouTube officielle (la plus fiable : YouTube bloque de plus en plus les lecteurs intégrés).
        if (id != null && YOUTUBE_APP_FIRST && openYoutubeApp(id)) {
            note("appli YouTube ouverte")
            report("appli YouTube")
            finished = true
            finish()
            return
        }

        val view = runCatching { createWebView() }.getOrElse {
            note("WebView impossible : ${it.javaClass.simpleName} ${it.message}")
            null
        }
        if (view == null) {
            giveUp()
            return
        }
        web = view
        root.addView(view, FrameLayout.LayoutParams(-1, -1))
        root.addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START))
        note("webview=${webViewVersion()}")

        if (id != null) loadDirect(id, step = 1) else loadOther(rawTrailer)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        val view = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                    if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) note("console: ${m.message().take(160)}")
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(v: WebView, url: String?) = note("page chargée ${url?.take(80)}")
                override fun onReceivedError(v: WebView, req: WebResourceRequest, err: WebResourceError) {
                    if (req.isForMainFrame) note("erreur page ${err.errorCode} ${err.description}")
                }
                override fun onRenderProcessGone(v: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                    note("moteur web arrêté")
                    web = null
                    (v.parent as? FrameLayout)?.removeView(v)
                    v.destroy()
                    nextAttempt()
                    return true
                }
            }
        }
        // YouTube choisit par défaut VP9 ou AV1, souvent décodés par le processeur sur les TV (saccades).
        // On les déclare non pris en charge pour obtenir du H.264, décodé par la puce vidéo.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            h264Script = runCatching { WebViewCompat.addDocumentStartJavaScript(view, FORCE_H264, setOf("*")) }.getOrNull()
        }
        return view
    }

    // --- Essais successifs ----------------------------------------------------------------------
    // 1) lecteur youtube.com/embed chargé directement avec l'en-tête Referer qui identifie l'appli
    //    (méthode demandée par YouTube depuis 2025 pour les WebView, sinon « Erreur 153 ») ;
    // 2) le même sans forcer le H.264 ; 3) ancienne page avec un cadre <iframe> ;
    // 4) appli YouTube (si pas déjà essayée), sinon message.

    private fun embedUrl(id: String) =
        "https://www.youtube.com/embed/$id?autoplay=1&playsinline=1&rel=0&hl=fr&cc_lang_pref=fr&enablejsapi=1&origin=$APP_ORIGIN"

    private fun begin(step: Int) {
        attempt = step
        status?.text = "Chargement de la bande-annonce… (essai $step/3)"
        status?.visibility = android.view.View.VISIBLE
        note("essai $step")
        handler.removeCallbacks(check)
        handler.removeCallbacks(timeout)
        handler.postDelayed(check, 1500)
        // Limite de temps indépendante du JavaScript : même une WebView figée ne bloque plus l'écran.
        handler.postDelayed(timeout, TIMEOUT_MS)
    }

    private fun loadDirect(id: String, step: Int) {
        begin(step)
        web?.loadUrl(embedUrl(id), mapOf("Referer" to "$APP_ORIGIN/"))
    }

    private fun loadOther(url: String) {
        begin(1)
        val u = if (url.startsWith("http")) url else "https://$url"
        web?.loadUrl(u)
    }

    private fun loadIframe(id: String) {
        begin(3)
        val html = """
            <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <meta name="referrer" content="strict-origin-when-cross-origin">
            <style>html,body{margin:0;height:100%;background:#000;overflow:hidden}iframe{border:0;width:100%;height:100%}</style>
            </head><body>
            <iframe id="yt" src="${embedUrl(id)}" referrerpolicy="strict-origin-when-cross-origin"
              allow="autoplay; encrypted-media; fullscreen" allowfullscreen></iframe>
            <script>
              // Le cadre YouTube est d'un autre site : son état arrive par messages (API IFrame).
              window.__yt = 'wait';
              addEventListener('message', function (e) {
                try {
                  var d = typeof e.data === 'string' ? JSON.parse(e.data) : e.data;
                  if (d.event === 'onError') window.__yt = 'error';
                  if ((d.event === 'onStateChange' && d.info === 1) || (d.info && d.info.playerState === 1)) window.__yt = 'playing';
                } catch (x) {}
              });
              var f = document.getElementById('yt');
              f.addEventListener('load', function () {
                var n = 0, t = setInterval(function () {
                  f.contentWindow.postMessage(JSON.stringify({ event: 'listening', id: 'extv' }), '*');
                  if (++n > 20 || window.__yt !== 'wait') clearInterval(t);
                }, 500);
              });
            </script>
            </body></html>
        """.trimIndent()
        // L'adresse de base sert de Referer au lecteur YouTube intégré.
        web?.loadDataWithBaseURL("$APP_ORIGIN/", html, "text/html", "utf-8", null)
    }

    /** Toutes les 1,5 s : la vidéo avance-t-elle ? Relance une vidéo en pause au départ, change d'essai si erreur. */
    private val check: Runnable = object : Runnable {
        override fun run() {
            val view = web ?: return
            if (playing || finished) return
            view.evaluateJavascript(PROBE) { r ->
                if (playing || finished) return@evaluateJavascript
                val state = r?.trim('"').orEmpty()
                when {
                    state == "playing" -> {
                        playing = true
                        handler.removeCallbacks(timeout)
                        status?.visibility = android.view.View.GONE
                        note("lecture OK")
                        report("lecture OK")
                    }
                    state.startsWith("error") -> {
                        note(state.take(200))
                        nextAttempt()
                    }
                    else -> handler.postDelayed(this, 1500)
                }
            }
        }
    }

    private val timeout = Runnable {
        if (playing || finished) return@Runnable
        note("délai dépassé")
        val view = web
        if (view == null) nextAttempt() else {
            // Dernier coup d'œil au texte de la page pour le rapport, sans l'attendre plus de 1,5 s.
            var done = false
            val go = Runnable { if (!done) { done = true; nextAttempt() } }
            handler.postDelayed(go, 1500)
            runCatching {
                view.evaluateJavascript("(document.body&&document.body.innerText||'').slice(0,160)") {
                    note("texte page: ${it?.take(180)}")
                    handler.removeCallbacks(go)
                    go.run()
                }
            }
        }
    }

    private fun nextAttempt() {
        if (playing || finished) return
        handler.removeCallbacks(check)
        handler.removeCallbacks(timeout)
        val id = videoId
        when {
            id != null && attempt == 1 && web != null -> {
                runCatching { h264Script?.remove() }
                h264Script = null
                loadDirect(id, step = 2)
            }
            id != null && attempt == 2 && web != null -> loadIframe(id)
            else -> giveUp()
        }
    }

    private fun giveUp() {
        if (finished) return
        finished = true
        handler.removeCallbacksAndMessages(null)
        val id = videoId
        if (id != null && !YOUTUBE_APP_FIRST && openYoutubeApp(id)) {
            note("appli YouTube ouverte (secours)")
            report("appli YouTube (secours)")
        } else {
            note("échec")
            report("ECHEC")
            Toast.makeText(applicationContext, "Bande-annonce indisponible pour le moment", Toast.LENGTH_LONG).show()
        }
        finish()
    }

    private fun openYoutubeApp(id: String): Boolean {
        val intents = listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$id")),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$id")),
        )
        for (i in intents) {
            val ok = runCatching { startActivity(i); true }.getOrElse { note("pas d'appli pour ${i.data}"); false }
            if (ok) return true
        }
        return false
    }

    private fun webViewVersion(): String = runCatching {
        WebViewCompat.getCurrentWebViewPackage(this)?.let { "${it.packageName} ${it.versionName}" } ?: "?"
    }.getOrDefault("?")

    private fun note(line: String) {
        if (log.size < 60) log += "${(SystemClock.elapsedRealtime() - t0) / 100 / 10.0}s $line"
    }

    /** Rapport envoyé à ntfy.sh (même canal que le diagnostic, accord de l'abonné du 11/11/2026). Aucun identifiant. */
    private fun report(result: String) {
        val body = buildString {
            appendLine("EXTV ${com.extv.player.BuildConfig.VERSION_NAME} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}")
            appendLine("Bande-annonce : $result")
            log.forEach { appendLine(it) }
        }.take(3800)
        Thread {
            runCatching {
                val c = java.net.URL(REPORT_URL).openConnection() as java.net.HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.connectTimeout = 8000
                c.readTimeout = 8000
                c.setRequestProperty("Title", "EXTV bande-annonce ${Build.MODEL} $result")
                c.outputStream.use { it.write(body.toByteArray()) }
                c.inputStream.close()
                c.disconnect()
            }
        }.start()
    }

    override fun onPause() {
        super.onPause()
        web?.onPause()
    }

    override fun onResume() {
        super.onResume()
        web?.onResume()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (!finished && !playing && log.size > 3) report("fermée avant lecture")
        finished = true
        web?.destroy()
        web = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_TRAILER = "trailer"
        private const val APP_ORIGIN = "https://com.extv.player"
        private const val TIMEOUT_MS = 12_000L
        private const val REPORT_URL = "https://ntfy.sh/extv-diag-dc5e04a3609e"

        /** true : l'appli YouTube officielle d'abord, le lecteur intégré seulement si elle manque. */
        const val YOUTUBE_APP_FIRST = true

        /** État du lecteur : playing, error:<texte> ou wait ; relance une vidéo en pause au départ. */
        private const val PROBE = """
            (function () {
              if (window.__yt && window.__yt !== 'wait') return window.__yt;
              var doc = document;
              var err = doc.querySelector('.ytp-error, .ytp-error-content');
              if (err) return 'error:' + (err.innerText || '').slice(0, 150);
              var v = doc.querySelector('video');
              if (v && v.currentTime > 0.3 && !v.paused) return 'playing';
              if (v && v.paused) {
                var b = doc.querySelector('.ytp-large-play-button');
                if (b) b.click(); else { try { v.play(); } catch (e) {} }
              }
              return 'wait';
            })();
        """

        private const val FORCE_H264 = """
            (function () {
              var blocked = /av01|vp0?9|vp8/i;
              function wrap(obj) {
                if (!obj || !obj.isTypeSupported) return;
                var original = obj.isTypeSupported.bind(obj);
                obj.isTypeSupported = function (t) { return blocked.test(t || '') ? false : original(t); };
              }
              wrap(window.MediaSource);
              wrap(window.ManagedMediaSource);
              wrap(window.WebKitMediaSource);
              if (window.HTMLMediaElement) {
                var canPlay = HTMLMediaElement.prototype.canPlayType;
                HTMLMediaElement.prototype.canPlayType = function (t) { return blocked.test(t || '') ? '' : canPlay.call(this, t); };
              }
            })();
        """

        /** Identifiant YouTube, quelle que soit la forme donnée par le serveur (id seul, lien complet, sans https…). */
        fun youtubeId(trailer: String): String? {
            val t = trailer.trim()
            Regex("(?:[?&]v=|youtu\\.be/|/embed/|/shorts/|/v/|/live/)([\\w-]{11})").find(t)?.let { return it.groupValues[1] }
            if (Regex("[\\w-]{11}").matches(t)) return t
            if (!t.contains('/') && !t.contains('.') && Regex("[\\w-]{6,20}").matches(t)) return t
            return null
        }

        fun start(context: Context, trailer: String) {
            context.startActivity(Intent(context, TrailerActivity::class.java).putExtra(EXTRA_TRAILER, trailer))
        }
    }
}
