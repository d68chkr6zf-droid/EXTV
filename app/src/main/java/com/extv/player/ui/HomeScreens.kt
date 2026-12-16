package com.extv.player.ui

import androidx.compose.ui.draw.drawWithContent

import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.draw.drawBehind
import android.app.Activity
import androidx.compose.foundation.background
import com.extv.player.data.AccountInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ExitToApp
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import com.extv.player.data.FavoritesBackup
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.extv.player.App
import com.extv.player.data.RemoteSupport
import com.extv.player.BuildConfig
import com.extv.player.R
import com.extv.player.data.ContentType
import com.extv.player.data.Profile
import com.extv.player.data.ProfileType
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import java.util.UUID

// --- Choix du profil -----------------------------------------------------------------------------

@Composable
fun ProfilesScreen(onOpen: () -> Unit, onAdd: () -> Unit) {
    val app = App.instance
    val profiles = remember { mutableStateListOf(*app.store.profiles().toTypedArray()) }
    var toDelete by remember { mutableStateOf<Profile?>(null) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    Column(
        Modifier.fillMaxSize().padding(screenPadding()).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(24.dp))
        ExtvLogo(40.sp)
        Text("Qui regarde ?", fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 28.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            items(profiles) { p ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    FocusTile(
                        onClick = {
                            app.store.activeProfileId = p.id
                            app.resetRepository()
                            app.parental.relock()
                            onOpen()
                        },
                        modifier = Modifier.size(150.dp),
                        focusRequester = if (p == profiles.first()) first else null,
                        shape = RoundedCornerShape(20.dp),
                        normalColor = C.Surface2,
                        focusScale = 1.08f,
                    ) {
                        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(p.name.take(1).uppercase(), fontSize = 48.sp, fontWeight = FontWeight.Black, color = C.Accent)
                        }
                    }
                    Text(p.name, fontSize = 16.sp, modifier = Modifier.padding(top = 8.dp), maxLines = 1)
                    TextButton(onClick = { toDelete = p }) { Text("Supprimer", color = C.TextDim, fontSize = 12.sp) }
                }
            }
            item {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    FocusTile(
                        onClick = onAdd,
                        modifier = Modifier.size(150.dp),
                        focusRequester = if (profiles.isEmpty()) first else null,
                        shape = RoundedCornerShape(20.dp),
                        normalColor = C.Surface,
                        focusScale = 1.08f,
                    ) {
                        Text("+", Modifier.align(Alignment.Center), fontSize = 56.sp, color = C.TextDim)
                    }
                    Text("Ajouter", fontSize = 16.sp, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
    }

    toDelete?.let { p ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            containerColor = C.Surface2,
            title = { Text("Supprimer « ${p.name} » ?") },
            text = { Text("Les favoris et l'historique de ce profil seront effacés.") },
            confirmButton = {
                TextButton(onClick = {
                    app.store.deleteProfile(p.id)
                    profiles.remove(p)
                    toDelete = null
                }) { Text("Supprimer", color = C.Accent) }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Annuler", color = C.TextDim) } },
        )
    }
}

// --- Ajout d'un compte ---------------------------------------------------------------------------

@Composable
fun AddProfileScreen(onDone: () -> Unit) {
    val app = App.instance
    val scope = rememberCoroutineScope()
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    fun submit() {
        errorMsg = if (username.isBlank() || password.isBlank()) "Renseignez le nom d'utilisateur et le mot de passe." else null
        if (errorMsg != null) return
        // Le serveur est fixé dans l'application et n'est jamais affiché.
        val profile = Profile(
            id = UUID.randomUUID().toString(),
            name = username.trim(),
            type = ProfileType.XTREAM,
            server = BuildConfig.DEFAULT_SERVER,
            username = username.trim(),
            password = password.trim(),
            m3uUrl = "",
            epgUrl = "",
        )
        busy = true
        scope.launch {
            val result = runCatching {
                val repo = app.createRepository(profile)
                val info = repo.accountInfo() ?: throw IllegalStateException("Connexion impossible, réessayez plus tard")
                if (!info.authenticated) throw IllegalStateException("Nom d'utilisateur ou mot de passe incorrect")
            }
            busy = false
            result.onSuccess {
                app.store.saveProfile(profile)
                app.store.activeProfileId = profile.id
                app.resetRepository()
                onDone()
            }.onFailure {
                // Ne jamais afficher l'adresse du serveur dans un message d'erreur.
                val host = BuildConfig.DEFAULT_SERVER.substringAfter("://")
                errorMsg = (if (it is IllegalStateException) it.message else com.extv.player.data.Net.friendlyMessage(it))
                    ?.takeUnless { m -> m.contains(host, ignoreCase = true) || m.contains("http", ignoreCase = true) }
                    ?: "Connexion impossible, réessayez plus tard"
            }
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(screenPadding()).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ExtvLogo(34.sp)
            Text("Connexion", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
            Field("Nom d'utilisateur", username, focusRequester = first) { username = it }
            Field("Mot de passe", password, secret = true) { password = it }
            errorMsg?.let { Text(it, color = C.Error) }
            ActionButton(if (busy) "Connexion…" else "Se connecter", primary = true) { if (!busy) submit() }
            Text("Utilisez uniquement des abonnements et contenus dont vous détenez les droits.", color = C.TextDim, fontSize = 12.sp)
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    keyboard: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
    focusRequester: FocusRequester? = null,
    onChange: (String) -> Unit,
) {
    // Le mot de passe reste visible en clair pour vérifier la saisie (pas de correction automatique).
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().let { if (focusRequester != null) it.focusRequester(focusRequester) else it },
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = C.Accent, focusedLabelColor = C.Accent),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = !secret),
    )
}

// --- Accueil -------------------------------------------------------------------------------------

private class CatalogStatus(val count: Int? = null, val loading: Boolean = true, val error: String? = null)

@Composable
fun HomeScreen(onNavigate: (String) -> Unit, onSwitchProfile: () -> Unit) {
    val app = App.instance
    val repo = app.repository() ?: return
    val context = LocalContext.current
    val activity = context as? Activity
    var askAnyDesk by remember { mutableStateOf(false) }
    // Retour à l'accueil après « Aller essayer » : Zap revient tout seul sur sa question.
    var showZap by remember { mutableStateOf(ZapSession.pending()) }
    if (showZap) {
        ZapAssistant(
            onDismiss = { showZap = false },
            onAnyDesk = {
                showZap = false
                if (!openAssistance(context)) askAnyDesk = true
            },
        )
    }
    if (askAnyDesk) {
        AssistanceSetupDialog(
            onDismiss = { askAnyDesk = false },
            onReady = {
                askAnyDesk = false
                RemoteSupport.launch(context)
            },
        )
    }

    val scope = rememberCoroutineScope()
    val size = windowSize()
    val compact = size == WindowSize.Compact
    // Grille horizontale sur TV, et sur smartphone/tablette tenus en paysage.
    val config = LocalConfiguration.current
    val grid = size == WindowSize.Expanded || (!compact && config.screenWidthDp > config.screenHeightDp)
    val account = rememberLoader(app.store.activeProfileId) { repo.accountInfo() }
    val now = rememberNow()
    val statuses = remember { mutableStateMapOf<ContentType, CatalogStatus>() }
    val first = remember { FocusRequester() }

    fun load(type: ContentType, force: Boolean = false) {
        scope.launch {
            statuses[type] = CatalogStatus(loading = true)
            statuses[type] = runCatching {
                if (force) repo.refresh(type)
                when (type) {
                    ContentType.LIVE -> repo.liveChannels(null).size
                    ContentType.MOVIE -> repo.movies(null).size
                    ContentType.SERIES -> repo.series(null).size
                }
            }.fold({ CatalogStatus(it, false) }, { CatalogStatus(null, false, com.extv.player.data.Net.friendlyMessage(it)) })
        }
    }
    LaunchedEffect(Unit) {
        runCatching { first.requestFocus() }
        ContentType.values().forEach { if (statuses[it] == null) load(it) }
    }

    fun isLoading(type: ContentType) = statuses[type]?.loading != false

    fun statusText(type: ContentType, unit: String): String {
        val s = statuses[type] ?: return "Chargement…"
        return when {
            s.loading -> "Chargement…"
            s.error != null -> "Erreur : ${s.error}"
            else -> "${s.count} $unit · mis à jour ${timeAgo(repo.loadedAt(type), now)}"
        }
    }

    val live: @Composable (Modifier) -> Unit = { m ->
        MainTile("TV en direct", R.drawable.ic_live, C.LiveGradient, statusText(ContentType.LIVE, "chaînes"), m, first,
            loading = isLoading(ContentType.LIVE), onRefresh = { load(ContentType.LIVE, true) }) { onNavigate(Routes.LIVE) }
    }
    val movies: @Composable (Modifier) -> Unit = { m ->
        MainTile("Films", R.drawable.ic_movie, C.MoviesGradient, statusText(ContentType.MOVIE, "films"), m,
            loading = isLoading(ContentType.MOVIE), onRefresh = { load(ContentType.MOVIE, true) }) { onNavigate(Routes.MOVIES) }
    }
    val series: @Composable (Modifier) -> Unit = { m ->
        MainTile("Séries", R.drawable.ic_series, C.SeriesGradient, statusText(ContentType.SERIES, "séries"), m,
            loading = isLoading(ContentType.SERIES), onRefresh = { load(ContentType.SERIES, true) }) { onNavigate(Routes.SERIES) }
    }
    // Tuile hors connexion : téléphone / tablette, ou box avec un stockage de 128 Go ou plus (ou des vidéos déjà enregistrées).
    val offlineTile = remember { com.extv.player.data.OfflineFilms.availableHere(context) }
    val smallTiles: @Composable (Modifier) -> Unit = { m ->
        SmallTile("Favoris\nTV en direct", R.drawable.ic_fav_tv, m) { onNavigate(Routes.FAV_TV) }
        SmallTile("Favoris\nFilms & Séries", R.drawable.ic_fav_vod, m) { onNavigate(Routes.FAV_VOD) }
        SmallTile("Replay", R.drawable.ic_replay, m) { onNavigate(Routes.REPLAY) }
        if (offlineTile) SmallTile("Films & séries\nhors connexion", R.drawable.ic_offline, m) { onNavigate(Routes.OFFLINE) }
    }
    // --- Sauvegarde / réintégration des favoris sur le boîtier ---
    val toast = rememberToast()
    fun backupFavorites() {
        runCatching {
            val count = app.store.favorites().size
            if (count == 0) {
                toast("Aucun favori à sauvegarder")
                return
            }
            val json = app.store.exportFavorites()
            FavoritesBackup.save(context, json)
            FavoritesBackup.saveImage(context, json)
            toast("$count favori(s) sauvegardé(s) dans le boîtier")
        }.onFailure { toast("Sauvegarde impossible : ${it.message}") }
    }
    fun importFrom(json: String?) {
        if (json == null) {
            toast("Aucune sauvegarde trouvée")
            return
        }
        runCatching { app.store.importFavorites(json) }
            .onSuccess { n -> toast(if (n == 0) "Favoris déjà à jour" else "$n favori(s) réintégré(s)") }
            .onFailure { toast("Fichier de sauvegarde illisible") }
    }
    // Dernier recours : le sélecteur de fichiers d'Android (absent sur certaines TV).
    val pickBackup = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) importFrom(runCatching { FavoritesBackup.read(context, uri) }.getOrNull()) }
    fun restoreFromImageOrPicker() {
        val json = runCatching { FavoritesBackup.loadImage(context) }.getOrNull()
        if (json != null) {
            importFrom(json)
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            runCatching { pickBackup.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*")) }
                .onSuccess { toast("Choisissez le fichier ${FavoritesBackup.FILE_NAME} dans Download/EXTV") }
                .onFailure { toast("Aucune sauvegarde trouvée") }
        } else {
            importFrom(null)
        }
    }
    var pendingPermissionAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        if (granted.values.all { it }) pendingPermissionAction?.invoke() else toast("Autorisation refusée : impossible de lire la sauvegarde")
        pendingPermissionAction = null
    }
    fun withPermissions(perms: Array<String>, action: () -> Unit) {
        val missing = perms.filter {
            androidx.core.content.ContextCompat.checkSelfPermission(context, it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) action() else {
            pendingPermissionAction = action
            permissionLauncher.launch(missing.toTypedArray())
        }
    }
    fun restoreFavorites() {
        // 1) Fichier créé par cette installation ; 2) copie image (après réinstallation) ; 3) sélecteur.
        val own = runCatching { FavoritesBackup.load(context) }.getOrNull()
        if (own != null) importFrom(own) else withPermissions(FavoritesBackup.imageReadPermissions, ::restoreFromImageOrPicker)
    }
    val writePermissions = if (FavoritesBackup.needsStoragePermission) {
        arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
    } else {
        emptyArray()
    }

    val expiration = account.value?.expDate?.let { "Abonnement valable jusqu'au ${formatLongDate(it)}" }
    account.value?.expDate?.let { ExpiryWarning(it) }
    // Connexions en cours. Le serveur compte encore un moment la chaîne ou le film que cet appareil vient de
    // quitter : pendant 2 min après le retour sur l'accueil, cette connexion est comptée comme la nôtre (sinon
    // « 2 utilisateurs » s'affichait à tort, signalé par JONATHAN le 16/12/2026), et le compteur est relu
    // toutes les 5 s au lieu de 30 s. Rien n'est lu pendant qu'un lecteur est ouvert par-dessus l'accueil.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val resumedAt = androidx.compose.runtime.produceState(System.currentTimeMillis(), lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) value = System.currentTimeMillis()
        }
        lifecycle.addObserver(observer)
        awaitDispose { lifecycle.removeObserver(observer) }
    }
    val connections = androidx.compose.runtime.produceState<Pair<Int, Int?>?>(null, app.store.activeProfileId) {
        lifecycle.currentStateFlow.collectLatest { state ->
            if (!state.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@collectLatest
            while (true) {
                val grace = System.currentTimeMillis() - resumedAt.value < 120_000
                runCatching { repo.accountInfo() }.getOrNull()?.let {
                    val active = it.activeConnections ?: 0
                    value = (if (grace) maxOf(1, active) else active + 1) to it.maxConnections
                }
                kotlinx.coroutines.delay(if (grace) 5_000 else 30_000)
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(screenPadding())) {
        TopBar(
            compact = compact,
            now = now,
            users = connections.value?.first,
            maxUsers = connections.value?.second,
            onBackupFavorites = { withPermissions(writePermissions, ::backupFavorites) },
            onRestoreFavorites = { restoreFavorites() },
            onProfiles = onSwitchProfile,
            onSettings = { onNavigate(Routes.SETTINGS) },
            onExit = { activity?.finish() },
            onSupport = { showZap = true },
        )
        Spacer(Modifier.height(if (compact || config.screenHeightDp < 500) 14.dp else 24.dp))
        if (grid) {
            val gap = if (size == WindowSize.Expanded) 20.dp else 12.dp
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                live(Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.weight(1.75f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    Row(Modifier.weight(1.7f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        movies(Modifier.weight(1f).fillMaxHeight())
                        series(Modifier.weight(1f).fillMaxHeight())
                    }
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        smallTiles(Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
        } else {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                live(Modifier.fillMaxWidth().height(if (compact) 180.dp else 240.dp))
                Row(Modifier.fillMaxWidth().height(if (compact) 160.dp else 210.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    movies(Modifier.weight(1f).fillMaxHeight())
                    series(Modifier.weight(1f).fillMaxHeight())
                }
                Row(Modifier.fillMaxWidth().height(if (compact) 84.dp else 100.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    smallTiles(Modifier.weight(1f).fillMaxHeight())
                }
                expiration?.let { Text(it, color = C.TextDim, fontSize = 13.sp, modifier = Modifier.align(Alignment.CenterHorizontally)) }
            }
        }
        if (grid) {
            expiration?.let {
                Text(it, color = C.TextDim, fontSize = 14.sp, modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 14.dp))
            }
        }
    }
}

@Composable
private fun TopBar(
    compact: Boolean,
    now: Long,
    users: Int?,
    maxUsers: Int?,
    onBackupFavorites: () -> Unit,
    onRestoreFavorites: () -> Unit,
    onProfiles: () -> Unit,
    onSettings: () -> Unit,
    onExit: () -> Unit,
    onSupport: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        ExtvLogo(if (compact) 26.sp else 32.sp)
        if (!compact) {
            // Prend la place libre et se raccourcit (…) plutôt que de toucher les boutons de droite.
            Text(
                "${formatHour(now)}   ${formatLongDate(now)}",
                fontSize = 17.sp,
                color = C.TextDim,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 32.dp, end = 16.dp),
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        if (users != null) {
            // Nombre d'appareils qui utilisent l'abonnement : cet appareil + ceux qui regardent ailleurs.
            val over = maxUsers != null && users > maxUsers
            Row(
                Modifier.clip(RoundedCornerShape(24.dp))
                    .background(if (over) Color(0xFF8B1A1A) else C.Surface2)
                    .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = if (compact) 6.dp else 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Person, contentDescription = null, tint = if (over) Color.White else C.TextDim, modifier = Modifier.size(16.dp))
                Text(
                    if (users > 1) "$users utilisateurs" else "1 utilisateur",
                    color = if (over) Color.White else C.TextDim,
                    fontSize = 14.sp,
                    fontWeight = if (over) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
            Spacer(Modifier.width(if (compact) 8.dp else 16.dp))
        }
        val gap = if (compact) 8.dp else 12.dp
        val btn = if (compact) 40.dp else 46.dp
        StarArrowButton(up = true, "Sauvegarder les favoris", btn, onBackupFavorites)
        Spacer(Modifier.width(gap))
        StarArrowButton(up = false, "Réintégrer les favoris", btn, onRestoreFavorites)
        Spacer(Modifier.width(gap))
        RoundIconButton(Icons.Default.Person, "Profils", btn, onProfiles)
        Spacer(Modifier.width(gap))
        RoundIconButton(Icons.Default.Settings, "Paramètres", btn, onSettings)
        if (!compact) {
            Spacer(Modifier.width(gap))
            RoundIconButton(Icons.Default.ExitToApp, "Quitter", btn, onExit)
        }
        Spacer(Modifier.width(gap))
        SupportButton(compact, btn, onSupport)
    }
}

/**
 * Bouton « Assistant Zap » en haut à droite : ouvre Zap. Tête de Zap qui cligne des yeux, et une étincelle
 * dorée qui fait sans arrêt le tour du bouton pour signaler sa présence (option 3 choisie par JONATHAN).
 */
@Composable
private fun SupportButton(compact: Boolean, size: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    val spin = androidx.compose.animation.core.rememberInfiniteTransition(label = "zapSpark")
    val angle by spin.animateFloat(
        0f, 360f,
        androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(3000, easing = androidx.compose.animation.core.LinearEasing),
        ),
        label = "angle",
    )
    FocusTile(onClick = onClick, modifier = Modifier.height(size), shape = RoundedCornerShape(size / 2), normalColor = C.Surface2, focusScale = 1.08f) { focused ->
        // L'angle n'est lu qu'au dessin : seule la bordure est redessinée, rien n'est recomposé.
        Box(
            Modifier.matchParentSize().drawBehind {
                val w = 2.dp.toPx()
                val cx = this.size.width / 2
                val cy = this.size.height / 2
                val gold = C.Accent.toArgb()
                val clear = android.graphics.Color.TRANSPARENT
                val shader = android.graphics.SweepGradient(
                    cx, cy,
                    intArrayOf(clear, clear, android.graphics.Color.argb(40, 232, 176, 75), gold, android.graphics.Color.WHITE, clear),
                    floatArrayOf(0f, 0.75f, 0.8f, 0.92f, 0.95f, 0.97f),
                )
                shader.setLocalMatrix(android.graphics.Matrix().apply { setRotate(angle, cx, cy) })
                drawRoundRect(
                    androidx.compose.ui.graphics.ShaderBrush(shader),
                    topLeft = androidx.compose.ui.geometry.Offset(w / 2, w / 2),
                    size = androidx.compose.ui.geometry.Size(this.size.width - w, this.size.height - w),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius((this.size.height - w) / 2),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(w),
                )
            },
        )
        Row(
            Modifier.align(Alignment.Center).padding(start = if (compact) 4.dp else 5.dp, end = if (compact) 4.dp else 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ZapHead(Modifier.size(size * 0.78f))
            if (!compact) {
                Text("Assistant Zap", color = if (focused) C.Text else C.TextDim, modifier = Modifier.padding(start = 8.dp), maxLines = 1)
            }
        }
    }
}

@Composable
private fun MainTile(
    title: String,
    icon: Int,
    gradient: List<Color>,
    status: String,
    modifier: Modifier,
    focusRequester: FocusRequester? = null,
    loading: Boolean = false,
    onRefresh: () -> Unit,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    // Pendant le chargement : tuile grisée et inactive, pour ne pas ouvrir une liste encore vide.
    val colors = if (loading) listOf(Color(0xFF4A4A50), Color(0xFF2E2E33)) else gradient
    Column(modifier.clip(shape).background(Brush.linearGradient(colors))) {
        FocusTile(
            onClick = { if (!loading) onClick() },
            modifier = Modifier.weight(1f).fillMaxWidth(),
            focusRequester = focusRequester,
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
            normalColor = Color.Transparent,
            focusedColor = Color(0x26FFFFFF),
            focusScale = 1f,
        ) {
            TileLabel(title, icon)
            if (loading) {
                Box(Modifier.matchParentSize().background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        androidx.compose.material3.CircularProgressIndicator(color = C.Accent, modifier = Modifier.size(42.dp))
                        Text("Chargement en cours…", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.padding(top = 10.dp))
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().background(Color(0x40000000)).padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(status, Modifier.weight(1f), fontSize = 12.sp, color = Color(0xE6FFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis)
            FocusTile(onClick = onRefresh, modifier = Modifier.size(34.dp), shape = CircleShape, normalColor = Color(0x33FFFFFF), focusScale = 1.15f) {
                Icon(Icons.Default.Refresh, contentDescription = "Actualiser", tint = Color.White, modifier = Modifier.align(Alignment.Center).size(18.dp))
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.TileLabel(title: String, icon: Int) {
    // Tuile basse (smartphone en paysage) : icône et texte réduits pour que le titre reste lisible.
    BoxWithConstraints(Modifier.matchParentSize(), contentAlignment = Alignment.Center) {
        val small = maxHeight < 130.dp
        Column(Modifier.padding(if (small) 4.dp else 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(painterResource(icon), contentDescription = null, tint = Color.White, modifier = Modifier.size(if (small) 36.dp else 64.dp))
            Text(
                title.uppercase(),
                fontSize = if (small) 17.sp else 22.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.5.sp,
                color = Color.White,
                modifier = Modifier.padding(top = if (small) 4.dp else 8.dp),
            )
        }
    }
}

@Composable
private fun SmallTile(label: String, icon: Int, modifier: Modifier, onClick: () -> Unit) {
    FocusTile(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        normalColor = C.Surface2,
        focusedColor = C.SurfaceFocus,
    ) { focused ->
        if (windowSize() == WindowSize.Compact) {
            Column(Modifier.align(Alignment.Center).padding(horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(painterResource(icon), contentDescription = null, tint = if (focused) C.Accent else C.Text, modifier = Modifier.size(24.dp))
                FittingLabel(label.uppercase(), 11f, FontWeight.Bold, 0f, Modifier.padding(top = 6.dp), center = true)
            }
        } else {
            Row(Modifier.align(Alignment.Center).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(icon), contentDescription = null, tint = if (focused) C.Accent else C.Text, modifier = Modifier.size(26.dp))
                FittingLabel(label.uppercase(), 13f, FontWeight.Bold, 0.5f, Modifier.padding(start = 10.dp))
            }
        }
    }
}

/** Étoile avec une flèche : vers le haut = sauvegarder les favoris, vers le bas = les réintégrer. */
@Composable
private fun StarArrowButton(up: Boolean, description: String, size: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    FocusTile(onClick = onClick, modifier = Modifier.size(size), shape = CircleShape, normalColor = C.Surface2, focusScale = 1.12f) { focused ->
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Star, contentDescription = description, tint = C.Accent, modifier = Modifier.size(size * 0.34f))
                Icon(
                    if (up) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    tint = if (focused) C.Text else C.Accent,
                    modifier = Modifier.size(size * 0.30f),
                )
            }
            // « Export » = sauvegarde des favoris, « Import » = récupération.
            Text(
                if (up) "Export" else "Import",
                color = if (focused) C.Text else C.TextDim,
                fontSize = (size.value * 0.19f).sp,
                lineHeight = (size.value * 0.2f).sp,
                maxLines = 1,
            )
        }
    }
}

/** Avertissement affiché une fois par lancement quand l'abonnement se termine dans moins de [EXPIRY_WARNING_DAYS] jours. */
private const val EXPIRY_WARNING_DAYS = 7
/** Allumage de l'écran pour lequel l'alerte a déjà été fermée (-1 : jamais). */
private var expiryWarningClosedAt = -1

@Composable
private fun ExpiryWarning(expDate: Long) {
    val daysLeft = ((expDate - System.currentTimeMillis()) / 86_400_000L).toInt()
    // Affichée à chaque ouverture d'EXTV et à chaque fois que la TV sort de veille.
    val wake by App.instance.screenOnCount
    var closedAt by remember { mutableIntStateOf(expiryWarningClosedAt) }
    val visible = closedAt != wake && daysLeft in 0 until EXPIRY_WARNING_DAYS
    if (!visible) return
    val ok = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { ok.requestFocus() } }
    fun close() {
        expiryWarningClosedAt = wake
        closedAt = wake
    }
    val remaining = when (daysLeft) {
        0 -> "aujourd'hui"
        1 -> "demain"
        else -> "dans $daysLeft jours"
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { close() },
        containerColor = C.Surface2,
        title = {
            Text(
                "⚠️ ATTENTION ⚠️",
                Modifier.fillMaxWidth(),
                color = C.Accent,
                fontWeight = FontWeight.Bold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        },
        text = {
            Text(
                "Votre abonnement arrive à terme $remaining (le ${formatLongDate(expDate)}).\n\n" +
                    "Prenez les devants, vous ne perdez pas de jours : votre date anniversaire reste inchangée.",
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = { close() }, modifier = Modifier.focusRequester(ok)) {
                Text("OK", color = C.Accent, fontWeight = FontWeight.Bold)
            }
        },
    )
}

/**
 * Libellé de petite tuile qui rapetisse jusqu'à tenir en entier : un mot n'est jamais coupé
 * (« FILMS & SÉRIES / HORS CONNEXION » sur téléphone et tablette). Une ligne par « \n » du libellé.
 */
@Composable
private fun FittingLabel(
    text: String,
    maxSize: Float,
    weight: FontWeight,
    spacing: Float,
    modifier: Modifier,
    center: Boolean = false,
) {
    val lines = text.count { it == '\n' } + 1
    var size by remember(text) { mutableStateOf(maxSize) }
    var ready by remember(text) { mutableStateOf(false) }
    Text(
        text,
        fontSize = size.sp,
        fontWeight = weight,
        letterSpacing = spacing.sp,
        lineHeight = (size * 1.2f).sp,
        maxLines = lines,
        softWrap = false,
        textAlign = if (center) androidx.compose.ui.text.style.TextAlign.Center else null,
        modifier = modifier.drawWithContent { if (ready) drawContent() },
        onTextLayout = { r ->
            if ((r.didOverflowWidth || r.didOverflowHeight) && size > 7f) size -= 0.5f else ready = true
        },
    )
}
