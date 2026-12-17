package com.extv.player.player

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Lecture d'une bande-annonce dans l'appli, avec le lecteur YouTube intégrable officiel
 * (pas besoin de l'appli YouTube sur la TV). RETOUR ferme la bande-annonce.
 */
class TrailerActivity : ComponentActivity() {

    private var web: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val trailer = intent.getStringExtra(EXTRA_TRAILER)?.trim().orEmpty()
        if (trailer.isEmpty()) {
            finish()
            return
        }
        val view = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webChromeClient = WebChromeClient()
            webViewClient = WebViewClient()
            setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
        }
        // YouTube choisit par défaut VP9 ou AV1, souvent décodés par le processeur sur les TV (saccades).
        // On les déclare non pris en charge pour obtenir du H.264, décodé par la puce vidéo.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            h264Script = runCatching { WebViewCompat.addDocumentStartJavaScript(view, FORCE_H264, setOf("*")) }.getOrNull()
        }
        web = view
        setContentView(view)

        val id = youtubeId(trailer)
        if (id != null) {
            videoId = id
            view.webViewClient = object : WebViewClient() {
                override fun onPageFinished(v: WebView, url: String?) = startWatchdog()
            }
            loadDirect(id)
        } else {
            view.loadUrl(trailer)
        }
    }

    // --- Bande-annonce YouTube : trois essais successifs -------------------------------------
    // 1) le lecteur YouTube chargé directement avec l'en-tête Referer qui identifie l'appli
    //    (méthode demandée par YouTube depuis 2025 pour les WebView, sinon « Erreur 153 ») ;
    // 2) le même, sans forcer le H.264 (au cas où la vidéo n'existe plus qu'en VP9/AV1) ;
    // 3) l'ancienne page avec un cadre <iframe> ;
    // 4) l'appli YouTube de la TV. Si rien ne marche, un message le dit au lieu d'un écran noir.

    private var videoId: String? = null
    private var h264Script: ScriptHandler? = null
    private var attempt = 0
    private var playing = false
    private var startedAt = 0L
    private val handler = Handler(Looper.getMainLooper())

    private fun embedUrl(id: String) =
        "https://www.youtube.com/embed/$id?autoplay=1&playsinline=1&rel=0&hl=fr&cc_lang_pref=fr&enablejsapi=1&origin=$APP_ORIGIN"

    private fun loadDirect(id: String, step: Int = 1) {
        attempt = step
        startedAt = SystemClock.elapsedRealtime()
        web?.loadUrl(embedUrl(id), mapOf("Referer" to "$APP_ORIGIN/"))
        startWatchdog()
    }

    private fun loadIframe(id: String) {
        attempt = 3
        startedAt = SystemClock.elapsedRealtime()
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
        startWatchdog()
    }

    private fun startWatchdog() {
        handler.removeCallbacks(check)
        if (!playing) handler.postDelayed(check, 1500)
    }

    /** Regarde toutes les 1,5 s si la vidéo avance, relance la lecture si elle attend, change de méthode sinon. */
    private val check: Runnable = object : Runnable {
        override fun run() {
            val view = web ?: return
            if (playing) return
            view.evaluateJavascript(PROBE) { r ->
                val state = r?.trim('"').orEmpty()
                when {
                    state == "playing" -> playing = true
                    state == "error" || SystemClock.elapsedRealtime() - startedAt > TIMEOUT_MS -> nextAttempt()
                    else -> handler.postDelayed(this, 1500)
                }
            }
        }
    }

    private fun nextAttempt() {
        val id = videoId ?: return
        handler.removeCallbacks(check)
        when (attempt) {
            1 -> {
                runCatching { h264Script?.remove() }
                h264Script = null
                loadDirect(id, step = 2)
            }
            2 -> loadIframe(id)
            else -> {
                if (!openYoutubeApp(id)) {
                    Toast.makeText(this, "Bande-annonce indisponible pour le moment", Toast.LENGTH_LONG).show()
                }
                finish()
            }
        }
    }

    private fun openYoutubeApp(id: String): Boolean {
        val intents = listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$id")),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$id")),
        )
        for (i in intents) {
            val ok = runCatching { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
            if (ok) return true
        }
        return false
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
        web?.destroy()
        web = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_TRAILER = "trailer"
        private const val APP_ORIGIN = "https://com.extv.player"
        private const val TIMEOUT_MS = 12_000L

        /** État du lecteur dans la page (ou dans son cadre) : playing, error ou wait ; relance une vidéo en pause au départ. */
        private const val PROBE = """
            (function () {
              if (window.__yt) return window.__yt;
              var doc = document;
              if (doc.querySelector('.ytp-error, .ytp-error-content')) return 'error';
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

        fun youtubeId(trailer: String): String? {
            val t = trailer.trim()
            if (!t.startsWith("http")) return t.takeIf { Regex("[\\w-]{6,20}").matches(it) }
            return Regex("(?:v=|youtu\\.be/|embed/|shorts/)([\\w-]{6,20})").find(t)?.groupValues?.get(1)
        }

        fun start(context: Context, trailer: String) {
            context.startActivity(Intent(context, TrailerActivity::class.java).putExtra(EXTRA_TRAILER, trailer))
        }
    }
}
