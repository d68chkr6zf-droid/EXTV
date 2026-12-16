package com.extv.player.data

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import com.extv.player.App
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

/**
 * Films et épisodes hors connexion (téléphone / tablette seulement) : jusqu'à [MAX] vidéos au total enregistrées dans le dossier
 * privé de l'appli, lisibles sans Internet depuis l'écran « Hors connexion ».
 *
 * Le téléchargement passe par le gestionnaire de téléchargements d'Android : il continue appli fermée,
 * reprend tout seul après une coupure et s'affiche dans les notifications. Wi-Fi seulement (un film pèse
 * 1 à 4 Go ; Ethernet accepté sur les box). Un seul film à la fois : l'abonnement Xtream n'accepte qu'une connexion, les suivants
 * attendent leur tour. Les fichiers sont effacés avec l'appli (dossier Android/data/com.extv.player).
 *
 * Box Android TV : possible seulement sur un stockage d'au moins 128 Go (mémoire interne, clé USB ou
 * disque branché), choisi par l'abonné parmi ceux trouvés (voir [volumes]).
 */
object OfflineFilms {
    const val MAX = 6

    /** Le gestionnaire de téléchargements a refusé la destination (stockage non accepté). */
    private const val ENQUEUE_FAILED = -1L

    /** Espace libre demandé avant de lancer un film (un film HD dépasse rarement 4 Go). */
    private const val MIN_FREE_BYTES = 4L * 1024 * 1024 * 1024

    data class Entry(
        /** Film : son identifiant ; épisode : « ep » + identifiant (les deux catalogues peuvent se recouper). */
        val id: String,
        val name: String,
        val url: String,
        val ext: String,
        val year: String?,
        val duration: String?,
        val plot: String?,
        /** 0 : en attente de son tour (un téléchargement à la fois). */
        val downloadId: Long,
        /** Position de reprise partagée avec la version en ligne (« movie:… » ou « ep:… »). */
        val resumeKey: String = "movie:$id",
        val isEpisode: Boolean = false,
        /** Dossier où le fichier est enregistré (null : mémoire interne, versions 1.0.289 à 1.0.291). */
        val dir: String? = null,
    ) {
        fun toJson() = JSONObject()
            .put("id", id).put("name", name).put("url", url).put("ext", ext)
            .put("year", year).put("duration", duration).put("plot", plot).put("dl", downloadId)
            .put("rk", resumeKey).put("ep", isEpisode).put("dir", dir)

        companion object {
            fun fromJson(o: JSONObject) = Entry(
                id = o.getString("id"),
                name = o.optString("name"),
                url = o.optString("url"),
                ext = o.optString("ext", "mp4"),
                year = o.optString("year").takeIf { it.isNotBlank() && it != "null" },
                duration = o.optString("duration").takeIf { it.isNotBlank() && it != "null" },
                plot = o.optString("plot").takeIf { it.isNotBlank() && it != "null" },
                downloadId = o.optLong("dl", 0L),
                resumeKey = o.optString("rk").takeIf { it.isNotBlank() } ?: "movie:${o.getString("id")}",
                isEpisode = o.optBoolean("ep", false),
                dir = o.optString("dir").takeIf { it.isNotBlank() && it != "null" },
            )
        }
    }

    enum class State { WAITING, RUNNING, PAUSED, DONE, FAILED }

    data class Status(val state: State, val done: Long, val total: Long, val message: String? = null) {
        val fraction: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    }

    private fun prefs(context: Context) = context.getSharedPreferences("offline_films", Context.MODE_PRIVATE)

    private fun dm(context: Context) = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    @Synchronized
    fun entries(context: Context): List<Entry> {
        val raw = prefs(context).getString("films", null) ?: return emptyList()
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { runCatching { Entry.fromJson(a.getJSONObject(it)) }.getOrNull() }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    private fun save(context: Context, list: List<Entry>) {
        prefs(context).edit().putString("films", JSONArray(list.map { it.toJson() }).toString()).apply()
    }

    fun entry(context: Context, id: String): Entry? = entries(context).find { it.id == id }

    private fun primaryDir(context: Context): File? = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)

