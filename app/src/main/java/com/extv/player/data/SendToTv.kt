package com.extv.player.data

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.extv.player.App
import com.extv.player.player.NativePlayerActivity
import com.extv.player.player.PlayItem
import com.extv.player.player.PlayQueue
import com.extv.player.player.PlayerActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * « Envoyer sur la TV » : EXTV sur un téléphone envoie la chaîne, le film ou l'épisode en cours
 * à EXTV ouvert sur une box du même Wi-Fi, qui le lit avec son propre lecteur et ses réglages.
 *
 * La box écoute sur [PORT] et s'annonce sur le réseau local (NSD / mDNS, type [SERVICE_TYPE]).
 * Le téléphone envoie une ligne JSON (la file de lecture) et reçoit une ligne JSON de réponse.
 * Le serveur n'accepte qu'une connexion par abonnement : le téléphone arrête sa lecture
 * quand la box accepte, et la box attend un peu avant d'ouvrir le flux.
 */
object SendToTv {
    const val PORT = 47811
    const val SERVICE_TYPE = "_extv._tcp."
    private const val TAG = "SendToTv"
    private const val MAX_ITEMS = 3000
    private const val MAX_BYTES = 8 * 1024 * 1024

    /** Délai avant que la box ouvre le flux : le téléphone a le temps de fermer le sien. */
    private const val START_DELAY_MS = 1500L

    private val main = Handler(Looper.getMainLooper())

    /** Écran d'EXTV au premier plan (la box ne peut lancer la lecture que si EXTV est ouvert). */
    @Volatile
    private var foreground: Activity? = null

    /** Port réellement ouvert par la box (0 : réception arrêtée). */
    @Volatile
    var listeningPort: Int = 0
        private set

    // --- Côté box ------------------------------------------------------------------------------

