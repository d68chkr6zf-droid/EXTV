package com.extv.player.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.extv.player.App
import com.extv.player.data.ContentType
import com.extv.player.data.Movie
import com.extv.player.data.OfflineFilms
import com.extv.player.player.PlayItem
import com.extv.player.player.PlayQueue

/** Lance la lecture d'un film enregistré (même position de reprise que la version en ligne). */
fun playOffline(context: android.content.Context, e: OfflineFilms.Entry, fromStart: Boolean = false) {
    val f = OfflineFilms.file(context, e) ?: return
    PlayQueue.start(
        context,
        listOf(
            PlayItem(
                Uri.fromFile(f).toString(),
                if (e.isEpisode && e.duration != null) "${e.name} · ${e.duration}" else e.name,
                e.resumeKey,
                if (fromStart) 0L else null,
                if (e.isEpisode) null else ContentType.MOVIE,
                if (e.isEpisode) null else e.id,
            ),
        ),
        0,
        live = false,
    )
}

/** Suit l'état des films hors connexion (rafraîchi chaque seconde tant que l'écran est affiché). */
@Composable
private fun rememberOfflineTick(): Int {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            runCatching { OfflineFilms.pump(context) }
            tick++
            kotlinx.coroutines.delay(1000)
        }
    }
    return tick
}

/**
 * Bouton « Télécharger » de la fiche film, sur téléphone et tablette seulement (pas sur les box TV).
 * Affiche l'avancement, puis « Supprimer du téléphone » une fois le film enregistré.
 */
@Composable
fun OfflineFilmButton(movie: Movie) {
    val context = LocalContext.current
    val toast = rememberToast()
    val tick = rememberOfflineTick()
    var confirmDelete by remember { mutableStateOf(false) }
    val entry = remember(tick) { OfflineFilms.entry(context, movie.id) }
    val status = remember(tick) { entry?.let { OfflineFilms.status(context, it) } }
    when {
        entry == null -> ActionButton("⬇  Télécharger") {
            val error = OfflineFilms.add(context, movie)
            toast(error ?: "Téléchargement lancé (Wi-Fi). Retrouvez le film dans « Films & séries hors connexion ».")
        }
        status?.state == OfflineFilms.State.DONE -> ActionButton(if (confirmDelete) "Confirmer la suppression" else "✓ Téléchargé · Supprimer") {
            if (confirmDelete) {
                OfflineFilms.remove(context, movie.id)
                toast("Film supprimé du téléphone")
                confirmDelete = false
            } else confirmDelete = true
        }
        status?.state == OfflineFilms.State.FAILED -> ActionButton("⟳  Réessayer le téléchargement") { OfflineFilms.retry(context, movie.id) }
        else -> ActionButton(
            when (status?.state) {
                OfflineFilms.State.WAITING -> "⏳ En attente · Annuler"
                else -> "⬇ ${(status?.fraction?.times(100))?.toInt() ?: 0} % · Annuler"
            },
        ) {
            OfflineFilms.remove(context, movie.id)
            toast("Téléchargement annulé")
        }
    }
}