    // --- Stockages ------------------------------------------------------------------------------

    /** Taille minimale d'un stockage sur box : « 128 Go » annoncés font environ 115 à 125 Go une fois formatés. */
    private const val BOX_MIN_TOTAL_BYTES = 100_000_000_000L

    data class Volume(val dir: File, val label: String, val total: Long, val free: Long, val eligible: Boolean)

    fun isTouch(context: Context) = TvCast.isTouchDevice(context)

    /**
     * Stockages trouvés sur l'appareil (mémoire interne, carte SD, clés USB et disques branchés), dans le
     * dossier propre à l'appli sur chacun : aucune autorisation demandée.
     */
    fun volumes(context: Context): List<Volume> {
        val dirs = runCatching { context.getExternalFilesDirs(Environment.DIRECTORY_MOVIES).toList() }.getOrDefault(emptyList())
        val touch = isTouch(context)
        return dirs.mapIndexedNotNull { i, d ->
            if (d == null) return@mapIndexedNotNull null
            runCatching {
                d.mkdirs()
                val st = StatFs(d.path)
                val removable = runCatching { Environment.isExternalStorageRemovable(d) }.getOrDefault(i > 0)
                val description = if (android.os.Build.VERSION.SDK_INT >= 24) runCatching {
                    (context.getSystemService(Context.STORAGE_SERVICE) as android.os.storage.StorageManager)
                        .getStorageVolume(d)?.getDescription(context)
                }.getOrNull() else null
                val label = description?.takeIf { it.isNotBlank() }
                    ?: if (i == 0 && !removable) "Mémoire interne" else "Clé USB / disque ${if (dirs.size > 2) i else ""}".trim()
                Volume(d, label, st.totalBytes, st.availableBytes, touch || st.totalBytes >= BOX_MIN_TOTAL_BYTES)
            }.getOrNull()
        }
    }

    /** Stockage choisi sur box (null : pas encore choisi, débranché ou trop petit). Téléphone : mémoire interne. */
    fun target(context: Context): Volume? {
        val all = volumes(context)
        if (isTouch(context)) return all.firstOrNull()
        val chosen = prefs(context).getString("box_dir", null) ?: return null
        return all.find { it.dir.path == chosen && it.eligible }
    }

    fun choose(context: Context, v: Volume) {
        prefs(context).edit().putString("box_dir", v.dir.path).apply()
    }

    /** Box sans stockage choisi : il faut d'abord proposer la liste des stockages. */
    fun needsStorageChoice(context: Context) = !isTouch(context) && target(context) == null

    /** Tuile d'accueil : toujours sur téléphone / tablette ; sur box s'il y a un stockage assez grand ou des vidéos. */
    fun availableHere(context: Context) =
        isTouch(context) || volumes(context).any { it.eligible } || entries(context).isNotEmpty()

    private fun fileName(e: Entry) = "film_${e.id.filter { it.isLetterOrDigit() }}.${e.ext}"

    fun file(context: Context, e: Entry): File? = (e.dir?.let(::File) ?: primaryDir(context))?.let { File(it, fileName(e)) }

    fun posterFile(context: Context, id: String): File = File(File(context.filesDir, "offline_posters"), "${id.filter { it.isLetterOrDigit() }}.jpg")

    /** Espace libre là où les prochains films seront enregistrés. */
    fun freeBytes(context: Context): Long = runCatching {
        val d = target(context)?.dir ?: primaryDir(context) ?: return 0L
        StatFs(d.path).availableBytes
    }.getOrDefault(0L)

    /** Taille occupée par les films déjà enregistrés (ou en cours). */
    fun usedBytes(context: Context): Long = entries(context).sumOf { e -> file(context, e)?.takeIf { it.exists() }?.length() ?: 0L }

    fun episodeKey(ep: Episode) = "ep${ep.id}"