    /** À appeler au lancement : la réception n'est active que sur une box / TV (pas sur un téléphone). */
    fun startReceiver(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) { foreground = activity }
            override fun onActivityPaused(activity: Activity) { if (foreground === activity) foreground = null }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) { if (foreground === activity) foreground = null }
        })
        if (isTouchDevice(app)) return
        thread(name = "extv-send-to-tv", isDaemon = true) {
            val server = try {
                ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(PORT)) }
            } catch (e: Exception) {
                Log.w(TAG, "port $PORT occupé, port libre choisi", e)
                try { ServerSocket(0) } catch (e2: Exception) { Log.w(TAG, "réception impossible", e2); return@thread }
            }
            listeningPort = server.localPort
            main.post { advertise(app, server.localPort) }
            while (true) {
                val socket = try { server.accept() } catch (e: Exception) { Log.w(TAG, "accept", e); break }
                thread(isDaemon = true) { handle(socket) }
            }
        }
    }

    private var registration: NsdManager.RegistrationListener? = null

    private fun advertise(context: Context, port: Int) {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = deviceName()
            serviceType = SERVICE_TYPE
            setPort(port)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) { Log.i(TAG, "annoncé : ${info.serviceName}") }
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) { Log.w(TAG, "annonce refusée $error") }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) {}
        }
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            registration = listener
        } catch (e: Exception) {
            Log.w(TAG, "annonce impossible", e)
        }
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 15_000
            val reply = try {
                val line = readLine(s) ?: return
                receive(JSONObject(line))
            } catch (e: Exception) {
                Log.w(TAG, "demande illisible", e)
                JSONObject().put("ok", false).put("message", "Demande illisible")
            }
            val out = OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8)
            out.write(reply.put("name", deviceName()).toString() + "\n")
            out.flush()
        }
    }

    private fun readLine(s: Socket): String? {
        val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
        val sb = StringBuilder()
        while (true) {
            val c = reader.read()
            if (c < 0 || c == '\n'.code) break
            sb.append(c.toChar())
            if (sb.length > MAX_BYTES) return null
        }
        return sb.toString().ifBlank { null }
    }

    /** Lit la demande du téléphone et lance la lecture sur la box (sur le fil principal). */
    private fun receive(req: JSONObject): JSONObject {
        if (req.optString("action") == "ping") return JSONObject().put("ok", true)
        val arr = req.optJSONArray("items") ?: return JSONObject().put("ok", false).put("message", "Rien à lire")
        val items = (0 until minOf(arr.length(), MAX_ITEMS)).mapNotNull { i -> arr.optJSONObject(i)?.let(::itemFromJson) }
        if (items.isEmpty()) return JSONObject().put("ok", false).put("message", "Rien à lire")
        val index = req.optInt("index", 0).coerceIn(items.indices)
        val live = req.optBoolean("live", false)

        val activity = foreground
            ?: return JSONObject().put("ok", false).put("message", "Ouvrez EXTV sur la TV, puis réessayez")
        main.post {
            // Une seule lecture à la fois : le lecteur déjà ouvert sur la box est fermé d'abord.
            val current = foreground
            if (current is NativePlayerActivity || current is PlayerActivity) current.finish()
            main.postDelayed({
                val ctx = foreground ?: activity
                PlayQueue.start(ctx, items, index, live)
            }, START_DELAY_MS)
        }
        return JSONObject().put("ok", true)
    }

    // --- Côté téléphone ------------------------------------------------------------------------

    data class Box(val name: String, val host: String, val port: Int)

    /**
     * Cherche les box EXTV du réseau. [onFound] est appelé (fil principal) pour chaque box trouvée.
     * Renvoie une fonction qui arrête la recherche.
     */
    fun discover(context: Context, onFound: (Box) -> Unit): () -> Unit {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return {}
        // Android ne résout qu'un service à la fois sur les anciennes versions : file d'attente.
        val pending = ArrayDeque<NsdServiceInfo>()
        var resolving = false
        var stopped = false

        fun next() {
            if (stopped || resolving) return
            val info = pending.removeFirstOrNull() ?: return
            resolving = true
            @Suppress("DEPRECATION")
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, error: Int) {
                    main.post { resolving = false; next() }
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    @Suppress("DEPRECATION")
                    val host = info.host?.hostAddress
                    main.post {
                        resolving = false
                        if (!stopped && host != null) onFound(Box(info.serviceName, host, info.port))
                        next()
                    }
                }
            })
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { Log.w(TAG, "recherche refusée $errorCode") }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post { pending.addLast(info); next() }
            }
            override fun onServiceLost(info: NsdServiceInfo) {}
        }
        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            Log.w(TAG, "recherche impossible", e)
            return {}
        }
        return {
            stopped = true
            try { nsd.stopServiceDiscovery(listener) } catch (_: Exception) {}
        }
    }

    /**
     * Envoie la file de lecture à la box (à appeler hors du fil principal).
     * Renvoie null si la box a accepté, sinon un message d'erreur en français.
     */
    fun send(host: String, port: Int, items: List<PlayItem>, index: Int, live: Boolean, positionMs: Long): String? {
        if (items.isEmpty()) return "Rien à envoyer"
        // Pour une longue liste de chaînes, seules les chaînes autour de celle en cours sont envoyées.
        val from = (index - MAX_ITEMS / 2).coerceAtLeast(0)
        val slice = items.subList(from, minOf(items.size, from + MAX_ITEMS))
        val arr = JSONArray()
        slice.forEachIndexed { i, item -> arr.put(itemToJson(item, if (from + i == index) positionMs else null)) }
        val req = JSONObject().put("action", "play").put("items", arr).put("index", index - from).put("live", live)
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), 5_000)
                s.soTimeout = 10_000
                val out = OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8)
                out.write(req.toString() + "\n")
                out.flush()
                val line = readLine(s) ?: return "La TV n'a pas répondu"
                val reply = JSONObject(line)
                if (reply.optBoolean("ok")) null else reply.optString("message").ifBlank { "La TV a refusé" }
            }
        } catch (e: Exception) {
            Log.w(TAG, "envoi vers $host:$port", e)
            "TV injoignable : vérifiez qu'elle est allumée, sur le même Wi-Fi, avec EXTV ouvert"
        }
    }

    /** Dernière adresse tapée à la main (si la recherche automatique ne trouve rien). */
    fun lastManualHost(context: Context): String =
        context.getSharedPreferences("extv_send_to_tv", Context.MODE_PRIVATE).getString("host", "") ?: ""

    fun saveManualHost(context: Context, host: String) {
        context.getSharedPreferences("extv_send_to_tv", Context.MODE_PRIVATE).edit().putString("host", host).apply()
    }

    // --- Commun --------------------------------------------------------------------------------

    /**
     * Une replay se relance à la minute en cours, comme une lecture simple : la fonction qui
     * recalcule l'adresse ne voyage pas, la box ne peut donc pas y avancer à la minute près.
     */
    private fun itemToJson(item: PlayItem, positionMs: Long?): JSONObject {
        val replay = item.replayUrlAt != null
        val url = if (replay && positionMs != null && positionMs >= 60_000) item.replayUrlAt!!.invoke(positionMs / 60_000 * 60_000) else item.url
        return JSONObject().apply {
            put("url", url)
            put("title", item.title)
            if (!replay) item.resumeKey?.let { put("resumeKey", it) }
            when {
                replay -> put("startAtMs", 0L)
                positionMs != null -> put("startAtMs", positionMs)
            }
            item.historyType?.let { put("historyType", it.name) }
            item.historyId?.let { put("historyId", it) }
            if (!replay) item.durationMs?.let { put("durationMs", it) }
            item.favorite?.let { put("favorite", it.toJson()) }
            item.backupUrl?.let { put("backupUrl", it) }
        }
    }

    private fun itemFromJson(o: JSONObject): PlayItem? {
        val url = o.optString("url").ifBlank { return null }
        return PlayItem(
            url = url,
            title = o.optString("title"),
            resumeKey = o.optString("resumeKey").ifBlank { null },
            startAtMs = if (o.has("startAtMs")) o.optLong("startAtMs") else null,
            historyType = o.optString("historyType").ifBlank { null }?.let { runCatching { ContentType.valueOf(it) }.getOrNull() },
            historyId = o.optString("historyId").ifBlank { null },
            durationMs = if (o.has("durationMs")) o.optLong("durationMs") else null,
            favorite = o.optJSONObject("favorite")?.let { runCatching { Favorite.fromJson(it) }.getOrNull() },
            backupUrl = o.optString("backupUrl").ifBlank { null },
        )
    }

    /** Nom affiché sur le téléphone, ex. « Formuler Z12 Ultra ». */
    fun deviceName(): String {
        val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() }
        val model = Build.MODEL.orEmpty()
        return (if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model").trim().ifBlank { "TV EXTV" }
    }

    /** Adresse IPv4 de l'appareil sur le réseau local (affichée dans Paramètres de la box). */
    fun localAddress(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress
    } catch (_: Exception) {
        null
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
