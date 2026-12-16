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
import androidx.compose.foundation.layout.widthIn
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
 * Bouton « Télécharger » de la fiche film (téléphone, tablette, et box avec un stockage de 128 Go ou plus).
 * Affiche l'avancement, puis « Supprimer » une fois le film enregistré.
 */
@Composable
fun OfflineFilmButton(movie: Movie) {
    val context = LocalContext.current
    val toast = rememberToast()
    val tick = rememberOfflineTick()
    var confirmDelete by remember { mutableStateOf(false) }
    val entry = remember(tick) { OfflineFilms.entry(context, movie.id) }
    val status = remember(tick) { entry?.let { OfflineFilms.status(context, it) } }
    var pickStorage by remember { mutableStateOf(false) }
    fun start() {
        val error = OfflineFilms.add(context, movie)
        toast(error ?: "Téléchargement lancé. Retrouvez le film dans « Films & séries hors connexion ».")
    }
    if (pickStorage) StoragePickerDialog(onDismiss = { pickStorage = false }) { pickStorage = false; start() }
    when {
        entry == null -> ActionButton("⬇  Télécharger") {
            if (OfflineFilms.needsStorageChoice(context)) pickStorage = true else start()
        }
        status?.state == OfflineFilms.State.DONE -> ActionButton(if (confirmDelete) "Confirmer la suppression" else "✓ Téléchargé · Supprimer") {
            if (confirmDelete) {
                OfflineFilms.remove(context, movie.id)
                toast("Film supprimé")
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
        // Box : stockage choisi (clé USB, disque…) et bouton pour en changer.
        if (!OfflineFilms.isTouch(context)) {
            var pick by remember { mutableStateOf(false) }
            val target = remember(tick / 5, pick) { OfflineFilms.target(context) }
            if (pick) StoragePickerDialog(onDismiss = { pick = false }) { pick = false }
            Row(Modifier.padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    target?.let { "Stockage : ${it.label}" } ?: "Aucun stockage choisi (128 Go minimum)",
                    color = if (target == null) C.Accent else C.Text,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(end = 12.dp),
                )
                ActionButton(if (target == null) "🔍  Chercher un stockage" else "Changer") { pick = true }
            }
        }
        if (entries.isEmpty()) {
            Text(
                "Aucune vidéo enregistrée.\n\nOuvrez la fiche d'un film et appuyez sur « ⬇ Télécharger », ou sur ⬇ à droite d'un épisode de série. " +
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
                // Vitesse moyenne sur ~10 s (octets reçus entre deux relevés), et temps restant.
                val samples = remember(e.id) { ArrayDeque<Pair<Long, Long>>() }
                val speed = remember(tick, e.id) {
                    if (status.state != OfflineFilms.State.RUNNING) { samples.clear(); 0L } else {
                        val now = System.currentTimeMillis()
                        samples.addLast(now to status.done)
                        while (samples.size > 11) samples.removeFirst()
                        val (t0, b0) = samples.first()
                        if (now - t0 >= 2000) (status.done - b0) * 1000 / (now - t0) else 0L
                    }
                }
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
                                (if (status.total > 0) " · ${OfflineFilms.formatBytes(status.done)} / ${OfflineFilms.formatBytes(status.total)}" else "") +
                                (if (speed > 0) " · ${OfflineFilms.formatBytes(speed)}/s (${speed * 8 / 1_000_000} Mbit/s)" else "") +
                                (if (speed > 0 && status.total > status.done) " · reste ${formatDuration((status.total - status.done) * 1000 / speed)}" else "")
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
    var pickStorage by remember { mutableStateOf(false) }
    fun start() {
        val error = OfflineFilms.add(context, series, ep)
        toast(error ?: "Téléchargement de l'épisode lancé")
        tick++
    }
    if (pickStorage) StoragePickerDialog(onDismiss = { pickStorage = false }) { pickStorage = false; start() }
    val label = when {
        confirm -> "Supprimer ?"
        entry == null -> "⬇"
        status?.state == OfflineFilms.State.DONE -> "✓"
        status?.state == OfflineFilms.State.FAILED -> "⟳"
        status?.state == OfflineFilms.State.WAITING -> "⏳"
        else -> "${((status?.fraction ?: 0f) * 100).toInt()}%"
    }
    val done = status?.state == OfflineFilms.State.DONE && !confirm
    // FocusTile : appui au doigt et touche OK de la télécommande (box).
    FocusTile(
        onClick = {
            when {
                entry == null -> if (OfflineFilms.needsStorageChoice(context)) pickStorage = true else start()
                status?.state == OfflineFilms.State.FAILED -> OfflineFilms.retry(context, key)
                confirm -> {
                    OfflineFilms.remove(context, key)
                    toast("Épisode supprimé")
                    confirm = false
                }
                else -> confirm = true
            }
            tick++
        },
        modifier = Modifier.padding(start = 8.dp),
        shape = RoundedCornerShape(18.dp),
        normalColor = if (done) C.Accent else C.Surface2,
        focusedColor = if (done) androidx.compose.ui.graphics.Color(0xFFFFD27A) else C.SurfaceFocus,
        focusScale = 1.1f,
    ) {
        Text(
            label,
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            color = if (done) androidx.compose.ui.graphics.Color.Black else C.Text,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
        )
    }
}

/**
 * Choix du stockage sur box : liste des stockages trouvés (mémoire interne, clés USB, disques). Seuls ceux
 * d'au moins 128 Go sont choisissables ; « Rechercher à nouveau » après avoir branché une clé ou un disque.
 */
@Composable
fun StoragePickerDialog(onDismiss: () -> Unit, onChosen: () -> Unit) {
    val context = LocalContext.current
    var search by remember { mutableIntStateOf(0) }
    val volumes = remember(search) { OfflineFilms.volumes(context) }
    val firstFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(search) { runCatching { firstFocus.requestFocus() } }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.clip(RoundedCornerShape(16.dp)).background(C.Surface).padding(24.dp).widthIn(max = 520.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Où enregistrer les films ?", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                "Sur une box, il faut un stockage d'au moins 128 Go : la mémoire de la box, une clé USB ou un disque dur branché.",
                color = C.TextDim,
                fontSize = 14.sp,
            )
            var focusGiven = false
            volumes.forEach { v ->
                val text = "${v.label} · ${OfflineFilms.formatBytes(v.free)} libres sur ${OfflineFilms.formatBytes(v.total)}"
                if (v.eligible) {
                    val fr = if (!focusGiven) firstFocus.also { focusGiven = true } else null
                    ActionButton("💾  $text", focusRequester = fr, primary = true) {
                        OfflineFilms.choose(context, v)
                        onChosen()
                    }
                } else {
                    Text("$text · trop petit (moins de 128 Go)", color = C.TextDim, fontSize = 14.sp, modifier = Modifier.padding(vertical = 6.dp))
                }
            }
            if (volumes.none { it.eligible }) {
                Text(
                    "Aucun stockage de 128 Go ou plus trouvé. Branchez une clé USB ou un disque dur, puis « Rechercher à nouveau ».",
                    color = C.Accent,
                    fontSize = 14.sp,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton("🔍  Rechercher à nouveau", focusRequester = if (volumes.none { it.eligible }) firstFocus else null) { search++ }
                ActionButton("Annuler") { onDismiss() }
            }
        }
    }
}
