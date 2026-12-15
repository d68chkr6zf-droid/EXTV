package com.extv.player.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.concurrent.thread
import kotlin.coroutines.resume

/**
 * « Envoyer sur la TV » depuis un téléphone ou une tablette, vers ce que la TV sait recevoir
 * d'elle-même, sans EXTV de l'autre côté :
 *  - Chromecast / Google TV / Android TV « Chromecast intégré » (Google Cast, récepteur standard de Google) ;
 *  - TV connectées DLNA / UPnP (Samsung, LG, Philips, Sony, TCL, Hisense…).
 * La TV ouvre elle-même l'adresse du flux : le téléphone arrête sa lecture (une connexion par abonnement).
 */
object TvCast {
    private const val TAG = "TvCast"
    private val main = Handler(Looper.getMainLooper())

    enum class Kind { CAST, DLNA }

    data class Target(
        val id: String,
        val name: String,
        val kind: Kind,
        val castRoute: MediaRouter.RouteInfo? = null,
        val dlnaControlUrl: String? = null,
    )

    /** Ce qui est envoyé à la TV. */
    data class Media(val url: String, val title: String, val live: Boolean, val positionMs: Long)

    // --- Recherche ---------------------------------------------------------------------------

    /**
     * Cherche les TV (Cast et DLNA). [onChange] reçoit la liste complète à chaque nouvelle TV (fil principal).
     * Renvoie la fonction qui arrête la recherche.
     */
    fun discover(context: Context, onChange: (List<Target>) -> Unit): () -> Unit {
        val app = context.applicationContext
        val found = LinkedHashMap<String, Target>()
        var stopped = false
        fun publish() { if (!stopped) onChange(found.values.toList()) }

        // Google Cast : le module Cast enregistre ses TV dans MediaRouter (rien sans les services Google).
        var router: MediaRouter? = null
        var callback: MediaRouter.Callback? = null
        try {
            CastContext.getSharedInstance(app)
            val selector = MediaRouteSelector.Builder()
                .addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID))
                .build()
            val r = MediaRouter.getInstance(app)
            fun refresh() {
                found.keys.filter { it.startsWith("cast:") }.forEach { found.remove(it) }
                r.routes.filter { !it.isDefault && it.isEnabled && it.matchesSelector(selector) }.forEach {
                    found["cast:${it.id}"] = Target("cast:${it.id}", it.name, Kind.CAST, castRoute = it)
                }
                publish()
            }
            val cb = object : MediaRouter.Callback() {
                override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
                override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
                override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
            }
            r.addCallback(selector, cb, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
            router = r
            callback = cb
            refresh()
        } catch (e: Throwable) {
            Log.w(TAG, "Google Cast indisponible sur cet appareil", e)
        }

        // DLNA : recherche SSDP des lecteurs « AVTransport » du réseau, répétée trois fois.
        thread(name = "extv-dlna", isDaemon = true) {
            val seen = HashSet<String>()
            repeat(3) {
                if (stopped) return@thread
                for (location in ssdpSearch()) {
                    if (stopped || !seen.add(location)) continue
                    val device = runCatching { describe(location) }.getOrNull() ?: continue
                    main.post {
                        found["dlna:${device.second}"] = Target("dlna:${device.second}", device.first, Kind.DLNA, dlnaControlUrl = device.second)
                        publish()
                    }
                }
            }
        }

