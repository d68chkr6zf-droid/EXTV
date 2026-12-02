package com.extv.player.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import java.security.MessageDigest

/**
 * Voix de Zap : des phrases enregistrées à l'avance (assets/zap/, voix choisie par JONATHAN, faites par
 * scripts/zap_voice.py), et non la voix de synthèse de la box. Même voix sur toutes les box, sans réglage.
 * Une phrase sans fichier est simplement passée (Zap reste muet), jamais d'erreur à l'écran.
 */
class ZapVoice(private val context: Context) {
    private var player: MediaPlayer? = null
    private val queue = ArrayDeque<String>()

    /** Coupe ce qui se dit et dit ces phrases. */
    fun say(vararg texts: String) {
        stop()
        enqueue(*texts)
    }

    /** Dit ces phrases après celles en cours. */
    fun enqueue(vararg texts: String) {
        texts.map(::clean).filter { it.isNotEmpty() }.forEach { queue.addLast(it) }
        if (player == null) playNext()
    }

    fun stop() {
        queue.clear()
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
    }

    private fun playNext() {
        player = null
        val text = queue.removeFirstOrNull() ?: return
        val name = "zap/${key(text)}.mp3"
        try {
            context.assets.openFd(name).use { fd ->
                val mp = MediaPlayer()
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                mp.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
                mp.setOnCompletionListener { it.release(); if (player === it) playNext() }
                mp.setOnErrorListener { p, _, _ -> p.release(); if (player === p) playNext(); true }
                player = mp
                mp.prepare()
                mp.start()
            }
        } catch (e: Exception) {
            Log.w("ZapVoice", "Pas de voix pour « $text » ($name)", e)
            player = null
            playNext()
        }
    }

    companion object {
        /** Même nettoyage et même nom de fichier que scripts/zap_voice.py. */
        fun clean(text: String) = text.replace("**", "").replace(Regex("\\s+"), " ").trim()

        fun key(text: String): String {
            val digest = MessageDigest.getInstance("SHA-1").digest(clean(text).toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(12)
        }
    }
}
