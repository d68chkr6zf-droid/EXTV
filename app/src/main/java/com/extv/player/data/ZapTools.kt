package com.extv.player.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.extv.player.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request

/**
 * Outils de diagnostic de l'assistant Zap (demande de JONATHAN, 16/12/2026) :
 * test de débit vers le serveur de l'abonnement, chaînes témoins, type de connexion de l'appareil.
 */
object ZapTools {
    /**
     * Chaînes témoins : flux gratuits officiels (voir [FrenchTnt]), indépendants du serveur de l'abonnement.
     * Si l'une passe, l'appareil, Internet et le lecteur marchent. La deuxième sert si la première est en panne.
     */
    val WITNESS_STREAMS = listOf(
        "https://artesimulcast.akamaized.net/hls/live/2031003/artelive_fr/index.m3u8",
        "https://live-cdn-stream-euw1.bfmtv.bct.nextradiotv.com/master.m3u8",
    )

    /** Vitesse conseillée pour regarder sans coupure (Mbit/s). */
    const val FHD_MBPS = 12.0
    const val HD_MBPS = 5.0

    /**
     * Mesure la vitesse de téléchargement depuis le serveur de l'abonnement, en lisant un film du catalogue
     * pendant 8 secondes au plus (un film se télécharge aussi vite que possible, contrairement à une chaîne
     * qui arrive au rythme de la vidéo). Une seule connexion, fermée à la fin. Renvoie des Mbit/s, ou null.
     */
    suspend fun measureServerSpeed(): Double? {
        val repo = App.instance.repository() ?: return null
        val urls = withTimeoutOrNull(25_000) {
            runCatching { repo.movies(null) }.getOrNull()
                ?.asSequence()
                ?.map { it.streamUrl }
                ?.filter { it.startsWith("http") }
                ?.take(3)
                ?.toList()
        }.orEmpty()
        for (url in urls) {
            measure(url)?.let { return it }
        }
        return null
    }

    private suspend fun measure(url: String): Double? = withContext(Dispatchers.IO) {
        val call = App.instance.http.newCall(Request.Builder().url(url).header("Range", "bytes=0-").build())
        coroutineScope {
            // Une lecture bloquée ne doit pas faire attendre l'abonné : la requête est coupée au bout de 15 s.
            val guard = launch { delay(15_000); call.cancel() }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val input = response.body?.byteStream() ?: return@use null
                    val buffer = ByteArray(64 * 1024)
                    // Chronomètre lancé au premier octet : le temps de connexion ne compte pas.
                    val first = input.read(buffer)
                    if (first <= 0) return@use null
                    val start = System.nanoTime()
                    var bytes = 0L
                    while (true) {
                        val elapsed = (System.nanoTime() - start) / 1e9
                        if (elapsed >= 8.0 || bytes >= 80L * 1024 * 1024) break
                        val n = input.read(buffer)
                        if (n < 0) break
                        bytes += n
                    }
                    val seconds = (System.nanoTime() - start) / 1e9
                    if (bytes < 512 * 1024 || seconds < 0.5) null else bytes * 8 / seconds / 1e6
                }
            } catch (e: Exception) {
                null
            } finally {
                guard.cancel()
            }
        }
    }

    enum class Link { WIFI, ETHERNET, MOBILE, UNKNOWN }

    /** Comment l'appareil est relié à Internet en ce moment. */
    fun link(context: Context): Link {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return Link.UNKNOWN
        if (android.os.Build.VERSION.SDK_INT < 23) {
            @Suppress("DEPRECATION")
            return when (cm.activeNetworkInfo?.type) {
                ConnectivityManager.TYPE_ETHERNET -> Link.ETHERNET
                ConnectivityManager.TYPE_WIFI -> Link.WIFI
                ConnectivityManager.TYPE_MOBILE -> Link.MOBILE
                else -> Link.UNKNOWN
            }
        }
        val caps = runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull() ?: return Link.UNKNOWN
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Link.ETHERNET
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Link.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Link.MOBILE
            else -> Link.UNKNOWN
        }
    }
}
