package com.extv.player.data

import com.extv.player.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject

/**
 * Recherche par acteur (barre de recherche Films / Séries).
 *
 * Le serveur Xtream ne donne la distribution d'un film que sur sa fiche (une requête par film, impossible
 * sur tout le catalogue). On demande donc à Wikidata (gratuit, sans clé, déjà utilisé pour le Top 10)
 * la filmographie de l'acteur tapé, puis on retrouve ces titres dans l'abonnement :
 *  - par l'identifiant TMDB quand le serveur le donne dans sa liste ;
 *  - sinon par le titre (français, anglais ou original) et l'année (± 1 an).
 * Les séries sont en plus cherchées dans le champ « cast » que la liste des séries du serveur fournit souvent.
 */
object ActorSearch {
    /** Un film ou une série où l'acteur a joué. */
    class Work(val titles: List<String>, val year: Int?, val tmdbMovie: String?, val tmdbTv: String?)

    /** Acteur trouvé : son nom (tel qu'affiché par Wikidata) et ses œuvres. */
    class Actor(val name: String, val works: List<Work>)

    private const val SPARQL = "https://query.wikidata.org/sparql"
    private const val UA = "EXTV/1.0 (Android TV app)"

    private val cache = object : LinkedHashMap<String, Actor?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Actor?>?) = size > 30
    }

    /** Acteur correspondant à la recherche (null si aucun, ou pas de réseau). Résultat gardé en mémoire. */
    suspend fun find(query: String): Actor? {
        val q = query.trim().replace(Regex("\\s+"), " ")
        val key = q.normalized()
        if (key.length < 4) return null
        synchronized(cache) { if (cache.containsKey(key)) return cache[key] }
        // Échec réseau (ou Wikidata surchargé) : pas gardé, on réessaiera à la prochaine recherche.
        val result = withContext(Dispatchers.IO) { runCatching { lookup(q) } }
        val actor = result.getOrNull()
        if (result.isSuccess) synchronized(cache) { cache[key] = actor }
        return actor
    }

    private fun getJson(url: okhttp3.HttpUrl): JSONObject =
        App.instance.http.newBuilder().readTimeout(20, java.util.concurrent.TimeUnit.SECONDS).build().newCall(
            Request.Builder().url(url).header("User-Agent", UA).header("Accept", "application/sparql-results+json").build(),
        ).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("Wikidata HTTP ${r.code}")
            JSONObject(r.body!!.string())
        }

    /**
     * Une seule requête : les personnes dont le nom correspond (recherche Wikidata, comme la recherche du site),
     * acteurs / actrices / humoristes seulement, et les œuvres où elles jouent (distribution P161).
     * Plusieurs homonymes (« depardieu ») : celui qui a le plus de films est retenu (Gérard, pas Julie).
     */
    private fun lookup(query: String): Actor? {
        val search = query.replace("\\", " ").replace("\"", " ")
        val sparql = """
            SELECT DISTINCT ?p ?name ?work ?fr ?en ?orig ?date ?tm ?tt WHERE {
              SERVICE wikibase:mwapi {
                bd:serviceParam wikibase:api "EntitySearch"; wikibase:endpoint "www.wikidata.org";
                  mwapi:search "$search"; mwapi:language "fr"; mwapi:limit "10" .
                ?p wikibase:apiOutputItem mwapi:item .
              }
              ?p wdt:P106 ?job .
              VALUES ?job { wd:Q33999 wd:Q10800557 wd:Q10798782 wd:Q2405480 wd:Q2259451 wd:Q245068 wd:Q18545066 }
              ?work wdt:P161 ?p .
              OPTIONAL { ?p rdfs:label ?name . FILTER(LANG(?name) = "fr") }
              OPTIONAL { ?work rdfs:label ?fr . FILTER(LANG(?fr) = "fr") }
              OPTIONAL { ?work rdfs:label ?en . FILTER(LANG(?en) = "en") }
              OPTIONAL { ?work wdt:P1476 ?orig }
              OPTIONAL { ?work wdt:P577 ?date }
              OPTIONAL { ?work wdt:P4947 ?tm }
              OPTIONAL { ?work wdt:P4983 ?tt }
            } LIMIT 8000
        """.trimIndent()
        val url = SPARQL.toHttpUrl().newBuilder()
            .addQueryParameter("query", sparql)
            .addQueryParameter("format", "json")
            .build()
        val rows = getJson(url).optJSONObject("results")?.optJSONArray("bindings") ?: return null
        // Une ligne par combinaison (plusieurs dates, titres…) : regroupées par personne puis par œuvre.
        class Acc {
            val titles = LinkedHashSet<String>()
            var year: Int? = null
            var tm: String? = null
            var tt: String? = null
        }
        val byPerson = LinkedHashMap<String, LinkedHashMap<String, Acc>>()
        val names = HashMap<String, String>()
        for (i in 0 until rows.length()) {
            val b = rows.getJSONObject(i)
            fun v(name: String) = b.optJSONObject(name)?.optString("value")?.takeIf { it.isNotBlank() }
            val person = v("p") ?: continue
            val work = v("work") ?: continue
            v("name")?.let { names[person] = it }
            val acc = byPerson.getOrPut(person) { LinkedHashMap() }.getOrPut(work) { Acc() }
            listOf(v("fr"), v("en"), v("orig")).forEach { t -> if (t != null) acc.titles += t }
            v("date")?.take(4)?.toIntOrNull()?.let { y -> acc.year = acc.year?.let { minOf(it, y) } ?: y }
            acc.tm = acc.tm ?: v("tm")
            acc.tt = acc.tt ?: v("tt")
        }
        val (person, works) = byPerson.entries.maxByOrNull { it.value.size }?.toPair() ?: return null
        return Actor(
            names[person] ?: query,
            works.values.filter { it.titles.isNotEmpty() }.map { Work(it.titles.toList(), it.year, it.tm, it.tt) },
        )
    }

    /**
     * Éléments du catalogue où l'acteur a joué, les plus récents d'abord.
     * tmdb : identifiant TMDB de l'élément s'il est connu ; series : vrai pour le catalogue des séries.
     */
    fun <T> match(
        actor: Actor,
        catalog: List<T>,
        name: (T) -> String,
        year: (T) -> Int?,
        tmdb: (T) -> String?,
        series: Boolean,
    ): List<T> {
        val Top = NetflixTop10
        val byTmdb = HashMap<String, Work>()
        val byKey = HashMap<String, MutableList<Work>>()
        actor.works.forEach { w ->
            (if (series) w.tmdbTv else w.tmdbMovie)?.let { byTmdb[it] = w }
            w.titles.map(Top::titleKey).filter { it.isNotEmpty() }.distinct().forEach { k -> byKey.getOrPut(k) { ArrayList(1) } += w }
        }
        val found = ArrayList<Pair<T, Int?>>()
        for (item in catalog) {
            val id = tmdb(item)?.takeIf { it.isNotBlank() && it != "0" }
            val byId = id?.let { byTmdb[it] }
            if (byId != null) {
                found += item to (byId.year ?: year(item))
                continue
            }
            val itemYear = year(item) ?: Top.yearIn(name(item))
            val hit = Top.titleKeys(name(item)).firstNotNullOfOrNull { k ->
                byKey[k]?.firstOrNull { w ->
                    val bothKnown = w.year != null && itemYear != null
                    when {
                        bothKnown -> kotlin.math.abs(w.year!! - itemYear!!) <= 1
                        // Titre très court (« Up », « M ») : seulement si l'année confirme.
                        k.length < 4 -> false
                        // Sans année d'un côté : titre assez précis seulement (un seul mot courant ne suffit pas).
                        else -> k.length >= 8 || k.contains(' ')
                    }
                }
            }
            if (hit != null) found += item to (hit.year ?: itemYear)
        }
        return found.distinctBy { it.first }.sortedByDescending { it.second ?: 0 }.map { it.first }
    }

    /** Séries dont la distribution (champ « cast » de la liste du serveur) contient tous les mots tapés. */
    fun <T> inCast(query: String, catalog: List<T>, cast: (T) -> String?): List<T> {
        val words = query.normalized().split(Regex("[^a-z0-9]+")).filter { it.length >= 2 }
        if (words.isEmpty() || words.joinToString("").length < 4) return emptyList()
        return catalog.filter { item ->
            val c = cast(item)?.normalized() ?: return@filter false
            words.all { w -> Regex("\\b${Regex.escape(w)}").containsMatchIn(c) }
        }
    }
}
