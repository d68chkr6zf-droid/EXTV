package com.extv.player.player

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.animation.core.tween
import androidx.compose.animation.ExitTransition
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.extv.player.App
import com.extv.player.data.ContentType
import com.extv.player.data.FrenchTnt
import com.extv.player.ui.C
import com.extv.player.ui.FocusTile
import com.extv.player.ui.ExtvTheme
import com.extv.player.ui.formatDuration
import android.view.SurfaceHolder
import android.view.SurfaceView
import dev.jdtech.mpv.MPVLib

/**
 * Troisième lecteur plein écran, basé sur mpv (libmpv + FFmpeg), au choix dans Paramètres › Lecteur vidéo.
 * Très robuste sur les flux abîmés. Même interface et mêmes touches que le lecteur VLC ([PlayerActivity]),
 * seul le moteur de lecture change. Android 8 minimum ; sinon (ou si mpv ne se charge pas) on bascule sur le lecteur Natif.
 * Télécommande : OK = pause / afficher l'interface, ◀ ▶ = reculer / avancer,
 * ▲ ▼ ou CH+/CH- = zapper (live), MENU = format d'image, pistes audio et sous-titres.
 */
class MpvPlayerActivity : ComponentActivity(), MPVLib.EventObserver, SurfaceHolder.Callback {

    private val store get() = App.instance.store

    /** mpv créé et initialisé (une seule instance par processus : MPVLib est global). */
    private var mpvReady = false
    private lateinit var surfaceView: SurfaceView
    private var surfaceReady = false
    /** Flux à ouvrir dès que la surface d'affichage existe. */
    private var pendingUrl: String? = null
    /** Le fichier en cours a été ouvert (sinon une fin de fichier = échec d'ouverture). */
    private var fileLoaded = false
    /**
     * Chaque « loadfile » se termine par exactement une fin de fichier. Celles des flux remplacés (zapping)
     * ou arrêtés (sortie du lecteur) sont ignorées ; seule celle du flux en cours compte.
     */
    private var openFiles = 0
    private var ignoreEnds = 0
    /** Position réelle dans le flux en cours (sans le décalage du replay). */
    private var streamPosMs = 0L

    private var items: MutableList<PlayItem> = mutableListOf()
    private var live = false
    private var pendingSeek = 0L
    private var scaleIndex = 0

    // État affiché par l'interface Compose
    private var index by mutableIntStateOf(0)
    private var overlayVisible by mutableStateOf(true)
    private var menuVisible by mutableStateOf(false)
    private var isPlaying by mutableStateOf(false)
    private var isBuffering by mutableStateOf(true)
    private var bufferPercent by mutableFloatStateOf(0f)
    private var timeMs by mutableLongStateOf(0L)
    private var lengthMs by mutableLongStateOf(0L)
    private var errorText by mutableStateOf<String?>(null)

    private val handler = Handler(Looper.getMainLooper())
    private val hideOverlay = Runnable {
        overlayVisible = false
        selected = -1
    }

    /** Bouton sélectionné dans la barre de commandes (-1 : aucune sélection, ◀ ▶ avancent/reculent). */
    private var selected by mutableIntStateOf(-1)

    private class Control(val id: String, val symbol: String, val size: Int, val action: () -> Unit)

    /** Boutons de la barre, dans l'ordre d'affichage. */
    private fun controls(): List<Control> = buildList {
        // Envoyer sur la TV : à gauche, à l'opposé du « i » (téléphone / tablette seulement).
        // Film hors connexion : fichier du téléphone, la TV ne peut pas le lire.
        if (touchDevice && items.getOrNull(index)?.url?.startsWith("file:") != true) add(Control("tv", "cast", 52) { openSendToTv() })
        if (items.size > 1) add(Control("prev", "⏮", 52) { zap(-1) })
        if (!live) add(Control("rew", "⏪", 52) { seekBy(-10_000) })
        add(Control("play", if (isPlaying) "⏸" else "▶", 72) { togglePause() })
        if (!live) add(Control("fwd", "⏩", 52) { seekBy(10_000) })
        if (items.size > 1) add(Control("next", "⏭", 52) { zap(1) })
        add(Control("info", "i", 52) { openOptions() })
    }

    // « Envoyer sur la TV » (téléphone / tablette seulement) : Chromecast / Google TV ou TV DLNA du Wi-Fi, sans EXTV sur la TV.
    private val touchDevice by lazy { com.extv.player.data.TvCast.isTouchDevice(this) }
    private var sendToTvVisible by mutableStateOf(false)
    private var sendMedia: com.extv.player.data.TvCast.Media? = null

    private fun openSendToTv() {
        handler.removeCallbacks(hideOverlay)
        val item = items.getOrNull(index) ?: return
        val pos = if (live) 0L else (if (items.getOrNull(index)?.replayUrlAt != null) timeMs else streamPosMs).coerceAtLeast(0L)
        // Replay : adresse de l'émission à la minute en cours (la TV ne peut pas recalculer l'adresse).
        val url = item.replayUrlAt?.takeIf { pos >= 60_000 }?.invoke(pos / 60_000 * 60_000) ?: item.url
        sendMedia = com.extv.player.data.TvCast.Media(url, item.title, live, if (item.replayUrlAt != null) 0L else pos)
        sendToTvVisible = true
    }

