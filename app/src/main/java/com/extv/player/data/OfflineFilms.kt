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
 * 1 à 4 Go). Un seul film à la fois : l'abonnement Xtream n'accepte qu'une connexion, les suivants
 * attendent leur tour. Les fichiers sont effacés avec l'appli (dossier Android/data/com.extv.player).
 */
object OfflineFilms {
    const val MAX = 6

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
    ) {
        fun toJson() = JSONObject()
            .put("id", id).put("name", name).put("url", url).put("ext", ext)
            .put("year", year).put("duration", duration).put("plot", plot).put("dl", downloadId)
            .put("rk", resumeKey).put("ep", isEpisode)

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

    private fun dir(context: Context): File? = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)

    private fun fileName(e: Entry) = "film_${e.id.filter { it.isLetterOrDigit() }}.${e.ext}"

    fun file(context: Context, e: Entry): File? = dir(context)?.let { File(it, fileName(e)) }

    fun posterFile(context: Context, id: String): File = File(File(context.filesDir, "offline_posters"), "${id.filter { it.isLetterOrDigit() }}.jpg")

    /** Espace libre là où les films sont enregistrés. */
    fun freeBytes(context: Context): Long = runCatching {
        val d = dir(context) ?: return 0L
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
        if (dir(context) == null) return "Stockage indisponible sur cet appareil."
        if (freeBytes(context) < MIN_FREE_BYTES) {
            return "Pas assez de place : il faut au moins 4 Go libres (il reste ${formatBytes(freeBytes(context))})."
        }
        save(context, list + e)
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
        val next = list.firstOrNull { it.downloadId <= 0 } ?: return
        val id = runCatching {
            file(context, next)?.delete()
            val request = DownloadManager.Request(Uri.parse(SafeDns.urlForSystemResolver(next.url)))
                .addRequestHeader("User-Agent", App.instance.store.userAgent)
                .setTitle(next.name)
                .setDescription(if (next.isEpisode) "EXTV · épisode hors connexion" else "EXTV · film hors connexion")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_MOVIES, fileName(next))
                .setAllowedOverMetered(false)
                .setAllowedOverRoaming(false)
            dm(context).enqueue(request)
        }.getOrNull() ?: return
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
