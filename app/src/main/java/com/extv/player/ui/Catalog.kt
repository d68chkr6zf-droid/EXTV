package com.extv.player.ui

import com.extv.player.App
import com.extv.player.data.Category
import com.extv.player.data.ContentType
import com.extv.player.data.FrenchTnt
import com.extv.player.data.IptvRepository
import com.extv.player.data.LiveChannel
import com.extv.player.data.Movie
import com.extv.player.data.Series
import com.extv.player.data.lockedCategoryIds
import com.extv.player.data.normalized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Construit les listes de catégories affichées (avec Tout, Favoris, Historique, Récemment ajouté
 * et le nombre d'éléments) et le contenu de chaque catégorie, en masquant les catégories verrouillées.
 */
private const val RECENT_LIMIT = 100

/** Nombre de places du Top (demandé par l'abonné : Top 20). */
const val TOP_SIZE = 20

private suspend fun <T> IptvRepository.entriesOf(
    type: ContentType,
    all: List<T>,
    categoryOf: (T) -> String,
    idOf: (T) -> String,
    withRecent: Boolean,
): List<CategoryEntry> {
    val store = App.instance.store
    val locked = lockedCategoryIds(type)
    val visible = all.filter { categoryOf(it) !in locked }
    val favorites = store.favorites().filter { it.type == type }.map { it.id }.toSet()
    val history = store.history(type).toSet()
    val counts = all.groupingBy(categoryOf).eachCount()
    return buildList {
        add(CategoryEntry(Category(Category.ALL, "Tout", type), visible.size))
        add(CategoryEntry(Category(Category.FAVORITES, "Favoris", type), visible.count { idOf(it) in favorites }))
        val historyName = if (type == ContentType.LIVE) "Historique" else "Récemment regardé"
        add(CategoryEntry(Category(Category.HISTORY, historyName, type), visible.count { idOf(it) in history }))
        if (type != ContentType.LIVE) {
            val started = store.inProgress(type).toSet()
            add(CategoryEntry(Category(Category.CONTINUE, "Reprendre la lecture", type), visible.count { idOf(it) in started }))
        }
        if (withRecent) add(CategoryEntry(Category(Category.RECENT, "Récemment ajouté", type), minOf(RECENT_LIMIT, visible.size)))
        categories(type).forEach { c ->
            val n = counts[c.id] ?: 0
            if (n > 0) add(CategoryEntry(c, n))
        }
    }
}

private suspend fun <T> IptvRepository.itemsOf(
    type: ContentType,
    all: List<T>,
    categoryId: String,
    categoryOf: (T) -> String,
    idOf: (T) -> String,
    addedOf: ((T) -> Long)?,
): List<T> {
    val store = App.instance.store
    if (!Category.isVirtual(categoryId)) return all.filter { categoryOf(it) == categoryId }
    val locked = lockedCategoryIds(type)
    val visible = all.filter { categoryOf(it) !in locked }
    return when (categoryId) {
        Category.FAVORITES -> {
            val byId = visible.associateBy(idOf)
            store.favorites().filter { it.type == type }.mapNotNull { byId[it.id] }
        }
        Category.HISTORY -> {
            val byId = visible.associateBy(idOf)
            store.history(type).mapNotNull { byId[it] }
        }
        Category.CONTINUE -> {
            val byId = visible.associateBy(idOf)
            store.inProgress(type).mapNotNull { byId[it] }
        }
        Category.RECENT -> if (addedOf != null) visible.sortedByDescending(addedOf).take(RECENT_LIMIT) else visible.take(RECENT_LIMIT)
        else -> visible
    }
}

/** Prépare le flux de secours de chaque chaîne (autre version de la même chaîne dans l'abonnement). */
private suspend fun IptvRepository.indexAlternates() {
    val all = runCatching { liveChannels(null) }.getOrNull() ?: return
    withContext(Dispatchers.Default) { FrenchTnt.indexAlternates(all) }
}

suspend fun IptvRepository.liveEntries(archiveOnly: Boolean = false): List<CategoryEntry> {
    indexAlternates()
    val entries = entriesOf(ContentType.LIVE, liveChannels(null).filter { !archiveOnly || it.hasArchive }, { it.categoryId }, { it.id }, false)
    if (archiveOnly) return entries
    // « FR| TNT » juste sous Favoris.
    val tnt = CategoryEntry(Category(Category.TNT, FrenchTnt.CATEGORY_NAME, ContentType.LIVE), tntChannels().size)
    val at = entries.indexOfFirst { it.category.id == Category.FAVORITES } + 1
    return entries.toMutableList().apply { add(at.coerceIn(0, size), tnt) }
}

/** Chaînes de la TNT : celles de l'abonnement (hors catégories verrouillées), complétées par les flux officiels. */
private suspend fun IptvRepository.tntChannels(): List<LiveChannel> {
    val locked = lockedCategoryIds(ContentType.LIVE)
    val all = runCatching { liveChannels(null) }.getOrDefault(emptyList()).filter { it.categoryId !in locked }
    val names = runCatching { categories(ContentType.LIVE) }.getOrDefault(emptyList()).associate { it.id to it.name }
    return withContext(Dispatchers.Default) { FrenchTnt.channels(all, names) }
}

suspend fun IptvRepository.liveIn(categoryId: String, archiveOnly: Boolean = false): List<LiveChannel> {
    indexAlternates()
    if (categoryId == Category.TNT) {
        val list = tntChannels().filter { !archiveOnly || it.hasArchive }
        // Directs Dailymotion : adresse signée demandée au moment d'afficher la catégorie.
        return withContext(Dispatchers.IO) {
            list.map { ch ->
                if (FrenchTnt.isOwn(ch) && ch.streamUrl.startsWith("dailymotion:")) {
                    async { FrenchTnt.resolve(ch.streamUrl)?.let { ch.copy(streamUrl = it) } }
                } else {
                    CompletableDeferred<LiveChannel?>(ch)
                }
            }.awaitAll().filterNotNull()
        }
    }
    return itemsOf(ContentType.LIVE, liveChannels(null).filter { !archiveOnly || it.hasArchive }, categoryId, { it.categoryId }, { it.id }, null)
}

suspend fun IptvRepository.movieEntries(): List<CategoryEntry> =
    entriesOf(ContentType.MOVIE, movies(null), { it.categoryId }, { it.id }, true)

suspend fun IptvRepository.moviesIn(categoryId: String): List<Movie> =
    itemsOf(ContentType.MOVIE, movies(null), categoryId, { it.categoryId }, { it.id }, { it.added })

suspend fun IptvRepository.seriesEntries(): List<CategoryEntry> =
    entriesOf(ContentType.SERIES, series(null), { it.categoryId }, { it.id }, true)

suspend fun IptvRepository.seriesIn(categoryId: String): List<Series> =
    itemsOf(ContentType.SERIES, series(null), categoryId, { it.categoryId }, { it.id }, { it.added })


/** Catégories « Tendance sur … » du serveur (Netflix, Prime Video, Disney+, Apple TV+, HBO…), dans l'ordre du serveur. */
private suspend fun IptvRepository.serverTrendingCategories(type: ContentType): List<com.extv.player.data.Category> {
    val parental = App.instance.parental
    return runCatching { categories(type) }.getOrDefault(emptyList()).filter { !parental.isLocked(it) }
        .filter { c -> c.name.normalized().let { it.contains("tendance") || it.contains("trend") || (it.contains("top") && PLATFORMS.any(it::contains)) } }
}

private val PLATFORMS = listOf("netflix", "prime", "amazon", "disney", "apple", "hbo", "max", "canal", "paramount")

/** Catégories du serveur avec les nouveautés (« VOD Récemment ajouté », « Nouveautés », « Au cinéma »…). */
private fun isRecentCategory(name: String): Boolean = name.normalized().let {
    it.contains("recemment") || it.contains("recent") || it.contains("nouveaut") || it.contains("cinema") || it.contains("ajout")
}

/**
 * Top 10 mélangé, à tour de rôle :
 *  - Netflix : vrai classement (France puis mondial) retrouvé dans l'abonnement, complété par « Tendance sur Netflix » ;
 *  - Films : cinéma (box-office de la semaine puis des 6 derniers mois), puis Netflix, puis Tendance, retrouvés parmi les films récents ;
 *  - puis chaque autre « Tendance sur … » du serveur (Prime Video, Disney+, Apple TV+, HBO…).
 * Chaque titre une seule fois, numérotés de 1 à 10.
 */
private suspend fun <T> IptvRepository.top10Of(
    type: ContentType,
    kind: com.extv.player.data.NetflixTop10.Kind,
    itemsIn: suspend (String) -> List<T>,
    name: (T) -> String,
    year: (T) -> Int?,
    /** Date de sortie (« 2026-10-22 ») de chaque élément, quand on peut la connaître (films). */
    releaseDates: (suspend (List<T>) -> Map<T, String?>)? = null,
    /** Note sur 10 donnée par le serveur (null si inconnue). */
    rating: (T) -> Double? = { null },
): List<Pair<Int, T>> {
    val Top = com.extv.player.data.NetflixTop10
    val trendCats = serverTrendingCategories(type)
    val (netflixCats, otherCats) = trendCats.partition { it.name.normalized().contains("netflix") }
    val netflixTrending = netflixCats.firstOrNull()?.let { itemsIn(it.id) }.orEmpty()
    val others = otherCats.map { itemsIn(it.id) }.filter { it.isNotEmpty() }
    // Classement attendu 8 s au plus (il continue de se charger en arrière-plan pour la prochaine fois).
    val entries = kotlinx.coroutines.withTimeoutOrNull(8_000) { Top.entries() }.orEmpty()
    val all = if (entries.isEmpty()) emptyList() else itemsIn(Category.ALL)
    val netflix = withContext(Dispatchers.Default) {
        if (entries.isEmpty()) emptyList() else Top.match(kind, entries, all, name, year, netflixTrending)
    } + netflixTrending
    val cinema = if (kind != com.extv.player.data.NetflixTop10.Kind.FILMS) emptyList() else {
        // Films au cinéma : pris dans « VOD Récemment ajouté » et toutes les autres catégories « Récemment ajouté »
        // du serveur, plus « Récemment ajouté » de l'appli (les 100 derniers films ajoutés à l'abonnement).
        // Sans ces catégories du serveur : nouveautés du serveur, « Récemment ajouté » et films de l'année.
        val cats = runCatching { categories(type) }.getOrDefault(emptyList()).filter { !App.instance.parental.isLocked(it) }
        val vodRecent = cats.filter { it.name.normalized().let { n -> n.contains("recemment") || n.contains("recent") } }
            .sortedBy { if (it.name.normalized().contains("vod")) 0 else 1 }
        val thisYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val pool = if (vodRecent.isNotEmpty()) {
            (vodRecent.flatMap { itemsIn(it.id) } + itemsIn(Category.RECENT)).distinct()
        } else {
            (cats.filter { isRecentCategory(it.name) }.flatMap { itemsIn(it.id) } + itemsIn(Category.RECENT) +
                all.filter { year(it)?.let { y -> y >= thisYear - 1 } == true }).distinct()
        }
        // Dates de sortie : la plus récente d'abord ; les films sortis avant l'an dernier sont écartés.
        // Catégories « Tendance sur Netflix / Prime Video / HBO / Disney+ / Apple TV+ » du serveur.
        val platforms = (listOf(netflixTrending) + others).filter { it.isNotEmpty() }
        val dates = releaseDates?.invoke((pool + platforms.flatten()).distinct()).orEmpty()
        fun dateOf(it: T): String? = dates[it] ?: year(it)?.toString()
        val recent = pool.filter { dateOf(it)?.take(4)?.toIntOrNull()?.let { y -> y >= thisYear - 1 } ?: true }
        val cinemaKind = com.extv.player.data.NetflixTop10.Kind.CINEMA
        // Des films récents (« VOD Récemment ajouté » et Tendance), jamais un vieux film (« L'aile ou la cuisse » 1976 écarté
        // même s'il est dans le classement Netflix), dans cet ordre de priorité :
        // 1) cinéma : box-office de la semaine dans l'ordre, puis les autres films à l'affiche (les plus vus d'abord),
        //    puis les films sortis en salle ces 6 derniers mois
        //    (« L'Odyssée », sorti en juillet), les mieux notés d'abord ;
        // 2) films les plus regardés sur Netflix en ce moment ;
        // 3) films récents des « Tendance sur … » (Netflix, Prime Video, HBO, Disney+, Apple TV+), à tour de rôle.
        fun ranked(list: List<T>) = list.filter { (rating(it) ?: 10.0) >= 5.0 }
            .sortedWith(compareByDescending<T> { dateOf(it)?.take(4) ?: "" }.thenByDescending { rating(it) ?: 6.0 }.thenByDescending { dateOf(it) ?: "" })
        val cinemaEntries = entries.filter { it.kind == cinemaKind }
        // Rangs 1 à 999 : films à l'affiche cette semaine (box-office puis autres films en salle), dans l'ordre.
        // Rangs 1001 et suivants : films sortis ces 6 derniers mois mais plus en salle, classés par note.
        val (thisWeek, earlier) = cinemaEntries.partition { it.rank < 1000 }
        // Films à l'affiche cherchés dans tout l'abonnement (« Street Fighter (2026) » rangé ailleurs que dans
        // « VOD Récemment ajouté »), mais seulement parmi les films de cette année ou de l'an dernier : jamais
        // l'homonyme ancien (« Street Fighter : L'Ultime combat (1994) »).
        val cinemaPool = (recent + all.filter { (year(it) ?: 0) >= thisYear - 1 }).distinct()
        val boxOffice = withContext(Dispatchers.Default) {
            val now = if (thisWeek.isEmpty()) emptyList() else com.extv.player.data.NetflixTop10.match(cinemaKind, thisWeek, cinemaPool, name, year, recent)
            val before = if (earlier.isEmpty()) emptyList() else com.extv.player.data.NetflixTop10.match(cinemaKind, earlier, cinemaPool.filter { it !in now }, name, year, recent.filter { it !in now })
            now + before.filter { (rating(it) ?: 10.0) >= 5.0 }.sortedByDescending { rating(it) ?: 6.0 }
        }
        val netflixNow = entries.filter { it.kind == com.extv.player.data.NetflixTop10.Kind.FILMS && (it.year == null || it.year >= thisYear - 1) }
        val netflixRecent = if (netflixNow.isEmpty()) emptyList() else withContext(Dispatchers.Default) {
            com.extv.player.data.NetflixTop10.match(com.extv.player.data.NetflixTop10.Kind.FILMS, netflixNow, recent, name, year, recent)
        }
        val platformRecent = platforms.map { list ->
            ranked(list.filter { dateOf(it)?.take(4)?.toIntOrNull()?.let { y -> y >= thisYear - 1 } == true })
        }
        val mixed = ArrayList<T>()
        val seen = HashSet<String>()
        fun add(it: T) { if (seen.add(Top.titleKey(name(it)).ifEmpty { name(it) })) mixed += it }
        boxOffice.forEach(::add)
        netflixRecent.forEach(::add)
        for (i in 0 until (platformRecent.maxOfOrNull { it.size } ?: 0)) platformRecent.forEach { l -> l.getOrNull(i)?.let(::add) }
        // 4) Complété par les autres films de « VOD Récemment ajouté », sortie la plus récente d'abord.
        mixed + ranked(recent.filter { it !in mixed })
    }
    // Films : uniquement la liste ci-dessus. Séries : Netflix puis chaque « Tendance sur … ».
    val sources = if (kind == com.extv.player.data.NetflixTop10.Kind.FILMS && cinema.isNotEmpty()) listOf(cinema) else listOf(netflix) + others
    val picked = ArrayList<T>()
    val keys = HashSet<String>()
    val cursors = IntArray(sources.size)
    while (picked.size < TOP_SIZE && sources.indices.any { cursors[it] < sources[it].size }) {
        for (i in sources.indices) {
            if (picked.size >= TOP_SIZE) break
            val list = sources[i]
            while (cursors[i] < list.size) {
                val item = list[cursors[i]++]
                val key = Top.titleKey(name(item)).ifEmpty { name(item) }
                if (item !in picked && keys.add(key)) {
                    picked += item
                    break
                }
            }
        }
    }
    return picked.mapIndexed { i, item -> (i + 1) to item }
}

/**
 * Dernier Top calculé, gardé sur la TV (identifiants, par profil et par type) : affiché tout de suite à l'ouverture,
 * pendant que le nouveau se calcule en arrière-plan (classements, dates de sortie, rapprochements) pour la fois suivante.
 */
private object SavedTop {
    private fun file(type: ContentType) =
        java.io.File(App.instance.filesDir, "top_${App.instance.store.activeProfileId}_${type.name}.json")

    fun load(type: ContentType): List<String>? = runCatching {
        val a = org.json.JSONArray(file(type).readText())
        (0 until a.length()).map { a.getString(it) }
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    fun save(type: ContentType, ids: List<String>) {
        if (ids.isNotEmpty()) runCatching { file(type).writeText(org.json.JSONArray(ids).toString()) }
    }
}

private val topScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)

/**
 * Augmente chaque fois qu'un Top recalculé en arrière-plan diffère de celui affiché : l'accueil Films / Séries
 * le surveille et réaffiche le nouveau Top (avant : le Top restait celui de l'ouverture de l'appli tant que
 * la box ne la fermait pas, parfois plusieurs jours, et un film qui arrive au cinéma n'y apparaissait pas).
 */
val topVersion = kotlinx.coroutines.flow.MutableStateFlow(0)

/** Dernier recalcul réussi, par profil et par type ; recalculé au plus toutes les 30 min. */
private val topComputedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
private val topRunning = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
private const val TOP_RECOMPUTE_MS = 30L * 60 * 1000

private suspend fun <T> fastTop(
    type: ContentType,
    idOf: (T) -> String,
    all: suspend () -> List<T>,
    compute: suspend () -> List<Pair<Int, T>>,
): List<Pair<Int, T>> {
    val key = "${App.instance.store.activeProfileId}/${type.name}"
    val saved = SavedTop.load(type)
    if (saved != null) {
        val byId = all().associateBy(idOf)
        val list = saved.mapNotNull { byId[it] }
        if (list.isNotEmpty()) {
            val age = System.currentTimeMillis() - (topComputedAt[key] ?: 0L)
            if (age > TOP_RECOMPUTE_MS && topRunning.add(key)) {
                topScope.launch {
                    try {
                        runCatching { compute() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { r ->
                            val ids = r.map { idOf(it.second) }
                            SavedTop.save(type, ids)
                            topComputedAt[key] = System.currentTimeMillis()
                            if (ids != saved) topVersion.value++
                        }
                    } finally {
                        topRunning.remove(key)
                    }
                }
            }
            return list.mapIndexed { i, item -> (i + 1) to item }
        }
    }
    return compute().also { r ->
        SavedTop.save(type, r.map { idOf(it.second) })
        topComputedAt[key] = System.currentTimeMillis()
    }
}

suspend fun IptvRepository.top10Movies(): List<Pair<Int, Movie>> = fastTop(ContentType.MOVIE, { it.id }, { moviesIn(Category.ALL) }) { top10MoviesNow() }

private suspend fun IptvRepository.top10MoviesNow(): List<Pair<Int, Movie>> {
    val repo = this
    return top10Of<Movie>(
        ContentType.MOVIE, com.extv.player.data.NetflixTop10.Kind.FILMS, { moviesIn(it) }, { it.name },
        { m -> m.year?.take(4)?.toIntOrNull() ?: com.extv.player.data.NetflixTop10.yearIn(m.name) },
        { list -> val d = com.extv.player.data.ReleaseDates.of(repo, list); list.associateWith { d[it.id] } },
        { m -> m.rating?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it > 0 && it <= 10 } },
    )
}

suspend fun IptvRepository.top10Series(): List<Pair<Int, Series>> = fastTop(ContentType.SERIES, { it.id }, { seriesIn(Category.ALL) }) { top10SeriesNow() }

private suspend fun IptvRepository.top10SeriesNow(): List<Pair<Int, Series>> =
    top10Of<Series>(ContentType.SERIES, com.extv.player.data.NetflixTop10.Kind.TV, { seriesIn(it) }, { it.name },
        { s -> com.extv.player.data.NetflixTop10.yearIn(s.name) })
