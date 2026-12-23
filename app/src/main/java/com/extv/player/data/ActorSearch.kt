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

    private const val API = "https://www.wikidata.org/w/api.php"
    private const val SPARQL = "https://query.wikidata.org/sparql"
    private const val UA = "EXTV/1.0 (Android TV app)"

    /** Métiers retenus : acteur, actrice de cinéma, de télévision, de doublage, de théâtre, humoriste. */
    private val ACTOR_WORDS = Regex("act(eur|rice|or|ress)|comédien|comedian|humoriste|doubl|voice", RegexOption.IGNORE_CASE)

    private val cache = object : LinkedHashMap<String, Actor?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Actor?>?) = size > 30
    }

    /** Acteur correspondant à la recherche (null si aucun, ou pas de réseau). Résultat gardé en mémoire. */
    suspend fun find(query: String): Actor? {
        val q = query.trim().replace(Regex("\\s+"), " ")
        val key = q.normalized()
        if (key.length < 4) return null
        synchronized(cache) { if (cache.containsKey(key)) return cache[key] }
        val actor = withContext(Dispatchers.IO) { runCatching { lookup(q, key) }.getOrNull() }
        synchronized(cache) { cache[key] = actor }
        return actor
    }

    private fun getJson(url: okhttp3.HttpUrl): JSONObject? =
        App.instance.http.newCall(
            Request.Builder().url(url).header("User-Agent", UA).header("Accept", "application/sparql-results+json, application/json").build(),
        ).execute().use { r -> if (r.isSuccessful) JSONObject(r.body!!.string()) else null }

    private fun lookup(query: String, key: String): Actor? {
        // 1) La personne : on garde les résultats dont le nom contient tous les mots tapés
        //    (« omar sy » → Omar Sy ; « belmondo » → Jean-Paul Belmondo), acteurs d'abord.
        val url = API.toHttpUrl().newBuilder()
            .addQueryParameter("action", "wbsearchentities")
            .addQueryParameter("search", query)
            .addQueryParameter("language", "fr")
            .addQueryParameter("uselang", "fr")
            .addQueryParameter("type", "item")
            .addQueryParameter("limit", "10")
            .addQueryParameter("format", "json")
            .build()
        val results = getJson(url)?.optJSONArray("search") ?: return null
        val words = key.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        val people = (0 until results.length()).map { results.getJSONObject(it) }.filter { r ->
            val names = (listOf(r.optString("label"), r.optJSONObject("match")?.optString("text").orEmpty()))
                .joinToString(" ").normalized()
            words.all { names.contains(it) }
        }
        if (people.isEmpty()) return null
        val ordered = people.sortedBy { if (ACTOR_WORDS.containsMatchIn(it.optString("description"))) 0 else 1 }.take(3)
        // 2) Les œuvres où chaque personne a joué (distribution P161), en une requête : la première personne
        //    qui a une filmographie est retenue (évite de mélanger deux homonymes).
        val works = filmographies(ordered.map { it.getString("id") })
        val chosen = ordered.firstOrNull { works[it.getString("id")]?.isNotEmpty() == true } ?: return null
        return Actor(chosen.optString("label").ifBlank { query }, works[chosen.getString("id")].orEmpty())
    }

    private fun filmographies(ids: List<String>): Map<String, List<Work>> {
        val sparql = """
            SELECT ?p ?work ?fr ?en ?orig ?date ?tm ?tt WHERE {
              VALUES ?p { ${ids.joinToString(" ") { "wd:$it" }} }
              ?work wdt:P161 ?p .
              OPTIONAL { ?work rdfs:label ?fr . FILTER(LANG(?fr) = "fr") }
              OPTIONAL { ?work rdfs:label ?en . FILTER(LANG(?en) = "en") }
              OPTIONAL { ?work wdt:P1476 ?orig }
              OPTIONAL { ?work wdt:P577 ?date }
              OPTIONAL { ?work wdt:P4947 ?tm }
              OPTIONAL { ?work wdt:P4983 ?tt }
            } LIMIT 6000
        """.trimIndent()
        val url = SPARQL.toHttpUrl().newBuilder()
            .addQueryParameter("query", sparql)
            .addQueryParameter("format", "json")
            .build()
        val rows = getJson(url)?.optJSONObject("results")?.optJSONArray("bindings") ?: return emptyMap()
        // Une ligne par combinaison (plusieurs dates, titres…) : regroupées par œuvre.
        class Acc(val person: String) {
            val titles = LinkedHashSet<String>()
            var year: Int? = null
            var tm: String? = null
            var tt: String? = null
        }
        val byWork = LinkedHashMap<String, Acc>()
        for (i in 0 until rows.length()) {
            val b = rows.getJSONObject(i)
            fun v(name: String) = b.optJSONObject(name)?.optString("value")?.takeIf { it.isNotBlank() }
            val person = v("p")?.substringAfterLast('/') ?: continue
            val work = v("work") ?: continue
            val acc = byWork.getOrPut("$person|$work") { Acc(person) }
            listOf(v("fr"), v("en"), v("orig")).forEach { t -> if (t != null) acc.titles += t }
            v("date")?.take(4)?.toIntOrNull()?.let { y -> acc.year = acc.year?.let { minOf(it, y) } ?: y }
            acc.tm = acc.tm ?: v("tm")
            acc.tt = acc.tt ?: v("tt")
        }
        return byWork.values.filter { it.titles.isNotEmpty() }
            .groupBy({ it.person }) { Work(it.titles.toList(), it.year, it.tm, it.tt) }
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