    /** Ajoute le film ; null si c'est parti, sinon le message à afficher. */
    fun add(context: Context, movie: Movie): String? = add(
        context,
        Entry(movie.id, movie.name, movie.streamUrl, extOf(movie.streamUrl), movie.year, movie.duration, movie.plot, 0L),
        movie.poster,
    )

    /** Ajoute l'épisode (même limite de [MAX] vidéos que les films). */
    fun add(context: Context, series: Series, ep: Episode): String? = add(
        context,
        Entry(
            episodeKey(ep),
            "${series.name} · S${ep.season}E${ep.episode}",
            ep.streamUrl,
            extOf(ep.streamUrl),
            "Saison ${ep.season} · épisode ${ep.episode}",
            ep.title.takeIf { it.isNotBlank() },
            ep.plot,
            0L,
            resumeKey = "ep:${ep.id}",
            isEpisode = true,
        ),
        series.cover ?: ep.image,
    )

    private fun extOf(url: String) = url.substringAfterLast('.', "mp4").substringBefore('?').lowercase()
        .takeIf { it.length in 2..4 && it.all(Char::isLetterOrDigit) } ?: "mp4"

    /**
     * Ajoute la vidéo à la liste et lance (ou met en attente) son téléchargement.
     * Renvoie null si c'est parti, sinon le message à afficher.
     */
    private fun add(context: Context, e: Entry, poster: String?): String? {
        val list = entries(context)
        if (list.any { it.id == e.id }) return null
        if (list.size >= MAX) return "Déjà $MAX vidéos hors connexion : supprimez-en une pour en ajouter une autre."
        val target = target(context) ?: return if (isTouch(context)) "Stockage indisponible sur cet appareil."
        else "Choisissez d'abord un stockage d'au moins 128 Go."
        if (target.free < MIN_FREE_BYTES) {
            return "Pas assez de place : il faut au moins 4 Go libres (il reste ${formatBytes(target.free)})."
        }
        save(context, list + e.copy(dir = target.dir.path))
        poster?.takeIf { it.startsWith("http") }?.let { savePoster(context, e.id, it) }
        pump(context)
        return null
    }