        return {
            stopped = true
            callback?.let { cb -> runCatching { router?.removeCallback(cb) } }
        }
    }

    private fun ssdpSearch(): List<String> {
        val results = ArrayList<String>()
        try {
            DatagramSocket().use { socket ->
                socket.soTimeout = 2_500
                val group = InetAddress.getByName("239.255.255.250")
                for (st in listOf("urn:schemas-upnp-org:service:AVTransport:1", "urn:schemas-upnp-org:device:MediaRenderer:1")) {
                    val msg = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $st\r\n\r\n"
                    val bytes = msg.toByteArray()
                    socket.send(DatagramPacket(bytes, bytes.size, group, 1900))
                }
                val buf = ByteArray(4096)
                val end = System.currentTimeMillis() + 3_000
                while (System.currentTimeMillis() < end) {
                    val packet = DatagramPacket(buf, buf.size)
                    try { socket.receive(packet) } catch (_: SocketTimeoutException) { break }
                    val text = String(packet.data, 0, packet.length)
                    text.lineSequence()
                        .firstOrNull { it.startsWith("LOCATION:", ignoreCase = true) }
                        ?.substringAfter(':')?.trim()
                        ?.let { if (it !in results) results.add(it) }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "recherche DLNA", e)
        }
        return results
    }

    /** Lit la fiche UPnP de la TV : (nom, adresse de commande AVTransport) ou null. */
    private fun describe(location: String): Pair<String, String>? {
        val conn = URL(location).openConnection() as HttpURLConnection
        conn.connectTimeout = 3_000
        conn.readTimeout = 3_000
        val xml = conn.inputStream.use { it.readBytes() }
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }
            .newDocumentBuilder().parse(ByteArrayInputStream(xml))
        val name = doc.getElementsByTagName("friendlyName").item(0)?.textContent?.trim().orEmpty().ifBlank { "TV" }
        val base = doc.getElementsByTagName("URLBase").item(0)?.textContent?.trim()?.ifBlank { null } ?: location
        val services = doc.getElementsByTagName("service")
        for (i in 0 until services.length) {
            val s = services.item(i) as? Element ?: continue
            val type = s.getElementsByTagName("serviceType").item(0)?.textContent.orEmpty()
            if (!type.contains("AVTransport")) continue
            val control = s.getElementsByTagName("controlURL").item(0)?.textContent?.trim() ?: continue
            return name to URL(URL(base), control).toString()
        }
        return null
    }

    // --- Envoi -------------------------------------------------------------------------------

    /** Envoie [media] à [target]. Renvoie null si la TV a accepté, sinon un message en français. */
    suspend fun play(context: Context, target: Target, media: Media): String? {
        return when (target.kind) {
            Kind.CAST -> castPlay(context.applicationContext, target.castRoute ?: return "TV introuvable", media)
            Kind.DLNA -> {
                val control = target.dlnaControlUrl ?: return "TV introuvable"
                withContext(Dispatchers.IO) { dlnaPlay(control, media) }
            }
        }
    }

    /** Le récepteur Cast standard ne lit pas le MPEG-TS brut : en direct, on lui donne la version HLS du flux. */
    private fun castUrl(media: Media): String =
        if (media.live && media.url.contains("/live/") && media.url.endsWith(".ts", ignoreCase = true)) {
            media.url.dropLast(3) + ".m3u8"
        } else {
            media.url
        }

    private fun contentType(url: String): String {
        val path = url.substringBefore('?').lowercase()
        return when {
            path.endsWith(".m3u8") -> "application/x-mpegURL"
            path.endsWith(".ts") -> "video/mp2t"
            path.endsWith(".mkv") -> "video/x-matroska"
            path.endsWith(".avi") -> "video/x-msvideo"
            path.endsWith(".webm") -> "video/webm"
            else -> "video/mp4"
        }
    }

    private suspend fun castPlay(app: Context, route: MediaRouter.RouteInfo, media: Media): String? = withContext(Dispatchers.Main) {
        val cast = try { CastContext.getSharedInstance(app) } catch (e: Throwable) { return@withContext "Google Cast indisponible sur ce téléphone" }
        val sessions = cast.sessionManager
        val session: CastSession? = withTimeoutOrNull(25_000) {
            suspendCancellableCoroutine { cont ->
                val listener = object : SessionManagerListener<CastSession> {
                    fun done(s: CastSession?) {
                        sessions.removeSessionManagerListener(this, CastSession::class.java)
                        if (cont.isActive) cont.resume(s)
                    }
                    override fun onSessionStarted(session: CastSession, sessionId: String) = done(session)
                    override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = done(session)
                    override fun onSessionStartFailed(session: CastSession, error: Int) = done(null)
                    override fun onSessionResumeFailed(session: CastSession, error: Int) = done(null)
                    override fun onSessionStarting(session: CastSession) {}
                    override fun onSessionEnding(session: CastSession) {}
                    override fun onSessionEnded(session: CastSession, error: Int) {}
                    override fun onSessionResuming(session: CastSession, sessionId: String) {}
                    override fun onSessionSuspended(session: CastSession, reason: Int) {}
                }
                cont.invokeOnCancellation { sessions.removeSessionManagerListener(listener, CastSession::class.java) }
                val current = sessions.currentCastSession
                val router = MediaRouter.getInstance(app)
                if (current != null && current.isConnected && router.selectedRoute.id == route.id) {
                    cont.resume(current)
                } else {
                    sessions.addSessionManagerListener(listener, CastSession::class.java)
                    router.selectRoute(route)
                }
            }
        }
        val client = session?.remoteMediaClient ?: return@withContext "La TV n'a pas répondu"
        val url = castUrl(media)
        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply { putString(MediaMetadata.KEY_TITLE, media.title) }
        val info = MediaInfo.Builder(url)
            .setContentType(contentType(url))
            .setStreamType(if (media.live) MediaInfo.STREAM_TYPE_LIVE else MediaInfo.STREAM_TYPE_BUFFERED)
            .setMetadata(metadata)
            .build()
        val request = MediaLoadRequestData.Builder()
            .setMediaInfo(info)
            .setAutoplay(true)
            .setCurrentTime(if (media.live) 0L else media.positionMs)
            .build()
        withTimeoutOrNull(30_000) {
            suspendCancellableCoroutine<String?> { cont ->
                client.load(request).setResultCallback { result ->
                    if (cont.isActive) {
                        cont.resume(if (result.status.isSuccess) null else "La TV n'a pas pu lire ce programme (code ${result.status.statusCode})")
                    }
                }
            }
        } ?: "La TV n'a pas répondu"
    }

    private fun xmlEscape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun dlnaPlay(controlUrl: String, media: Media): String? {
        val mime = contentType(media.url)
        val didl = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"0\" parentID=\"-1\" restricted=\"1\">" +
            "<dc:title>${xmlEscape(media.title)}</dc:title><upnp:class>object.item.videoItem</upnp:class>" +
            "<res protocolInfo=\"http-get:*:$mime:*\">${xmlEscape(media.url)}</res></item></DIDL-Lite>"
        soap(controlUrl, "Stop", "<InstanceID>0</InstanceID>")
        val set = soap(
            controlUrl,
            "SetAVTransportURI",
            "<InstanceID>0</InstanceID><CurrentURI>${xmlEscape(media.url)}</CurrentURI><CurrentURIMetaData>${xmlEscape(didl)}</CurrentURIMetaData>",
        )
        if (set != null) return "La TV a refusé ce programme ($set)"
        val play = soap(controlUrl, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")
        if (play != null) return "La TV n'a pas lancé la lecture ($play)"
        // Reprise à la même minute (film, épisode) : beaucoup de TV n'acceptent la demande qu'une fois la lecture lancée.
        if (!media.live && media.positionMs > 30_000) {
            thread(isDaemon = true) {
                val s = media.positionMs / 1000
                val target = "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
                for (attempt in 0 until 4) {
                    Thread.sleep(3_000)
                    if (soap(controlUrl, "Seek", "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>$target</Target>") == null) break
                }
            }
        }
        return null
    }

    /** Commande UPnP AVTransport. Renvoie null si la TV a répondu OK, sinon un court motif. */
    private fun soap(controlUrl: String, action: String, args: String): String? = try {
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>" +
            "<u:$action xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">$args</u:$action></s:Body></s:Envelope>"
        val conn = URL(controlUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 5_000
        conn.readTimeout = 10_000
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
        conn.setRequestProperty("SOAPAction", "\"urn:schemas-upnp-org:service:AVTransport:1#$action\"")
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        conn.disconnect()
        if (code in 200..299) null else "erreur $code"
    } catch (e: Exception) {
        Log.w(TAG, "DLNA $action", e)
        "TV injoignable"
    }

    /** Même règle que l'assistant Zap : une box, même déclarée comme tablette, n'a pas d'écran tactile. */
    fun isTouchDevice(context: Context): Boolean {
        val pm = context.packageManager
        val tvMode = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK) ==
            android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
        val leanback = pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
        val touchscreen = pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN)
        return touchscreen && !tvMode && !leanback
    }
}

/** Réglages Google Cast : récepteur standard de Google (aucune appli à installer sur la TV). */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions =
        CastOptions.Builder()
            .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
            .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}