    @Composable
    private fun SendToTvOverlay() {
        val media = sendMedia ?: return
        com.extv.player.ui.SendToTvDialog(
            media = media,
            onDismiss = {
                sendToTvVisible = false
                showOverlay()
            },
            onSent = { name ->
                sendToTvVisible = false
                android.widget.Toast.makeText(this, "Lecture envoyée sur $name", android.widget.Toast.LENGTH_LONG).show()
                // Une seule connexion par abonnement : le téléphone libère le flux pour la TV.
                finish()
            },
        )
    }

    /** Fermeture des options : la barre de commandes disparaît aussi, sans attendre. */
    private fun closeOptions() {
        menuVisible = false
        handler.removeCallbacks(hideOverlay)
        hideOverlay.run()
    }

    private fun openOptions() {
        handler.removeCallbacks(hideOverlay)
        selected = -1
        menuVisible = true
    }

    // Appui long sur OK : ajoute/retire le programme en cours des favoris.
    private var okLongHandled = false
    private var favVersion by mutableIntStateOf(0)
    private var favMessage by mutableStateOf<String?>(null)
    private val hideFavMessage = Runnable { favMessage = null }

    private fun toggleFavorite() {
        val fav = items.getOrNull(index)?.favorite
        favMessage = if (fav == null) "Ce programme ne peut pas être mis en favori"
        else if (store.toggleFavorite(fav)) "★  ${fav.name} ajouté aux favoris"
        else "☆  ${fav.name} retiré des favoris"
        favVersion++
        handler.removeCallbacks(hideFavMessage)
        handler.postDelayed(hideFavMessage, 2_500)
    }
    private val retryLive = Runnable { playCurrent() }