    private fun savePoster(context: Context, id: String, url: String) {
        val app = context.applicationContext
        thread(name = "offline-poster") {
            runCatching {
                App.instance.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (!r.isSuccessful) return@use
                    val f = posterFile(app, id)
                    f.parentFile?.mkdirs()
                    r.body?.byteStream()?.use { input -> f.outputStream().use { input.copyTo(it) } }
                }
            }
        }
    }

    /** Supprime le film (fichier, affiche, téléchargement en cours) et passe au suivant. */
    fun remove(context: Context, id: String) {
        val list = entries(context)
        val e = list.find { it.id == id } ?: return
        if (e.downloadId > 0) runCatching { dm(context).remove(e.downloadId) }
        file(context, e)?.delete()
        posterFile(context, id).delete()
        save(context, list.filterNot { it.id == id })
        pump(context)
    }

    /** Relance un film dont le téléchargement a échoué (il repasse en file d'attente). */
    fun retry(context: Context, id: String) {
        val list = entries(context)
        val e = list.find { it.id == id } ?: return
        if (e.downloadId > 0) runCatching { dm(context).remove(e.downloadId) }
        file(context, e)?.delete()
        save(context, list.map { if (it.id == id) it.copy(downloadId = 0L) else it })
        pump(context)
    }

    fun status(context: Context, e: Entry): Status {
        if (e.downloadId == ENQUEUE_FAILED) return Status(State.FAILED, 0, 0, "Échec : ce stockage refuse l'enregistrement")
        if (e.downloadId <= 0) return Status(State.WAITING, 0, 0)
        val c = runCatching { dm(context).query(DownloadManager.Query().setFilterById(e.downloadId)) }.getOrNull()
            ?: return Status(State.FAILED, 0, 0, "Téléchargement introuvable")
        c.use {
            if (!it.moveToFirst()) {
                // Plus connu du gestionnaire (données effacées) : le fichier seul fait foi.
                val f = file(context, e)
                return if (f != null && f.exists() && f.length() > 0) Status(State.DONE, f.length(), f.length())
                else Status(State.FAILED, 0, 0, "Téléchargement interrompu")
            }
            val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            val reason = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
            return when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> Status(State.DONE, done, maxOf(total, done))
                DownloadManager.STATUS_RUNNING -> Status(State.RUNNING, done, total)
                DownloadManager.STATUS_PENDING -> Status(State.RUNNING, done, total, "Démarrage…")
                DownloadManager.STATUS_PAUSED -> Status(State.PAUSED, done, total, pauseText(reason))
                else -> Status(State.FAILED, done, total, failText(reason))
            }
        }
    }

    private fun pauseText(reason: Int) = when (reason) {
        DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "En pause : attend le Wi-Fi"
        DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "En pause : pas de connexion"
        DownloadManager.PAUSED_WAITING_TO_RETRY -> "En pause : nouvel essai dans un instant"
        else -> "En pause"
    }

    private fun failText(reason: Int) = when (reason) {
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "Échec : plus assez de place"
        DownloadManager.ERROR_CANNOT_RESUME -> "Échec : le serveur n'a pas permis de reprendre"
        in 400..599 -> if (reason == 401 || reason == 403) "Échec : le serveur refuse (connexion déjà utilisée ?)" else "Échec : erreur serveur $reason"
        else -> "Échec du téléchargement"
    }

    fun isPlayable(context: Context, e: Entry): Boolean =
        status(context, e).state == State.DONE && file(context, e)?.exists() == true

    /**
     * Lance le film suivant s'il n'y a aucun téléchargement en cours (une seule connexion par abonnement).
     * Appelé à l'ajout, à la suppression, à la fin d'un téléchargement et à l'ouverture des écrans.
     */
    @Synchronized
    fun pump(context: Context) {
        val list = entries(context)
        val busy = list.any { it.downloadId > 0 && status(context, it).state in setOf(State.RUNNING, State.PAUSED) }
        if (busy) return
        val next = list.firstOrNull { it.downloadId == 0L } ?: return
        val id = runCatching {
            file(context, next)?.delete()
            val request = DownloadManager.Request(Uri.parse(SafeDns.urlForSystemResolver(next.url)))
                .addRequestHeader("User-Agent", App.instance.store.userAgent)
                .setTitle(next.name)
                .setDescription(if (next.isEpisode) "EXTV · épisode hors connexion" else "EXTV · film hors connexion")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .apply {
                    val primary = primaryDir(context)
                    if (next.dir == null || next.dir == primary?.path) {
                        setDestinationInExternalFilesDir(context, Environment.DIRECTORY_MOVIES, fileName(next))
                    } else {
                        // Clé USB / disque de la box : dossier de l'appli sur ce stockage.
                        setDestinationUri(Uri.fromFile(File(next.dir, fileName(next))))
                    }
                }
                .setAllowedOverMetered(false)
                .setAllowedOverRoaming(false)
            dm(context).enqueue(request)
        }.getOrNull() ?: ENQUEUE_FAILED
        save(context, list.map { if (it.id == next.id) it.copy(downloadId = id) else it })
    }

    fun formatBytes(b: Long): String = when {
        b >= 1024L * 1024 * 1024 -> String.format(java.util.Locale.FRANCE, "%.1f Go", b / (1024.0 * 1024 * 1024))
        b >= 1024L * 1024 -> "${b / (1024 * 1024)} Mo"
        else -> "${b / 1024} Ko"
    }
}

/** Fin d'un téléchargement (réussi ou non) : le film suivant de la file démarre. */
class OfflineDownloadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == DownloadManager.ACTION_DOWNLOAD_COMPLETE) {
            runCatching { OfflineFilms.pump(context.applicationContext) }
        }
    }
}