/** Écran « Hors connexion » : les films enregistrés sur le téléphone ou la tablette, lisibles sans Internet. */
@Composable
fun OfflineScreen() {
    val context = LocalContext.current
    val toast = rememberToast()
    val tick = rememberOfflineTick()
    val entries = remember(tick) { OfflineFilms.entries(context) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().padding(screenPadding())) {
        ScreenTitle("Films & séries hors connexion")
        Text(
            "${entries.size} / ${OfflineFilms.MAX} vidéos · ${OfflineFilms.formatBytes(OfflineFilms.usedBytes(context))} utilisés · " +
                "${OfflineFilms.formatBytes(OfflineFilms.freeBytes(context))} libres",
            color = C.TextDim,
            fontSize = 14.sp,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        if (entries.isEmpty()) {
            Text(
                "Aucune vidéo enregistrée.\n\nOuvrez la fiche d'un film et appuyez sur « ⬇ Télécharger », ou sur ⬇ à droite d'un épisode de série (Wi-Fi). " +
                    "Jusqu'à ${OfflineFilms.MAX} films ou épisodes, à regarder ensuite sans Internet, en avion ou en voiture.\n\n" +
                    "Une seule vidéo se télécharge à la fois : pendant ce temps, la TV en direct peut être refusée sur votre abonnement.",
                color = C.Text,
                fontSize = 16.sp,
                lineHeight = 24.sp,
            )
            return@Column
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(entries, key = { it.id }) { e ->
                val status = remember(tick, e.id) { OfflineFilms.status(context, e) }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Surface2).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val poster = OfflineFilms.posterFile(context, e.id)
                    AsyncImage(
                        model = poster.takeIf { it.exists() },
                        contentDescription = e.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.width(72.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp))
                            .background(Brush.linearGradient(placeholderGradient(e.name))),
                    )
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text(e.name, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val meta = listOfNotNull(e.year, e.duration).joinToString("  ·  ")
                        if (meta.isNotBlank()) Text(meta, color = C.Accent, fontSize = 13.sp)
                        val line = when (status.state) {
                            OfflineFilms.State.DONE -> "Prêt · ${OfflineFilms.formatBytes(status.total)}" +
                                App.instance.store.position(e.resumeKey).takeIf { it > 0 }?.let { " · arrêté à ${formatDuration(it)}" }.orEmpty()
                            OfflineFilms.State.WAITING -> "En attente (une vidéo à la fois)"
                            OfflineFilms.State.RUNNING -> "Téléchargement ${(status.fraction * 100).toInt()} %" +
                                (if (status.total > 0) " · ${OfflineFilms.formatBytes(status.done)} / ${OfflineFilms.formatBytes(status.total)}" else "")
                            else -> status.message ?: "En pause"
                        }
                        Text(line, color = if (status.state == OfflineFilms.State.FAILED) C.Error else C.TextDim, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                        if (status.state == OfflineFilms.State.RUNNING || status.state == OfflineFilms.State.PAUSED) {
                            ThinProgress(status.fraction, Modifier.fillMaxWidth().padding(top = 6.dp))
                        }
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            when (status.state) {
                                OfflineFilms.State.DONE -> ActionButton("▶  Lecture", primary = true) { playOffline(context, e) }
                                OfflineFilms.State.FAILED -> ActionButton("⟳  Réessayer") { OfflineFilms.retry(context, e.id) }
                                else -> Unit
                            }
                            ActionButton(if (confirmDelete == e.id) "Confirmer" else if (status.state == OfflineFilms.State.DONE) "Supprimer" else "Annuler") {
                                if (confirmDelete == e.id) {
                                    OfflineFilms.remove(context, e.id)
                                    toast(if (e.isEpisode) "Épisode supprimé" else "Film supprimé")
                                    confirmDelete = null
                                } else confirmDelete = e.id
                            }
                        }
                    }
                }
            }
            item { Box(Modifier.padding(bottom = 24.dp)) }
        }
    }
}

/**
 * Petit bouton rond ⬇ à droite d'un épisode (téléphone / tablette) : télécharge l'épisode, affiche
 * l'avancement, ✓ une fois enregistré (un appui le supprime après confirmation).
 */
@Composable
fun OfflineEpisodeButton(series: com.extv.player.data.Series, ep: com.extv.player.data.Episode) {
    val context = LocalContext.current
    val toast = rememberToast()
    val key = OfflineFilms.episodeKey(ep)
    var tick by remember { mutableIntStateOf(0) }
    val entry = remember(tick) { OfflineFilms.entry(context, key) }
    val status = remember(tick) { entry?.let { OfflineFilms.status(context, it) } }
    // Suivi de l'avancement seulement pendant un téléchargement de cet épisode.
    LaunchedEffect(entry != null && status?.state != OfflineFilms.State.DONE) {
        while (entry != null && status?.state != OfflineFilms.State.DONE) {
            kotlinx.coroutines.delay(1000)
            tick++
        }
    }
    var confirm by remember { mutableStateOf(false) }
    val label = when {
        confirm -> "Supprimer ?"
        entry == null -> "⬇"
        status?.state == OfflineFilms.State.DONE -> "✓"
        status?.state == OfflineFilms.State.FAILED -> "⟳"
        status?.state == OfflineFilms.State.WAITING -> "⏳"
        else -> "${((status?.fraction ?: 0f) * 100).toInt()}%"
    }
    androidx.compose.foundation.layout.Box(
        Modifier.padding(start = 8.dp).clip(RoundedCornerShape(18.dp))
            .background(if (status?.state == OfflineFilms.State.DONE) C.Accent else C.Surface2)
            .clickable {
                when {
                    entry == null -> {
                        val error = OfflineFilms.add(context, series, ep)
                        toast(error ?: "Téléchargement de l'épisode lancé (Wi-Fi)")
                    }
                    status?.state == OfflineFilms.State.FAILED -> OfflineFilms.retry(context, key)
                    confirm -> {
                        OfflineFilms.remove(context, key)
                        toast("Épisode retiré du téléphone")
                        confirm = false
                    }
                    else -> confirm = true
                }
                tick++
            }
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            label,
            color = if (status?.state == OfflineFilms.State.DONE && !confirm) androidx.compose.ui.graphics.Color.Black else C.Text,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
        )
    }
}