    /** Direct : si l'image n'avance plus (serveur muet) au-delà de la réserve + 10 s, on rouvre la chaîne. */
    private var lastProgressAt = 0L
    private var userPaused = false
    /** L'image a avancé au moins une fois depuis l'ouverture du flux (le démarrage ne compte pas comme un gel). */
    private var progressed = false
    private var lastDataAt = 0L
    private var lastBufferPercent = -1f
    private val watchLive = object : Runnable {
        override fun run() {
            // Figé : ni image qui avance, ni réserve qui se remplit (mpv qui recharge n'est pas figé).
            val frozen = SystemClock.elapsedRealtime() - maxOf(lastProgressAt, lastDataAt)
            val hasBackup = progressed && items.getOrNull(index)?.backupUrl != null
            val limit = if (hasBackup) BACKUP_AFTER_MS else maxOf(12_000L, store.networkCaching + 10_000L)
            if (live && !userPaused && frozen > limit) {
                if (!tryBackup()) playCurrent()
                return
            }
            handler.postDelayed(this, 1_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        items = PlayQueue.items.toMutableList()
        if (items.isEmpty()) {
            finish()
            return
        }
        index = PlayQueue.index
        live = PlayQueue.live

        if (!startMpv()) {
            // Appareil trop ancien ou bibliothèque mpv absente (ex. processeur x86) : lecteur Natif à la place.
            android.widget.Toast.makeText(this, "Ce lecteur ne marche pas sur cet appareil : lecteur Natif utilisé", android.widget.Toast.LENGTH_LONG).show()
            startActivity(android.content.Intent(this, NativePlayerActivity::class.java))
            finish()
            return
        }

        surfaceView = SurfaceView(this)
        surfaceView.holder.addCallback(this)
        val root = FrameLayout(this)
        root.setBackgroundColor(android.graphics.Color.BLACK)
        root.addView(surfaceView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(
            ComposeView(this).apply { setContent { ExtvTheme(background = false) { Overlay() } } },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        if (mpvReady) playCurrent()
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacksAndMessages(null)
        savePosition()
        pendingUrl = null
        if (mpvReady) {
            ignoreEnds = openFiles
            runCatching { MPVLib.command(arrayOf("stop")) }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        if (mpvReady && owner === this) releaseOwner()
    }

    // --- Moteur mpv ----------------------------------------------------------------------------

    /** Crée et règle mpv selon les Paramètres. false si mpv ne peut pas tourner sur cet appareil. */
    private fun startMpv(): Boolean {
        if (!isSupported()) return false
        // Une instance précédente pas encore détruite (fermeture et réouverture rapides) : on la libère.
        releaseOwner()
        return try {
            MPVLib.create(this)
            owner = this
            val caching = store.networkCaching
            val deinterlace = store.deinterlace
            val opts = linkedMapOf(
                "vo" to "gpu",
                "gpu-context" to "android",
                "opengl-es" to "yes",
                // Décodage matériel (réglage commun avec VLC). Le désentrelacement (Mode sport) a besoin
                // que les images reviennent à mpv : « mediacodec-copy » dans ce cas.
                "hwdec" to when {
                    !store.hwDecoding -> "no"
                    deinterlace -> "mediacodec-copy"
                    else -> "mediacodec,mediacodec-copy"
                },
                "hwdec-codecs" to "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1",
                // Même réglage de sortie audio que VLC (« si pas de son ») : l'autre sortie reste en secours.
                "ao" to if (store.audioOutput == "opensles") "opensles,audiotrack" else "audiotrack,opensles",
                "tls-verify" to "no",
                "user-agent" to store.userAgent,
                // Réserve réseau = « Mémoire tampon réseau » des Paramètres.
                "cache" to "yes",
                "cache-secs" to "${(caching / 1000).coerceAtLeast(1)}",
                "demuxer-readahead-secs" to "${(caching / 1000).coerceAtLeast(1)}",
                "demuxer-max-bytes" to "${64 * 1024 * 1024}",
                "demuxer-max-back-bytes" to "${32 * 1024 * 1024}",
                // Coupures réseau : FFmpeg se reconnecte tout seul au flux HTTP.
                "stream-lavf-o" to "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=5",
                "network-timeout" to "15",
                "deinterlace" to if (deinterlace) "yes" else "no",
                // Français par défaut (audio, et sous-titres avec l'option Malentendants).
                "alang" to "fr,fre,fra,french",
                "slang" to if (store.sdhMode) "fr,fre,fra,french" else "",
                "sid" to if (store.sdhMode) "auto" else "no",
                "sub-scale" to "${SdhSubtitles.SIZES[store.subtitleSize.coerceIn(0, 2)].first}",
                "sub-bold" to "yes",
                "sub-border-size" to if (store.subtitleBackground) "0" else "3",
                "sub-back-color" to if (store.subtitleBackground) "0.0/0.0/0.0/0.75" else "0.0/0.0/0.0/0.0",
                "keep-open" to "no",
                "idle" to "yes",
                "force-window" to "no",
                "input-default-bindings" to "no",
                "save-position-on-quit" to "no",
                "ytdl" to "no",
            )
            if (store.subtitleBackground) opts["sub-border-style"] = "background-box"
            opts.forEach { (k, v) -> MPVLib.setOptionString(k, v) }
            MPVLib.init()
            MPVLib.addObserver(this)
            MPVLib.observeProperty("time-pos", MPVLib.MPV_FORMAT_DOUBLE)
            MPVLib.observeProperty("duration", MPVLib.MPV_FORMAT_DOUBLE)
            MPVLib.observeProperty("pause", MPVLib.MPV_FORMAT_FLAG)
            MPVLib.observeProperty("paused-for-cache", MPVLib.MPV_FORMAT_FLAG)
            MPVLib.observeProperty("cache-buffering-state", MPVLib.MPV_FORMAT_INT64)
            MPVLib.observeProperty("demuxer-cache-time", MPVLib.MPV_FORMAT_DOUBLE)
            mpvReady = true
            true
        } catch (t: Throwable) {
            // UnsatisfiedLinkError (pas de bibliothèque pour ce processeur) ou échec de mpv.
            if (owner === this) runCatching { MPVLib.destroy() }
            owner = null
            false
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (!mpvReady) return
        MPVLib.attachSurface(holder.surface)
        MPVLib.setOptionString("force-window", "yes")
        MPVLib.setPropertyString("vo", "gpu")
        surfaceReady = true
        pendingUrl?.let {
            pendingUrl = null
            send(it)
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (mpvReady) MPVLib.setPropertyString("android-surface-size", "${width}x$height")
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        if (!mpvReady) return
        MPVLib.setPropertyString("vo", "null")
        MPVLib.setOptionString("force-window", "no")
        MPVLib.detachSurface()
    }

    /** Ouvre un flux (tout de suite, ou dès que la surface d'affichage est prête). */
    private fun load(url: String) {
        fileLoaded = false
        streamPosMs = 0L
        if (surfaceReady) send(url) else pendingUrl = url
    }

    private fun send(url: String) {
        ignoreEnds = openFiles
        openFiles++
        MPVLib.command(arrayOf("loadfile", url, "replace"))
    }

    // Événements de mpv : ils arrivent sur le fil de mpv, on les traite sur le fil principal.
    override fun eventProperty(property: String) {}

    override fun eventProperty(property: String, value: Long) {
        if (property == "cache-buffering-state") handler.post { onBuffering(value.toFloat()) }
    }

    override fun eventProperty(property: String, value: Double) {
        handler.post {
            when (property) {
                "time-pos" -> {
                    val ms = (value * 1000).toLong()
                    if (ms != streamPosMs) {
                        streamPosMs = ms
                        lastProgressAt = SystemClock.elapsedRealtime()
                        progressed = true
                        if (pendingTarget == null) timeMs = baseOffset + ms
                    }
                }
                "duration" -> lengthMs = items.getOrNull(index)?.durationMs ?: (value * 1000).toLong()
                "demuxer-cache-time" -> lastDataAt = SystemClock.elapsedRealtime()
            }
        }
    }

    override fun eventProperty(property: String, value: Boolean) {
        handler.post {
            when (property) {
                "pause" -> isPlaying = !value && fileLoaded
                "paused-for-cache" -> isBuffering = value
            }
        }
    }

    override fun eventProperty(property: String, value: String) {}

    override fun event(eventId: Int) {
        handler.post {
            if (!mpvReady) return@post
            when (eventId) {
                MPVLib.MPV_EVENT_FILE_LOADED -> {
                    fileLoaded = true
                    if (pendingSeek > 0) {
                        MPVLib.command(arrayOf("seek", "${pendingSeek / 1000.0}", "absolute"))
                        pendingSeek = 0
                    }
                    handler.postDelayed(ensureAudio, 1500)
                }
                MPVLib.MPV_EVENT_PLAYBACK_RESTART -> {
                    isBuffering = false
                    isPlaying = MPVLib.getPropertyBoolean("pause") != true
                }
                MPVLib.MPV_EVENT_END_FILE -> onEndFile()
            }
        }
    }

    private fun onBuffering(percent: Float) {
        if (percent != lastBufferPercent) {
            lastBufferPercent = percent
            lastDataAt = SystemClock.elapsedRealtime()
        }
        bufferPercent = percent
    }

    /** Fin du fichier : échec d'ouverture si rien n'a été ouvert, sinon fin normale (ou coupure en direct). */
    private fun onEndFile() {
        openFiles = (openFiles - 1).coerceAtLeast(0)
        if (ignoreEnds > 0) {
            ignoreEnds--
            return
        }
        if (pendingUrl != null || isFinishing) return
        isPlaying = false
        if (!fileLoaded) {
            if (tryBackup()) return
            isBuffering = false
            errorText = "Lecture impossible. Vérifiez la connexion ou l'abonnement."
            if (live) handler.postDelayed(retryLive, 5000)
        } else {
            fileLoaded = false
            onEnd()
        }
    }

    // --- Lecture -----------------------------------------------------------------------------

    /** Replay : position (dans l'émission) où démarre le flux en cours, et cible d'avance rapide en attente. */
    private var baseOffset = 0L
    private var pendingTarget by mutableStateOf<Long?>(null)
    private val applyReplaySeek = Runnable {
        val target = pendingTarget ?: return@Runnable
        pendingTarget = null
        playCurrent(target / 60_000 * 60_000, resume = false)
    }

    /** @param resume replay : sans [offset], repartir de la position enregistrée (reprise de lecture). */
    private fun playCurrent(offset: Long = 0L, resume: Boolean = true) {
        handler.removeCallbacks(retryLive)
        handler.removeCallbacks(applyReplaySeek)
        handler.removeCallbacks(watchLive)
        pendingTarget = null
        val item = items.getOrNull(index) ?: return
        lastProgressAt = SystemClock.elapsedRealtime()
        userPaused = false
        progressed = false
        lastDataAt = 0L
        lastBufferPercent = -1f
        if (live) handler.postDelayed(watchLive, 1_000)
        frenchChosen = false
        subtitlesChosen = false
        errorText = null
        // Replay : la reprise se fait en relançant le flux à la minute enregistrée.
        val saved = when {
            item.startAtMs != null -> item.startAtMs
            item.resumeKey != null -> store.position(item.resumeKey)
            else -> 0L
        }
        val replayStart = if (resume && offset == 0L && !live) saved / 60_000 * 60_000 else offset
        baseOffset = if (item.replayUrlAt != null) replayStart else 0L
        timeMs = baseOffset
        lengthMs = item.durationMs ?: 0
        isBuffering = true

        val url = if (item.replayUrlAt != null && baseOffset > 0) item.replayUrlAt.invoke(baseOffset) else item.url
        // mpv (FFmpeg) passe par le DNS de la TV : adresse IP directe si celui-ci bloque le serveur.
        val streamUrl = com.extv.player.data.SafeDns.urlForSystemResolver(url)

        pendingSeek = when {
            live -> 0L
            // Replay : le flux démarre déjà à la bonne minute (baseOffset), pas de saut dans le flux.
            item.replayUrlAt != null -> 0L
            item.startAtMs != null -> item.startAtMs
            item.resumeKey != null -> store.position(item.resumeKey)
            else -> 0L
        }
        // Après un retour en arrière-plan, on reprend toujours à la position enregistrée.
        items[index] = item.copy(startAtMs = null)

        if (item.historyType != null && item.historyId != null) {
            store.addHistory(item.historyType, item.historyId)
            if (item.historyType == ContentType.SERIES && item.resumeKey != null) store.setLastEpisode(item.historyId, item.resumeKey)
        }

        load(streamUrl)
        showOverlay()
    }

    /** Flux de l'abonnement en échec : on passe au direct officiel gratuit de la chaîne, s'il y en a un. */
    private fun tryBackup(): Boolean {
        val at = index
        val item = items.getOrNull(at) ?: return false
        val backup = item.backupUrl ?: return false
        items[at] = item.copy(backupUrl = null)
        isBuffering = true
        errorText = null
        Thread {
            val url = FrenchTnt.resolve(backup)
            handler.post {
                if (isFinishing || isDestroyed || index != at) return@post
                if (url != null) {
                    // L'ancien flux devient le secours : si le nouveau se fige à son tour, on y revient.
                    items[at] = items[at].copy(url = url, backupUrl = item.url)
                    playCurrent()
                } else {
                    isBuffering = false
                    errorText = "Lecture impossible. Vérifiez la connexion ou l'abonnement."
                    if (live) handler.postDelayed(retryLive, 5000)
                }
            }
        }.start()
        return true
    }

    /**
     * Certains fichiers (séries surtout) démarrent avec la piste audio désactivée ou sur une piste
     * illisible : on active la première piste audio disponible.
     */
    private var frenchChosen = false

    private val ensureAudio = Runnable {
        if (!mpvReady) return@Runnable
        val tracks = tracks("audio")
        val current = tracks.firstOrNull { it.selected }
        // Français par défaut (une seule fois par vidéo, pour respecter un choix fait ensuite à la main).
        val french = tracks.firstOrNull { t -> FRENCH.any { t.name.lowercase().contains(it) } }
        if (!frenchChosen && french != null) {
            frenchChosen = true
            if (current?.id != french.id) MPVLib.setPropertyString("aid", "${french.id}")
        } else if (tracks.isNotEmpty() && current == null) {
            MPVLib.setPropertyString("aid", "${tracks.first().id}")
        }
        if ((MPVLib.getPropertyDouble("volume") ?: 100.0) <= 0.0) MPVLib.setPropertyDouble("volume", 100.0)
        chooseSubtitles()
    }

    private class Track(val id: Int, val name: String, val selected: Boolean)

    /** Pistes « audio » ou « sub » du fichier en cours, avec un nom lisible (langue, titre). */
    private fun tracks(type: String): List<Track> {
        if (!mpvReady) return emptyList()
        val count = MPVLib.getPropertyInt("track-list/count") ?: 0
        return (0 until count).mapNotNull { i ->
            if (MPVLib.getPropertyString("track-list/$i/type") != type) return@mapNotNull null
            val id = MPVLib.getPropertyInt("track-list/$i/id") ?: return@mapNotNull null
            val lang = MPVLib.getPropertyString("track-list/$i/lang").orEmpty()
            val title = MPVLib.getPropertyString("track-list/$i/title").orEmpty()
            val codec = MPVLib.getPropertyString("track-list/$i/codec").orEmpty()
            val name = listOf(title, lang, codec.uppercase()).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                .ifBlank { "Piste $id" }
            Track(id, name, MPVLib.getPropertyBoolean("track-list/$i/selected") == true)
        }
    }

    /** Sous-titres choisis pour la vidéo en cours (automatiquement ou à la main dans le menu Info). */
    private var subtitlesChosen = false

    /** Option Malentendants : piste SME/malentendants de préférence, sinon française, une fois par vidéo. */
    private fun chooseSubtitles() {
        if (subtitlesChosen || !store.sdhMode) return
        val tracks = tracks("sub")
        val best = tracks.maxByOrNull { SdhSubtitles.score(it.name, null) } ?: return
        if (SdhSubtitles.score(best.name, null) < 0) return
        subtitlesChosen = true
        if (!best.selected) MPVLib.setPropertyString("sid", "${best.id}")
    }

    /**
     * Rappel « Épisode suivant » : pendant les [NEXT_WINDOW_MS] dernières millisecondes d'un épisode,
     * visible [NEXT_SHOW_MS] puis masqué [NEXT_HIDE_MS], en boucle jusqu'à la fin (la fin réelle de
     * l'épisode n'étant pas connue, générique compris). Rien si la durée est inconnue ou sans épisode suivant.
     */
    private val nextAvailable: Boolean
        get() {
            if (live || index >= items.lastIndex || lengthMs <= 0) return false
            val remaining = lengthMs - timeMs
            if (remaining !in 1..NEXT_WINDOW_MS) return false
            return (NEXT_WINDOW_MS - remaining) % (NEXT_SHOW_MS + NEXT_HIDE_MS) < NEXT_SHOW_MS
        }

    /** Rappel encadré de doré à partir de la [NEXT_PLAIN_COUNT]+1-ième apparition (les premières restent sans cadre). */
    private val nextFramed: Boolean
        get() = (NEXT_WINDOW_MS - (lengthMs - timeMs)) / (NEXT_SHOW_MS + NEXT_HIDE_MS) >= NEXT_PLAIN_COUNT

    /** Épisode pour lequel l'utilisateur a choisi de regarder le générique (touche Retour). */
    private var creditsFor by mutableIntStateOf(-1)
    private val nextShown: Boolean get() = nextAvailable && creditsFor != index && !menuVisible

    private fun playNext() {
        items.getOrNull(index)?.resumeKey?.let { store.savePosition(it, 0) }
        if (index < items.lastIndex) {
            index++
            playCurrent()
        }
    }

    private fun onEnd() {
        if (live) {
            // Un flux live qui s'arrête est en général une coupure : on relance.
            handler.postDelayed(retryLive, 2000)
            return
        }
        items.getOrNull(index)?.resumeKey?.let { store.savePosition(it, 0) }
        if (index < items.lastIndex) {
            index++
            playCurrent()
        } else {
            finish()
        }
    }

    private fun savePosition() {
        if (live || !mpvReady) return
        val item = items.getOrNull(index) ?: return
        val key = item.resumeKey ?: return
        val length = lengthMs
        if (length <= 0) return
        // Replay : position dans l'émission (le flux en cours démarre à baseOffset).
        val pos = if (item.replayUrlAt != null) timeMs else streamPosMs
        store.savePosition(key, if (pos > length * 0.95 || pos < 10_000) 0L else pos)
    }

    private fun togglePause() {
        if (!mpvReady) return
        userPaused = MPVLib.getPropertyBoolean("pause") != true
        lastProgressAt = SystemClock.elapsedRealtime()
        MPVLib.setPropertyBoolean("pause", userPaused)
        isPlaying = !userPaused
        showOverlay()
    }

    private fun seekBy(delta: Long) {
        if (!live && items.getOrNull(index)?.replayUrlAt != null && lengthMs > 0) {
            // Replay : on cumule les appuis puis on relance le flux à la nouvelle heure.
            // Pas d'une minute (5 min en maintenant la touche), le serveur ne gérant que des minutes entières.
            val step = (if (kotlin.math.abs(delta) >= 30_000) 300_000L else 60_000L) * (if (delta < 0) -1 else 1)
            val from = pendingTarget ?: (timeMs / 60_000 * 60_000)
            val target = (from + step).coerceIn(0L, (lengthMs - 60_000).coerceAtLeast(0L))
            pendingTarget = target
            timeMs = target
            handler.removeCallbacks(applyReplaySeek)
            handler.postDelayed(applyReplaySeek, 900)
            showOverlay()
            return
        }
        if (live || lengthMs <= 0) {
            showOverlay()
            return
        }
        val target = (streamPosMs + delta).coerceIn(0L, (lengthMs - 1000).coerceAtLeast(0L))
        MPVLib.command(arrayOf("seek", "${target / 1000.0}", "absolute"))
        streamPosMs = target
        timeMs = target
        showOverlay()
    }

    private fun zap(delta: Int) {
        if (items.size < 2) return
        index = (index + delta).mod(items.size)
        playCurrent()
    }

    private fun cycleScale(): String {
        scaleIndex = (scaleIndex + 1) % SCALES.size
        applyScale(SCALES[scaleIndex].first)
        return SCALES[scaleIndex].second
    }

    /** Format d'image : rapport forcé, image étirée, zoom pour remplir ou taille d'origine. */
    private fun applyScale(mode: String) {
        if (!mpvReady) return
        MPVLib.setPropertyString("video-aspect-override", when (mode) { "16:9" -> "16:9"; "4:3" -> "4:3"; else -> "-1" })
        MPVLib.setPropertyString("keepaspect", if (mode == "stretch") "no" else "yes")
        MPVLib.setPropertyDouble("panscan", if (mode == "fill") 1.0 else 0.0)
        MPVLib.setPropertyString("video-unscaled", if (mode == "original") "yes" else "no")
    }

    private fun showOverlay() {
        overlayVisible = true
        handler.removeCallbacks(hideOverlay)
        handler.postDelayed(hideOverlay, if (selected >= 0) 6000 else 4000)
    }

    // --- Télécommande ------------------------------------------------------------------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (nextShown && event.keyCode == KeyEvent.KEYCODE_BACK) {
            // Retour masque le rappel (pour finir l'épisode tranquillement).
            if (event.action == KeyEvent.ACTION_UP) creditsFor = index
            return true
        }
        if (menuVisible) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_MENU || event.keyCode == KeyEvent.KEYCODE_INFO) {
                if (event.action == KeyEvent.ACTION_UP) closeOptions()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        val code = event.keyCode
        // Barre de commandes active : Retour la referme ; ◀ ▶ passent d'un bouton à l'autre.
        if (overlayVisible && selected >= 0) {
            when (code) {
                KeyEvent.KEYCODE_BACK -> {
                    if (event.action == KeyEvent.ACTION_UP) {
                        handler.removeCallbacks(hideOverlay)
                        hideOverlay.run()
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val n = controls().size
                        selected = (selected + if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1).coerceIn(0, n - 1)
                        showOverlay()
                    }
                    return true
                }
            }
        }
        if (code !in HANDLED_KEYS) return super.dispatchKeyEvent(event)
        // Info : ouverture au relâchement, sinon ce même relâchement refermerait aussitôt le menu.
        if (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_INFO) {
            if (event.action == KeyEvent.ACTION_UP) openOptions()
            return true
        }
        // OK : appui court = action habituelle (au relâchement), appui long = favori.
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount == 0) {
                        okLongHandled = false
                    } else if (!okLongHandled && (event.isLongPress || event.repeatCount >= 2)) {
                        okLongHandled = true
                        toggleFavorite()
                    }
                }
                KeyEvent.ACTION_UP -> if (!okLongHandled && !event.isCanceled) {
                    when {
                        nextShown -> playNext()
                        overlayVisible && selected >= 0 -> {
                            val list = controls()
                            list.getOrNull(selected)?.let { c ->
                                c.action()
                                // Le bouton lecture/pause reste sélectionné après usage.
                                if (c.id != "info") {
                                    selected = controls().indexOfFirst { it.id == c.id }.coerceAtLeast(0)
                                    showOverlay()
                                }
                            }
                        }
                        else -> {
                            // OK affiche la barre avec lecture/pause sélectionné.
                            selected = controls().indexOfFirst { it.id == "play" }
                            showOverlay()
                        }
                    }
                }
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            val step = if (event.repeatCount > 4) 30_000L else 10_000L
            when (code) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> togglePause()
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> seekBy(-step)
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> seekBy(step)
                KeyEvent.KEYCODE_DPAD_UP -> if (live) zap(-1) else showOverlay()
                KeyEvent.KEYCODE_DPAD_DOWN -> if (live) zap(1) else showOverlay()
                KeyEvent.KEYCODE_CHANNEL_UP -> zap(1)
                KeyEvent.KEYCODE_CHANNEL_DOWN -> zap(-1)
                KeyEvent.KEYCODE_MEDIA_NEXT -> if (index < items.lastIndex || live) zap(1)
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (index > 0 || live) zap(-1)
            }
        }
        return true
    }

    // --- Interface superposée ----------------------------------------------------------------

    @Composable
    private fun Overlay() {
        val item = items.getOrNull(index)
        val noRipple = remember { MutableInteractionSource() }
        Box(
            Modifier.fillMaxSize().clickable(interactionSource = noRipple, indication = null) {
                if (overlayVisible) overlayVisible = false else showOverlay()
            },
        ) {
            if (isBuffering && errorText == null) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = C.Accent)
                    if (bufferPercent > 0f) Text("${bufferPercent.toInt()} %", color = Color.White, fontSize = 14.sp)
                }
            }
            errorText?.let {
                Text(
                    it,
                    Modifier.align(Alignment.Center)
                        .background(Color(0xCC000000), RoundedCornerShape(8.dp))
                        .padding(24.dp),
                    color = Color.White,
                    fontSize = 18.sp,
                )
            }
            favMessage?.let {
                Text(
                    it,
                    Modifier.align(Alignment.TopCenter).padding(top = 40.dp)
                        .background(Color(0xE6000000), RoundedCornerShape(24.dp))
                        .padding(horizontal = 22.dp, vertical = 10.dp),
                    color = C.Accent,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            AnimatedVisibility(overlayVisible, Modifier.align(Alignment.TopStart), enter = fadeIn(), exit = fadeOut()) {
                Column(
                    Modifier.fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color(0xDD000000), Color.Transparent)))
                        .padding(horizontal = 48.dp, vertical = 32.dp),
                ) {
                    val isFav = remember(item, favVersion) { item?.favorite?.let { store.isFavorite(it.key) } == true }
                    Text((if (isFav) "★ " else "") + (item?.title ?: ""), color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    if (live) {
                        Text("Chaîne ${index + 1} / ${items.size}  ·  ▲ ▼ pour zapper  ·  OK : commandes  ·  i : options", color = C.TextDim, fontSize = 14.sp)
                    }
                }
            }
            // Commandes tactiles (smartphone / tablette) ; à la télécommande, les touches suffisent.
            AnimatedVisibility(overlayVisible, Modifier.align(Alignment.Center), enter = fadeIn(), exit = fadeOut()) {
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
                    controls().forEachIndexed { i, c -> RoundControl(c.symbol, c.size, i == selected, c.action) }
                }
            }
            AnimatedVisibility(overlayVisible && !live, Modifier.align(Alignment.BottomStart), enter = fadeIn(), exit = fadeOut()) {
                Column(
                    Modifier.fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xDD000000))))
                        .padding(horizontal = 48.dp, vertical = 32.dp),
                ) {
                    LinearProgressIndicator(
                        progress = { if (lengthMs > 0) (timeMs.toFloat() / lengthMs).coerceIn(0f, 1f) else 0f },
                        modifier = Modifier.fillMaxWidth().height(6.dp),
                        color = C.Accent,
                        trackColor = Color(0x55FFFFFF),
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        Text(formatDuration(timeMs), color = Color.White)
                        Spacer(Modifier.weight(1f))
                        Text(
                            when {
                                pendingTarget != null -> "Reprise à ${formatDuration(timeMs)}…"
                                !isPlaying -> "En pause"
                                selected >= 0 -> "◀ ▶ : choisir un bouton  ·  OK : valider  ·  Retour : masquer"
                                items.getOrNull(index)?.replayUrlAt != null -> "OK : commandes  ·  ◀ ▶ : -1 min / +1 min (maintenir : 5 min)  ·  i : options"
                                else -> if (selected >= 0) "◀ ▶ : choisir un bouton  ·  OK : valider  ·  Retour : masquer" else "OK : commandes  ·  ◀ ▶ : -10 s / +10 s  ·  i : options"
                            },
                            color = C.TextDim,
                            fontSize = 14.sp,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(formatDuration(lengthMs), color = Color.White)
                    }
                }
            }
            // Apparition en fondu, disparition nette.
            AnimatedVisibility(nextShown, Modifier.align(Alignment.BottomEnd), enter = fadeIn(tween(NEXT_FADE_MS)), exit = ExitTransition.None) {
                // Petite étiquette semi-transparente (liseré doré pointillé après les premières apparitions) ; OK lance l'épisode suivant.
                val gold = C.Accent.copy(alpha = 0.75f)
                val framed = nextFramed
                Text(
                    "Épisode suivant : press OK",
                    Modifier.padding(32.dp)
                        .drawBehind {
                            if (framed) drawRoundRect(
                                gold,
                                cornerRadius = CornerRadius(10.dp.toPx()),
                                style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))),
                            )
                        }
                        .padding(5.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0x47000000))
                        .clickable { playNext() }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    color = Color(0x9EFFFFFF),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (menuVisible) OptionsMenu(Modifier.align(Alignment.CenterEnd))
            if (sendToTvVisible) SendToTvOverlay()
        }
    }

    @Composable
    private fun RoundControl(symbol: String, size: Int, isSelected: Boolean, onClick: () -> Unit) {
        val isInfo = symbol == "i"
        val scale = if (isSelected) 1.18f else 1f
        val circle = @Composable {
            Box(
                Modifier.size(size.dp)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    .clip(CircleShape)
                    .background(if (isSelected) Color(0xCC1E1A12) else Color(0x99000000))
                    .border(
                        when {
                            isSelected -> 3.dp
                            isInfo -> 2.dp
                            else -> 0.dp
                        },
                        if (isSelected || isInfo) C.Accent else Color.Transparent,
                        CircleShape,
                    )
                    .clickable(onClick = onClick),
                contentAlignment = Alignment.Center,
            ) {
                if (isInfo) GoldenI(size) else if (symbol == "cast") com.extv.player.ui.CastIcon(Modifier.size((size * 0.5f).dp)) else Text(symbol, color = Color.White, fontSize = (size / 2.4).sp)
            }
        }
        if (!isInfo) {
            circle()
            return
        }
        // Cercle doré avec « Info » en dessous ; espace identique au-dessus pour rester aligné avec les autres boutons.
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(22.dp))
            circle()
            Text("Info", color = C.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.height(22.dp).padding(top = 4.dp))
        }
    }

    /** « i » minuscule doré, avec un point bien visible (bouton Options). */
    @Composable
    private fun GoldenI(size: Int) {
        Canvas(Modifier.size((size * 0.5f).dp)) {
            val w = this.size.width
            val h = this.size.height
            val stem = w * 0.2f
            val dot = w * 0.15f
            drawCircle(C.Accent, radius = dot, center = Offset(w / 2, h * 0.16f))
            drawRoundRect(
                C.Accent,
                topLeft = Offset(w / 2 - stem / 2, h * 0.38f),
                size = Size(stem, h * 0.62f),
                cornerRadius = CornerRadius(stem / 2, stem / 2),
            )
        }
    }

    @Composable
    private fun OptionsMenu(modifier: Modifier) {
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        val audio = remember { tracks("audio") }
        val subtitles = remember { listOf(Track(-1, "Désactivés", false)) + tracks("sub") }
        var currentAudio by remember { mutableIntStateOf(audio.firstOrNull { it.selected }?.id ?: -1) }
        var currentSpu by remember { mutableIntStateOf(subtitles.firstOrNull { it.selected }?.id ?: -1) }
        var scaleLabel by remember { mutableStateOf(SCALES[scaleIndex].second) }

        LazyColumn(
            modifier.width(380.dp).fillMaxHeight().background(Color(0xF010141C)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item { Text("Format d'image", color = C.TextDim, fontSize = 14.sp) }
            item { MenuItem("↔  $scaleLabel", first) { scaleLabel = cycleScale() } }
            if (audio.isNotEmpty()) {
                item { Text("Audio", color = C.TextDim, fontSize = 14.sp, modifier = Modifier.padding(top = 12.dp)) }
                items(audio) { t ->
                    MenuItem((if (t.id == currentAudio) "●  " else "○  ") + t.name) {
                        MPVLib.setPropertyString("aid", "${t.id}")
                        currentAudio = t.id
                    }
                }
            }
            if (subtitles.size > 1) {
                item { Text("Sous-titres", color = C.TextDim, fontSize = 14.sp, modifier = Modifier.padding(top = 12.dp)) }
                items(subtitles) { t ->
                    MenuItem((if (t.id == currentSpu) "●  " else "○  ") + t.name) {
                        MPVLib.setPropertyString("sid", if (t.id < 0) "no" else "${t.id}")
                        currentSpu = t.id
                        subtitlesChosen = true
                    }
                }
            }
            item { MenuItem("Fermer") { closeOptions() } }
        }
    }

    @Composable
    private fun MenuItem(label: String, focusRequester: FocusRequester? = null, onClick: () -> Unit) {
        FocusTile(onClick = onClick, modifier = Modifier.fillMaxWidth(), focusRequester = focusRequester) {
            Text(label, Modifier.padding(horizontal = 16.dp, vertical = 12.dp), color = Color.White)
        }
    }

    companion object {
        /** Lecteur qui possède l'instance mpv du processus (MPVLib est global). */
        private var owner: MpvPlayerActivity? = null

        private fun releaseOwner() {
            val o = owner ?: return
            owner = null
            o.mpvReady = false
            runCatching { MPVLib.removeObserver(o) }
            runCatching { MPVLib.destroy() }
        }

        /** mpv peut tourner ici : Android 8 minimum et bibliothèque présente pour ce processeur. */
        fun isSupported(): Boolean {
            if (android.os.Build.VERSION.SDK_INT < 26) return false
            val abis = android.os.Build.SUPPORTED_ABIS.orEmpty()
            return abis.any { it == "arm64-v8a" || it == "armeabi-v7a" }
        }

        private const val NEXT_WINDOW_MS = 5 * 60_000L
        private const val NEXT_SHOW_MS = 20_000L
        private const val NEXT_HIDE_MS = 40_000L
        private const val NEXT_PLAIN_COUNT = 2
        private const val NEXT_FADE_MS = 1500
        /** Direct figé depuis ce délai (après avoir démarré) : bascule sur le flux de secours de la chaîne. */
        private const val BACKUP_AFTER_MS = 4_000L
        private val SCALES = listOf(
            "auto" to "Automatique",
            "stretch" to "Ajuster à l'écran",
            "fill" to "Remplir",
            "16:9" to "16:9",
            "4:3" to "4:3",
            "original" to "Taille d'origine",
        )

        private val HANDLED_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN,
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO,
        )
    }
}

/** Mots qui identifient une piste audio française dans le nom donné par mpv (langue, titre). */
private val FRENCH = listOf("fr", "français", "francais", "french", "vf", "vff", "vfq")
