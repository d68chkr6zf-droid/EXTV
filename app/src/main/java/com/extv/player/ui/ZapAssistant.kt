package com.extv.player.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.viewinterop.AndroidView
import android.view.TextureView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import com.extv.player.App
import com.extv.player.data.LocalStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// --- Arbre de dépannage --------------------------------------------------------------------------

/**
 * Réglages que Zap change lui-même (« Le faire pour moi ») : il connaît le code des réglages du lecteur
 * mais ne l'affiche jamais. Si Zap n'arrive pas à dépanner, il remet le profil 1 (demande de JONATHAN, 15/12/2026) ;
 * si l'abonné quitte en cours de route, tout est remis comme avant.
 */
private enum class ZapFix { PROFILE, PROFILE1, VLC, MPV, AUDIO_OPENSLES, HW_OFF, RELOAD }

private enum class OptKind { NORMAL, YES, NO, ACTION, TRY }

private class ZapOpt(val text: String, val to: String, val kind: OptKind = OptKind.NORMAL, val react: ZapPose? = null)

private class ZapNode(
    val pose: ZapPose,
    val say: String,
    val sub: String = "",
    val path: String = "",
    val step: Int,
    val options: List<ZapOpt> = emptyList(),
    val fix: ZapFix? = null,
    val fixLabel: String = "",
    val doneSay: String = "",
    val next: String = "",
    /** Les réglages changés par Zap sont remis comme avant (abonnement terminé : les réglages n'y sont pour rien). */
    val restore: Boolean = false,
    /** Zap n'a pas réussi à dépanner : il remet le profil 1, les réglages d'origine (demande de JONATHAN, 15/12/2026). */
    val profile1: Boolean = false,
    /** Étape réservée aux box TV : sautée sur smartphone et tablette. */
    val tvOnly: Boolean = false,
)

/**
 * Textes qui changent selon l'appareil : « [version TV|version tactile] ». Une version tactile vide
 * cache la réponse sur smartphone et tablette (ex. « La télécommande répond mal »).
 */
private val VARIANT = Regex("\\[([^|\\]]*)\\|([^\\]]*)]")

private fun adapt(text: String, touch: Boolean): String =
    VARIANT.replace(text) { if (touch) it.groupValues[2] else it.groupValues[1] }

private const val ACT = "@act"
private const val CLOSE = "@close"
private const val ANYDESK = "@anydesk"
private const val FLIP = "@flip"
/** Ouvre la page Android « installer des applis inconnues » pour EXTV. */
private const val PERM = "@perm"
/** Relance l'installation de la mise à jour (seulement quand Zap est ouvert depuis sa fenêtre). */
private const val RETRY = "@retry"
/** Zap vérifie la version installée, puis va sur « mjOk », « mjNew » ou « mjErr ». */
private const val VERSION = "@version"
/** Lance la mise à jour trouvée par Zap (la fenêtre de mise à jour s'ouvre). */
private const val UPDATE = "@update"
/** Zap vérifie l'abonnement (statut et date d'expiration), puis va sur « accOk », « exp » ou « ne3 ». */
private const val ACCOUNT = "@account"
/** Zap lance la chaîne témoin (« wt1 », puis « wtOk » ou « wtKo »). */
private const val WITNESS = "@witness"
/** Zap mesure la vitesse vers le serveur, puis va sur « spFast », « spMid », « spSlow » ou « spErr ». */
private const val SPEED = "@speed"
/** Zap regarde comment l'appareil est relié à Internet : Wi-Fi « cu4 », câble « cu6 », sinon il demande (« cu3 »). */
private const val LINK = "@link"
private const val TOTAL_STEPS = 8

private fun ok(next: String) = listOf(
    ZapOpt("Ça marche !", "success", OptKind.YES),
    ZapOpt("Toujours pas", next, OptKind.NO, react = ZapPose.SHRUG),
)

/** {p} = numéro du profil proposé (2, ou 1 si l'abonné est déjà sur le profil 2). Gras entre **…**. */
private val PROFILE_SUB = "Le profil {p} règle le lecteur autrement : [certaines box|certains appareils] lisent beaucoup mieux les chaînes avec."

private val TREE: Map<String, ZapNode> = mapOf(
    // Zap vérifie d'abord l'appareil deviné (idée de JONATHAN) : la suite s'adapte à la réponse.
    "device" to ZapNode(
        ZapPose.POINT, "Bonjour ! Moi c'est Zap.", "On est bien sur [une télé ou un boîtier connecté|un téléphone ou une tablette], n'est-ce pas ?", step = 0,
        options = listOf(ZapOpt("Oui", "start", OptKind.YES), ZapOpt("Non", FLIP, OptKind.NO, react = ZapPose.WOW)),
    ),
    "start" to ZapNode(
        ZapPose.OPEN, "Dites-moi ce qui ne va pas.", "On va régler ça ensemble.", step = 0,
        options = listOf(
            ZapOpt("Une chaîne ne démarre pas", "ch0"),
            ZapOpt("L'image se fige, ça coupe", "cu0"),
            ZapOpt("Pas de son", "so0"),
            ZapOpt("Pas de son sur les films et séries", "sv1"),
            ZapOpt("Le son mais pas d'image", "im0"),
            ZapOpt("Un film ou une série ne se lance pas", "vo1"),
            ZapOpt("Message d'erreur, rien ne charge", "ne1"),
            ZapOpt("[La télécommande répond mal|]", "te1"),
            ZapOpt("Code parental oublié", "pc1"),
            ZapOpt("Mise à jour", "mj0"),
            ZapOpt("Remettre le profil 1", "p1"),
            ZapOpt("Autre problème", "tech"),
        ),
    ),

    // Une chaîne ne démarre pas
    "ch0" to ZapNode(ZapPose.THINK, "Une seule chaîne, ou toutes les chaînes ?", step = 1,
        options = listOf(ZapOpt("Une seule chaîne", "ch1"), ZapOpt("Toutes les chaînes", "$ACCOUNT:accCh:mu1"))),
    "ch1" to ZapNode(ZapPose.POINT, "Essayez une autre qualité de la même chaîne.",
        "Juste à côté dans la liste, il y a souvent la même chaîne en **FHD**, **HD** ou **SD**.", step = 2, options = ok("chP")),
    "chP" to ZapNode(ZapPose.POINT, "Je vais passer vos réglages sur le profil {p}.", PROFILE_SUB, step = 3,
        fix = ZapFix.PROFILE, fixLabel = "Passer sur le profil {p} pour moi",
        doneSay = "C'est fait, vous êtes sur le profil {p}. Relancez la chaîne : ça marche ?", next = "ch2"),
    "ch2" to ZapNode(ZapPose.POINT, "Je vais changer de lecteur vidéo.",
        "C'est l'autre lecteur de l'appli. Il lit certaines chaînes que le lecteur normal refuse.", step = 4,
        fix = ZapFix.VLC, fixLabel = "Changer de lecteur pour moi",
        doneSay = "C'est fait, j'ai changé de lecteur. Relancez la chaîne : ça marche ?", next = "ch3"),
    // Troisième lecteur (mpv), quand les deux premiers n'y arrivent pas (demande de JONATHAN, 16/12/2026).
    "ch3" to ZapNode(ZapPose.POINT, "Il me reste un troisième lecteur vidéo.",
        "C'est un troisième lecteur, très solide avec les flux difficiles.", step = 5,
        fix = ZapFix.MPV, fixLabel = "Changer de lecteur pour moi",
        doneSay = "C'est fait, j'ai pris le troisième lecteur. Relancez la chaîne : ça marche ?", next = "ch4"),
    "ch4" to ZapNode(ZapPose.SAD, "La chaîne est peut-être en panne chez le fournisseur.",
        "Ça arrive, et en général ça revient tout seul. Réessayez dans 30 minutes. Je remets vos réglages sur le profil 1.", step = 5,
        profile1 = true,
        options = listOf(ZapOpt("D'accord, je réessaie plus tard", "later", OptKind.YES), ZapOpt("C'est urgent, je veux de l'aide", "tech", OptKind.NO))),

    // Le même abonnement sur un autre appareil
    "mu1" to ZapNode(ZapPose.THINK, "Quelqu'un regarde-t-il avec le même abonnement sur un autre appareil ?",
        "Une autre télé, un téléphone, une tablette…", step = 2,
        options = listOf(ZapOpt("Oui, peut-être", "mu2"), ZapOpt("Non, personne", "wt0"))),
    "mu2" to ZapNode(ZapPose.WOW, "Voilà sûrement le problème !",
        "Un abonnement ne marche que sur **un seul écran à la fois**. Arrêtez l'autre appareil, attendez une minute, puis relancez la chaîne.",
        step = 3, options = ok("chP")),

    // Ça coupe, ça fige
    "cu0" to ZapNode(ZapPose.THINK, "Ça coupe sur toutes les chaînes, ou une seule ?", step = 1,
        options = listOf(ZapOpt("Une seule chaîne", "cu1"), ZapOpt("Toutes les chaînes", "$ACCOUNT:accCu:cu2"))),
    "cu1" to ZapNode(ZapPose.POINT, "Prenez la même chaîne dans une qualité plus légère.",
        "La version **HD** ou **SD** demande moins d'Internet que la **FHD**.", step = 2, options = ok("cuP")),
    "cu2" to ZapNode(ZapPose.THINK, "Quelqu'un utilise-t-il l'abonnement ailleurs en même temps ?", step = 2,
        options = listOf(ZapOpt("Oui, peut-être", "mu2"), ZapOpt("Non", "sp0"))),
    "cu3" to ZapNode(ZapPose.THINK, "[Votre box TV est branchée comment à Internet ?|Votre appareil est connecté comment à Internet ?]", step = 3,
        options = listOf(ZapOpt("En Wi-Fi", "cu4"), ZapOpt("[Avec un câble|En 4G ou 5G]", "cu6"), ZapOpt("Je ne sais pas", "cu4"))),
    "cu4" to ZapNode(ZapPose.POINT, "Le Wi-Fi est souvent la cause des coupures.",
        "[Si vous pouvez, branchez un **câble Ethernet** entre la box TV et la box Internet. Sinon, rapprochez-les ou enlevez ce qui gêne entre les deux.|Rapprochez-vous de la **box Internet**, ou essayez en **4G / 5G** pour comparer.]",
        step = 4, options = ok("cu6")),
    "cu6" to ZapNode(ZapPose.POINT, "On redémarre tout.",
        "Débranchez la **box Internet** 30 secondes, rebranchez, attendez que tout soit allumé. [Puis faites pareil avec la **box TV**.|Puis redémarrez votre **téléphone** ou votre **tablette**.]",
        step = 5, options = ok("cuP")),
    "cuP" to ZapNode(ZapPose.POINT, "Je vais passer vos réglages sur le profil {p}.", PROFILE_SUB, step = 6,
        fix = ZapFix.PROFILE, fixLabel = "Passer sur le profil {p} pour moi",
        doneSay = "C'est fait, vous êtes sur le profil {p}. Regardez quelques minutes : c'est mieux ?", next = "cu5"),
    "cu5" to ZapNode(ZapPose.POINT, "Je vais essayer l'autre lecteur vidéo.", "Il réagit différemment aux coupures.", step = 7,
        fix = ZapFix.VLC, fixLabel = "Changer de lecteur pour moi",
        doneSay = "C'est fait. Regardez quelques minutes : c'est mieux ?", next = "cu7"),
    "cu7" to ZapNode(ZapPose.POINT, "Il me reste un troisième lecteur vidéo.",
        "C'est un troisième lecteur, très solide avec les flux difficiles.", step = 7,
        fix = ZapFix.MPV, fixLabel = "Changer de lecteur pour moi",
        doneSay = "C'est fait. Regardez quelques minutes : c'est mieux ?", next = "tech"),

    // Pas de son
    // Zap parle avec le même volume que les vidéos : s'il est entendu, le son de l'appareil marche (idée de JONATHAN).
    "so0" to ZapNode(ZapPose.WOW, "Est-ce que vous m'entendez parler ?",
        "Je parle avec le même son que les chaînes et les films.", step = 1,
        options = listOf(ZapOpt("Oui, je vous entends", "so2"), ZapOpt("Non, je ne vous entends pas", "so1"))),
    "so1" to ZapNode(ZapPose.POINT, "D'abord, vérifions le volume.",
        "[Le son n'est pas coupé sur la **télé** ? Ni sur la **box** ? Sur les deux télécommandes, appuyez d'abord sur **Muet**, puis sur **Volume +** : le son revient et le volume s'affiche à l'écran.|Montez le volume avec les boutons sur le côté de l'appareil, et vérifiez qu'il n'est pas en mode silencieux. Un casque ou une enceinte Bluetooth branchés peuvent aussi prendre le son.]",
        step = 1, options = ok("so2")),
    "so2" to ZapNode(ZapPose.THINK, "Pas de son sur une seule chaîne, ou partout ?", step = 2,
        options = listOf(
            ZapOpt("Une seule chaîne ou un seul film", "so3"),
            ZapOpt("Les films et séries, le direct a du son", "sv1"),
            ZapOpt("Partout", "so4"),
        )),
    "so3" to ZapNode(ZapPose.POINT, "Changez la langue audio.",
        "Pendant la lecture, [appuyez sur **OK**|touchez l'écran], allez sur le **« i » doré**, puis choisissez une autre piste audio.",
        path = "[Lecture › OK › i › Audio|Lecture › touchez l'écran › i › Audio]", step = 3, options = ok("so4")),
    "so4" to ZapNode(ZapPose.POINT, "Je vais changer de lecteur vidéo.", step = 4,
        fix = ZapFix.VLC, fixLabel = "Changer de lecteur pour moi", doneSay = "C'est fait. Relancez : vous avez le son ?", next = "so6"),
    "so6" to ZapNode(ZapPose.POINT, "Il me reste un troisième lecteur vidéo.",
        "C'est un troisième lecteur, très solide avec les flux difficiles.", step = 4,
        fix = ZapFix.MPV, fixLabel = "Changer de lecteur pour moi",
        doneSay = "C'est fait. Relancez : vous avez le son ?", next = "so5"),
    "so5" to ZapNode(ZapPose.POINT, "Je change le réglage du son du lecteur.",
        "J'utilise une autre sortie du son. Ça règle le son sur [certaines box|certains appareils].", step = 5,
        fix = ZapFix.AUDIO_OPENSLES, fixLabel = "Changer la sortie audio pour moi",
        doneSay = "C'est fait. Relancez : vous avez le son ?", next = "rb1"),

    // Pas de son sur les films et séries, le direct a du son (souvent un son Dolby AC3 / E-AC3 / DTS)
    "sv1" to ZapNode(ZapPose.POINT, "Choisissez une autre piste audio du film.",
        "Pendant le film, [appuyez sur **OK**|touchez l'écran], allez sur le **« i » doré** et prenez une autre piste : de préférence **Stéréo** ou **AAC** plutôt que Dolby (AC3).",
        path = "[Film › OK › i › Audio|Film › touchez l'écran › i › Audio]", step = 1, options = ok("sv2")),
    "sv2" to ZapNode(ZapPose.POINT, "Je vais changer de lecteur vidéo.",
        "Les films ont souvent un son **Dolby** que [certaines box|certains appareils] ne savent pas lire. L'autre lecteur sait le lire lui-même.", step = 2,
        fix = ZapFix.VLC, fixLabel = "Changer de lecteur pour moi", doneSay = "C'est fait. Relancez le film : vous avez le son ?", next = "sv5"),
    "sv5" to ZapNode(ZapPose.POINT, "Il me reste un troisième lecteur vidéo.",
        "Il sait lire lui-même presque tous les sons, Dolby compris.", step = 2,
        fix = ZapFix.MPV, fixLabel = "Changer de lecteur pour moi",
        doneSay = "C'est fait. Relancez le film : vous avez le son ?", next = "sv3"),
    "sv3" to ZapNode(ZapPose.POINT, "Je change le réglage du son du lecteur.",
        "J'utilise une autre sortie du son. Ça règle le son sur [certaines box|certains appareils].", step = 3,
        fix = ZapFix.AUDIO_OPENSLES, fixLabel = "Changer la sortie audio pour moi",
        doneSay = "C'est fait. Relancez le film : vous avez le son ?", next = "sv4"),
    "sv4" to ZapNode(ZapPose.POINT, "Réglez le son de la box en stéréo.",
        "Dans les **Réglages** de la box, rubrique **Son** (ou Affichage et son) : choisissez **PCM** ou **Stéréo**, ou désactivez « Dolby / Passthrough ». Puis relancez le film.",
        path = "Réglages de la box › Son", step = 4, tvOnly = true, options = ok("tech")),

    // Le son mais pas d'image
    "im0" to ZapNode(ZapPose.POINT, "Je vais passer vos réglages sur le profil {p}.",
        "Quand on entend le son sans image, c'est souvent le lecteur qui coince.", step = 1,
        fix = ZapFix.PROFILE, fixLabel = "Passer sur le profil {p} pour moi",
        doneSay = "C'est fait, vous êtes sur le profil {p}. Relancez : l'image est revenue ?", next = "im1"),
    "im1" to ZapNode(ZapPose.POINT, "Je vais changer de lecteur vidéo.", step = 2,
        fix = ZapFix.VLC, fixLabel = "Changer de lecteur pour moi", doneSay = "C'est fait. Relancez : l'image est revenue ?", next = "im3"),
    "im3" to ZapNode(ZapPose.POINT, "Il me reste un troisième lecteur vidéo.",
        "C'est un troisième lecteur, très solide avec les flux difficiles.", step = 2,
        fix = ZapFix.MPV, fixLabel = "Changer de lecteur pour moi",
        doneSay = "C'est fait. Relancez : l'image est revenue ?", next = "im2"),
    "im2" to ZapNode(ZapPose.POINT, "Je change la façon dont le lecteur affiche l'image.", "[La box|L'appareil] décodera l'image autrement.", step = 3,
        fix = ZapFix.HW_OFF, fixLabel = "Le faire pour moi", doneSay = "C'est fait. Relancez : l'image est revenue ?", next = "rb1"),

    // Films et séries
    "vo1" to ZapNode(ZapPose.THINK, "Un seul film, ou aucun film ne marche ?", step = 1,
        options = listOf(ZapOpt("Un seul film ou épisode", "vo2"), ZapOpt("Aucun ne marche", "ne1"))),
    "vo2" to ZapNode(ZapPose.POINT, "Ce titre est peut-être abîmé chez le fournisseur.",
        "Cherchez-le avec la loupe : il existe souvent en plusieurs versions (VF, VOSTFR, 4K…). Essayez-en une autre.",
        step = 2, options = ok("vo3")),
    "vo3" to ZapNode(ZapPose.POINT, "Je vais essayer l'autre lecteur vidéo.", step = 3,
        fix = ZapFix.VLC, fixLabel = "Changer de lecteur pour moi", doneSay = "C'est fait. Relancez le film : ça marche ?", next = "vo4"),
    "vo4" to ZapNode(ZapPose.POINT, "Il me reste un troisième lecteur vidéo.",
        "C'est un troisième lecteur, très solide avec les flux difficiles.", step = 3,
        fix = ZapFix.MPV, fixLabel = "Changer de lecteur pour moi",
        doneSay = "C'est fait. Relancez le film : ça marche ?", next = "tech"),

    // Erreur, rien ne charge
    "ne1" to ZapNode(ZapPose.THINK, "Internet marche-t-il sur [la box|votre appareil] ?", "Par exemple, est-ce que YouTube fonctionne ?", step = 3,
        options = listOf(ZapOpt("Oui, YouTube marche", ACCOUNT), ZapOpt("Non, rien ne marche", "ne2"))),
    "ne2" to ZapNode(ZapPose.POINT, "Le souci vient de la connexion Internet.",
        "Débranchez la **box Internet** 30 secondes, puis rebranchez. Attendez 3 minutes et rouvrez EXTV.", step = 4, options = ok("tech")),
    // Zap vérifie lui-même l'abonnement (demande de JONATHAN, 03/12/2026) ; « ne3 » ne sert que s'il n'y arrive pas.
    "accOk" to ZapNode(ZapPose.JOY, "Votre abonnement est bon !", "Il est bien actif : ce n'est pas lui le souci. Continuons.",
        path = "Valable jusqu'au {d}", step = 4, options = listOf(ZapOpt("Continuer", "ne4", OptKind.YES))),
    "ne3" to ZapNode(ZapPose.THINK, "Regardons votre abonnement.",
        "Dans **Paramètres › Compte** : le statut est « Active » et la date d'expiration n'est pas passée ?",
        path = "Accueil › Paramètres › Compte", step = 4,
        options = listOf(ZapOpt("Oui, tout est bon", "ne4"), ZapOpt("Non, il est expiré", "exp"))),
    // Date passée : Zap propose de rappeler le conseiller (demande de JONATHAN, 03/12/2026).
    "exp" to ZapNode(ZapPose.SAD, "Votre abonnement est terminé.",
        "Rappelez votre conseiller : il peut le renouveler. Dès que c'est fait, tout remarche.",
        path = "Terminé le {d}", step = 5, restore = true,
        options = listOf(ZapOpt("D'accord, je rappelle mon conseiller", CLOSE, OptKind.YES), ZapOpt("Recommencer", "start"))),
    "ne4" to ZapNode(ZapPose.POINT, "Je recharge les listes de chaînes.", step = 5,
        fix = ZapFix.RELOAD, fixLabel = "Recharger pour moi", doneSay = "C'est fait, les listes sont rechargées. Ça marche ?", next = "rb1"),

    // Télécommande
    "te1" to ZapNode(ZapPose.POINT, "Changez les piles de la télécommande.",
        "Des piles faibles font des touches qui répondent une fois sur deux.", step = 1, options = ok("te2")),
    "te2" to ZapNode(ZapPose.POINT, "Visez bien la box.",
        "Rien ne doit cacher la box : pas de meuble, de vitre ou d'objet devant.", step = 2, options = ok("rb1")),

    // Code parental
    "pc1" to ZapNode(ZapPose.WOW, "Le code parental de départ est 0000.",
        "C'est lui qui ouvre les catégories adultes. Si vous l'avez changé et oublié, votre technicien peut le remettre.",
        step = 1, options = ok("tech")),

    // Mise à jour
    "mj0" to ZapNode(ZapPose.THINK, "Que se passe-t-il avec la mise à jour ?", step = 1,
        options = listOf(ZapOpt("Elle reste bloquée", "mj1"), ZapOpt("Vérifier si je suis à jour", VERSION))),
    // Le bouton « Aide de Zap » de la fenêtre de mise à jour arrive directement ici (demande de JONATHAN).
    "mj1" to ZapNode(ZapPose.THINK, "Qu'est-ce qu'Android vous affiche ?", step = 2,
        options = listOf(
            ZapOpt("Une fenêtre avec « Installer »", "mjI"),
            ZapOpt("Une demande d'autorisation", "mjA"),
            ZapOpt("Rien, ça reste sur « Patientez »", "mj2"),
        )),
    "mjI" to ZapNode(ZapPose.POINT, "Choisissez « Installer ».",
        "[Avec les flèches, allez sur **Installer** (souvent en bas à droite), puis appuyez sur OK.|Touchez **Installer**, en bas de la fenêtre.] Surtout pas « Annuler ». EXTV se ferme quelques secondes, puis se rouvre tout seul.",
        step = 3,
        options = listOf(ZapOpt("Relancer l'installation", RETRY, OptKind.ACTION)) + ok("mj2")),
    "mjA" to ZapNode(ZapPose.POINT, "Autorisez EXTV à installer sa mise à jour.",
        "[Sur la page qui s'ouvre, allez sur **EXTV** ou **Autoriser cette source**, appuyez sur OK pour l'activer, puis sur Retour.|Sur la page qui s'ouvre, activez **Autoriser cette source**, puis revenez en arrière.] L'installation repart toute seule : choisissez alors **Installer**.",
        step = 3,
        options = listOf(ZapOpt("Ouvrir la page d'autorisation", PERM, OptKind.ACTION)) + ok("mj2")),
    "mj2" to ZapNode(ZapPose.POINT, "Redémarrez [la box|l'appareil] et rouvrez EXTV.",
        "La mise à jour reprend toute seule au démarrage.", step = 4, options = ok("tech")),
    // Zap vérifie lui-même la version (demande de JONATHAN, 03/12/2026) et relance la mise à jour s'il en manque une.
    "mjOk" to ZapNode(ZapPose.JOY, "Bonne nouvelle : EXTV est à jour !", "Vous avez déjà la dernière version, il n'y a rien à faire.",
        path = "Version installée : {v}", step = 4,
        options = listOf(ZapOpt("Fermer", CLOSE, OptKind.YES), ZapOpt("J'ai un autre souci", "start"))),
    "mjNew" to ZapNode(ZapPose.POINT, "Une nouvelle version est prête : je lance la mise à jour.",
        "La fenêtre de mise à jour va s'ouvrir. [Si Android le demande, allez sur **Installer** avec les flèches et appuyez sur OK.|Si Android le demande, touchez **Installer**.] EXTV se ferme quelques secondes, puis se rouvre tout seul.",
        path = "Version installée : {v} › nouvelle version : {n}", step = 4,
        options = listOf(ZapOpt("Lancer la mise à jour", UPDATE, OptKind.ACTION), ZapOpt("Plus tard", CLOSE))),
    "mjErr" to ZapNode(ZapPose.SHRUG, "Je n'arrive pas à vérifier la version.", "Vérifiez qu'Internet fonctionne, puis réessayez.", step = 4,
        options = listOf(ZapOpt("Réessayer", VERSION), ZapOpt("Toujours pas", "ne1", OptKind.NO, react = ZapPose.SHRUG))),

    // --- Outils de Zap (demande de JONATHAN, 16/12/2026) ---------------------------------------
    // Abonnement déjà utilisé : le serveur compte les écrans ouverts (« {c} » = « 1 sur 1 »).
    "accBusy" to ZapNode(ZapPose.WOW, "Votre abonnement est déjà utilisé sur un autre appareil !",
        "Il ne marche que sur **un seul écran à la fois**. Arrêtez l'autre appareil (télé, téléphone, tablette…), attendez une minute, puis relancez la chaîne.",
        path = "Écrans ouverts : {c}", step = 3, options = ok("chP")),
    "accCh" to ZapNode(ZapPose.JOY, "Votre abonnement est bon, et personne d'autre ne l'utilise.", "Continuons.",
        path = "Valable jusqu'au {d}", step = 2, options = listOf(ZapOpt("Continuer", "wt0", OptKind.YES))),
    "accCu" to ZapNode(ZapPose.JOY, "Votre abonnement est bon, et personne d'autre ne l'utilise.", "Continuons.",
        path = "Valable jusqu'au {d}", step = 2, options = listOf(ZapOpt("Continuer", "sp0", OptKind.YES))),

    // Chaîne témoin : une chaîne gratuite hors abonnement. Si elle passe, l'appareil et Internet vont bien.
    "wt0" to ZapNode(ZapPose.POINT, "Je vais lancer une chaîne de test.",
        "C'est une chaîne gratuite qui marche presque toujours. Si elle passe, [votre box|votre appareil] et Internet vont bien.", step = 3,
        options = listOf(ZapOpt("Lancer la chaîne de test", WITNESS, OptKind.ACTION), ZapOpt("Passer cette étape", "wtR"))),
    "wt1" to ZapNode(ZapPose.WORK, "Je lance la chaîne de test…", "Ça peut prendre quelques secondes.", step = 3,
        options = listOf(ZapOpt("Passer cette étape", "wtR"))),
    "wtOk" to ZapNode(ZapPose.JOY, "La chaîne de test marche !",
        "Donc [votre box|votre appareil] et Internet vont bien : c'est du côté des chaînes de l'abonnement que ça coince.", step = 4,
        options = listOf(ZapOpt("Continuer", "wtR", OptKind.YES))),
    "wtKo" to ZapNode(ZapPose.SAD, "Même ma chaîne de test ne passe pas.",
        "Le souci vient donc de la connexion Internet, pas de vos chaînes.", step = 4,
        options = listOf(ZapOpt("Continuer", "ne2", OptKind.YES))),
    "wtR" to ZapNode(ZapPose.POINT, "Je recharge les listes de chaînes.", step = 5,
        fix = ZapFix.RELOAD, fixLabel = "Recharger pour moi", doneSay = "C'est fait, les listes sont rechargées. Ça marche ?", next = "chP"),

    // Test de débit vers le serveur de l'abonnement (« {s} » = vitesse mesurée, jamais dite à voix haute).
    "sp0" to ZapNode(ZapPose.POINT, "Je vais mesurer la vitesse de votre Internet.",
        "Je télécharge un morceau de film depuis votre serveur pendant quelques secondes.", step = 3,
        options = listOf(ZapOpt("Mesurer la vitesse", SPEED, OptKind.ACTION), ZapOpt("Passer cette étape", "cu3"))),
    "spFast" to ZapNode(ZapPose.JOY, "Votre Internet est assez rapide !",
        "Même la qualité **FHD** passe sans souci : ce n'est pas la vitesse qui fait couper.",
        path = "Vitesse mesurée : {s}", step = 4, options = listOf(ZapOpt("Continuer", "cuP", OptKind.YES))),
    "spMid" to ZapNode(ZapPose.POINT, "Votre Internet suffit pour la HD, mais c'est juste pour la FHD.",
        "Prenez les chaînes en **HD** plutôt qu'en **FHD** : elles demandent deux fois moins d'Internet.",
        path = "Vitesse mesurée : {s}", step = 4, options = ok(LINK)),
    "spSlow" to ZapNode(ZapPose.SAD, "Votre Internet est trop lent pour regarder sans coupure.",
        "En attendant, prenez les chaînes en **SD**. Voyons d'où vient la lenteur.",
        path = "Vitesse mesurée : {s}", step = 4, options = listOf(ZapOpt("Continuer", LINK, OptKind.YES))),
    "spErr" to ZapNode(ZapPose.SHRUG, "Je n'arrive pas à mesurer la vitesse.", step = 4,
        options = listOf(ZapOpt("Réessayer", SPEED), ZapOpt("Continuer", "cu3"))),

    // Profil 1 à la demande (demande de JONATHAN, 15/12/2026) : il reste en place, même si l'abonné quitte.
    "p1" to ZapNode(ZapPose.POINT, "Je vais remettre vos réglages sur le profil 1.",
        "Ce sont les réglages d'origine de l'appli, ceux qui marchent sur la plupart des [box|appareils].", step = 1,
        fix = ZapFix.PROFILE1, fixLabel = "Remettre le profil 1 pour moi",
        doneSay = "C'est fait, vous êtes sur le profil 1. Ça marche ?", next = "start"),

    // Redémarrage
    "rb1" to ZapNode(ZapPose.POINT, "[Redémarrons la box TV.|Redémarrons votre appareil.]",
        "[Débranchez la prise de la box **30 secondes**, rebranchez, puis rouvrez EXTV.|Éteignez complètement votre téléphone ou tablette, rallumez-le, puis rouvrez EXTV.]", step = 6, options = ok("tech")),

    // Fins
    "tech" to ZapNode(ZapPose.PHONE, "Je n'ai pas trouvé, mais votre technicien va vous aider.",
        "Appelez-le. Il pourra voir votre écran à distance pour régler le problème. J'ai remis vos réglages sur le profil 1.", step = 7, profile1 = true,
        options = listOf(
            ZapOpt("Préparer l'aide à distance", ANYDESK, OptKind.ACTION),
            ZapOpt("Recommencer", "start"),
            ZapOpt("Fermer", CLOSE),
        )),
    "success" to ZapNode(ZapPose.JOY, "Super ! C'est réparé.", "Bon visionnage ! Je reste là si vous avez besoin.", step = 8,
        options = listOf(ZapOpt("Fermer", CLOSE, OptKind.YES), ZapOpt("J'ai un autre souci", "start"))),
    "later" to ZapNode(ZapPose.OPEN, "D'accord, à tout à l'heure !", "Vos réglages sont remis sur le profil 1.", step = 8, profile1 = true,
        options = listOf(ZapOpt("Fermer", CLOSE, OptKind.YES), ZapOpt("Recommencer", "start"))),
)

// --- Réglages : appliquer, puis remettre comme avant ---------------------------------------------

/** Réglages du lecteur au moment où l'abonné a ouvert l'assistant. */
private data class PlayerSnapshot(
    val engine: String, val matchFps: Boolean, val liveFormat: String, val audio: String, val hw: Boolean,
) {
    companion object {
        fun of(s: LocalStore) = PlayerSnapshot(s.playerEngine, s.matchFrameRate, s.liveFormat, s.audioOutput, s.hwDecoding)
    }

    fun applyTo(s: LocalStore) {
        val formatChanged = s.liveFormat != liveFormat
        s.playerEngine = engine
        s.matchFrameRate = matchFps
        s.liveFormat = liveFormat
        s.audioOutput = audio
        s.hwDecoding = hw
        if (formatChanged) App.instance.resetRepository()
    }
}

/**
 * Les deux profils de réglages (choix de JONATHAN, 02/12/2026).
 * Profil 1 = réglages par défaut de l'appli. Profil 2 = lecteur Natif, 50/60 Hz activé, flux en MPEG-TS.
 */
private fun isProfile2(s: LocalStore) = s.playerEngine == "native" && s.matchFrameRate && s.liveFormat == "ts"

private fun applyProfile(s: LocalStore, profile: Int) {
    val formatBefore = s.liveFormat
    s.playerEngine = "native"
    if (profile == 2) {
        s.matchFrameRate = true
        s.liveFormat = "ts"
    } else {
        s.matchFrameRate = false
        s.liveFormat = "m3u8"
    }
    if (s.liveFormat != formatBefore) App.instance.resetRepository()
}

/**
 * Profil 1 complet = tous les réglages du lecteur que Zap touche, remis aux défauts de l'appli
 * (lecteur Natif, 50/60 Hz désactivé, HLS, sortie audio par défaut, décodage matériel activé).
 */
private fun applyFullProfile1(s: LocalStore) {
    applyProfile(s, 1)
    s.audioOutput = "android_audiotrack"
    s.hwDecoding = true
}

/** Étape déjà sans objet (ex. le lecteur est déjà sur VLC) : Zap passe à la suivante. */
private fun alreadyDone(fix: ZapFix, s: LocalStore) = when (fix) {
    ZapFix.VLC -> s.playerEngine == "vlc"
    // Déjà sur mpv, ou appareil qui ne peut pas le faire tourner (Android < 8, processeur x86).
    ZapFix.MPV -> s.playerEngine == "mpv" || !com.extv.player.player.MpvPlayerActivity.isSupported()
    ZapFix.AUDIO_OPENSLES -> s.audioOutput == "opensles"
    ZapFix.HW_OFF -> !s.hwDecoding
    ZapFix.PROFILE, ZapFix.PROFILE1, ZapFix.RELOAD -> false
}

private fun applyFix(fix: ZapFix, s: LocalStore, profile: Int) {
    when (fix) {
        ZapFix.PROFILE -> applyProfile(s, profile)
        ZapFix.PROFILE1 -> applyFullProfile1(s)
        ZapFix.VLC -> s.playerEngine = "vlc"
        ZapFix.MPV -> s.playerEngine = "mpv"
        ZapFix.AUDIO_OPENSLES -> s.audioOutput = "opensles"
        ZapFix.HW_OFF -> s.hwDecoding = false
        ZapFix.RELOAD -> App.instance.resetRepository()
    }
}

/** Le serveur compte déjà autant d'écrans ouverts que l'abonnement en permet. */
private fun accountBusy(i: com.extv.player.data.AccountInfo): Boolean {
    val max = i.maxConnections ?: return false
    val active = i.activeConnections ?: return false
    return max > 0 && active >= max
}

// --- Écran ---------------------------------------------------------------------------------------

private class HistoryEntry(val id: String, val done: Boolean)

private const val TRY = "@try"
/** Ce que Zap dit quand l'abonné choisit une réponse, en alternance. */
private val ACKS = listOf("Ok !", "D'accord !")
private const val TRY_SAY = "Allez essayer, et revenez me voir !"  // phrase de JONATHAN (03/12/2026)
private const val RESUME_SAY = "Vous revoilà ! Alors, ça marche ?"

/**
 * « Aller essayer » (demande de JONATHAN) : Zap se range le temps que l'abonné essaie la solution, et
 * garde la question en mémoire. Au retour sur l'accueil (ou au prochain appui sur Assistance), il revient
 * sur la même question. Les réglages changés ne sont pas remis entre-temps. Oublié au bout de 2 heures.
 */
object ZapSession {
    internal class Saved(
        val current: String, val done: Boolean, val appliedProfile: Int, val history: List<Pair<String, Boolean>>,
        val snapshot: Any, val changed: Boolean, val touch: Boolean, val at: Long = System.currentTimeMillis(),
    )

    @Volatile internal var saved: Saved? = null

    /** Un essai est en cours : l'accueil rouvre Zap tout seul. */
    fun pending(): Boolean = saved?.let { System.currentTimeMillis() - it.at < 2 * 3600_000L } ?: false

    internal fun take(): Saved? = saved.also { saved = null }?.takeIf { System.currentTimeMillis() - it.at < 2 * 3600_000L }
}

/**
 * Assistant de dépannage plein écran, ouvert par le bouton « Assistance ».
 * @param onAnyDesk l'abonné veut l'aide à distance : l'appelant ouvre AnyDesk (ou sa préparation).
 * @param startAt première question (« mj1 » depuis la fenêtre de mise à jour, sans « Aller essayer »).
 * @param onRetryUpdate fenêtre de mise à jour : Zap se ferme et relance l'installation.
 */
@Composable
fun ZapAssistant(
    onDismiss: () -> Unit,
    onAnyDesk: () -> Unit,
    startAt: String = "device",
    onRetryUpdate: (() -> Unit)? = null,
) {
    val store = App.instance.store
    val fromUpdate = onRetryUpdate != null
    val resumeFrom = remember { if (fromUpdate) null else ZapSession.take() }
    var snapshot by remember { mutableStateOf((resumeFrom?.snapshot as? PlayerSnapshot) ?: PlayerSnapshot.of(store)) }
    var changed by remember { mutableStateOf(resumeFrom?.changed ?: false) }
    var solved by remember { mutableStateOf(false) }

    var current by remember { mutableStateOf(resumeFrom?.current ?: startAt) }
    var done by remember { mutableStateOf(resumeFrom?.done ?: false) }
    var appliedProfile by remember { mutableIntStateOf(resumeFrom?.appliedProfile ?: 2) }
    val history = remember {
        mutableStateListOf<HistoryEntry>().apply { resumeFrom?.history?.forEach { add(HistoryEntry(it.first, it.second)) } }
    }
    var resumed by remember { mutableStateOf(resumeFrom != null) }
    var busyPose by remember { mutableStateOf<ZapPose?>(null) }
    var busyText by remember { mutableStateOf("") }
    var cheer by remember { mutableStateOf(false) }
    var focusIndex by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    var ackTurn by remember { mutableIntStateOf(0) }
    // Zap lit sa bulle, puis la réponse que l'abonné valide (demande de JONATHAN, pour les malvoyants).
    val context = LocalContext.current
    val voice = remember { ZapVoice(context) }
    DisposableEffect(Unit) { onDispose { voice.stop() } }

    fun restoreIfNeeded() {
        if (changed && !solved) {
            snapshot.applyTo(store)
            changed = false
        }
    }

    /** Profil 1 remis : il devient le nouveau « comme avant », Zap ne le défait plus en quittant. */
    fun keepProfile1() {
        snapshot = PlayerSnapshot.of(store)
        changed = false
    }

    /** Zap n'a pas réussi à dépanner : profil 1 (sauf si l'abonné a dit « Ça marche ! »). */
    fun fallBackToProfile1() {
        if (solved) return
        applyFullProfile1(store)
        keepProfile1()
    }

    fun close() {
        restoreIfNeeded()
        onDismiss()
    }

    val node = TREE.getValue(current)
    val profile = if (done) appliedProfile else if (isProfile2(store)) 1 else 2
    // Smartphone ou tablette : pas de télécommande, textes adaptés et écran au doigt.
    var touch by remember { mutableStateOf(resumeFrom?.touch ?: detectTouch(context)) }
    var newVersion by remember { mutableStateOf<com.extv.player.data.Updater.Release?>(null) }
    var accountEnd by remember { mutableStateOf<Long?>(null) }
    var accountCons by remember { mutableStateOf<String?>(null) }
    var speed by remember { mutableStateOf<Double?>(null) }
    var witnessRun by remember { mutableIntStateOf(0) }
    fun fill(text: String) = adapt(text, touch).replace("{p}", profile.toString())
        .replace("{v}", com.extv.player.data.Updater.currentVersion).replace("{n}", newVersion?.versionName ?: "")
        .replace("{d}", accountEnd?.let { formatLongDate(it) } ?: "")
        .replace("{c}", accountCons ?: "")
        .replace("{s}", speed?.let { "%.1f Mbit/s".format(java.util.Locale.FRANCE, it) } ?: "")
    /** Ligne du bas cachée quand la valeur à afficher manque (abonnement sans date de fin, etc.). */
    fun fillPath(p: String) = when {
        "{d}" in p && accountEnd == null -> ""
        "{c}" in p && accountCons == null -> ""
        "{s}" in p && speed == null -> ""
        else -> fill(p)
    }

    var say: String
    var sub: String
    val path: String
    var options: List<ZapOpt>
    var pose: ZapPose
    if (node.fix != null && !done) {
        say = fill(node.say); sub = fill(node.sub); path = fillPath(node.path); pose = node.pose
        options = listOf(ZapOpt(fill(node.fixLabel), ACT, OptKind.ACTION), ZapOpt("Passer cette étape", node.next))
    } else if (node.fix != null) {
        say = fill(node.doneSay); sub = ""; path = ""; pose = if (cheer) ZapPose.JOY else ZapPose.OPEN
        options = ok(node.next)
    } else {
        say = fill(node.say); sub = fill(node.sub); path = fillPath(node.path); pose = node.pose
        options = node.options.map { ZapOpt(fill(it.text), it.to, it.kind, it.react) }
            .filter { it.text.isNotBlank() && (it.to != RETRY || fromUpdate) }
    }
    // Toute question « Ça marche ? » propose d'abord d'aller essayer (sauf dans la fenêtre de mise à jour,
    // qui bloque l'appli : l'abonné essaie avec « Relancer l'installation »).
    if (current != "device" && !fromUpdate && options.any { it.kind == OptKind.YES } && options.any { it.kind == OptKind.NO }) {
        options = listOf(ZapOpt("Aller essayer", TRY, OptKind.TRY)) + options
    }
    if (resumed) {
        // Retour après l'essai : la question seule suffit (demande de JONATHAN, 03/12/2026).
        sub = ""
        say = RESUME_SAY
        pose = ZapPose.WAVE
        options = options.filter { it.kind != OptKind.TRY }
    }
    busyPose?.let { pose = it }
    val busy = busyPose != null
    LaunchedEffect(say, sub, busy) { if (!busy) voice.enqueue(say, sub) }

    fun resolve(target: String): String {
        var to = target
        // Saute les étapes déjà faites (lecteur déjà sur VLC, etc.).
        while (true) {
            val n = TREE[to] ?: break
            if (touch && n.tvOnly) { to = n.options.firstOrNull { it.kind == OptKind.NO }?.to ?: "tech"; continue }
            val f = n.fix ?: break
            if (alreadyDone(f, store)) to = n.next else break
        }
        return to
    }

    /** Passe à une question trouvée par un outil de Zap (le « Retour » ramène à la question d'avant). */
    fun jump(to: String) {
        history.add(HistoryEntry(current, done))
        current = to
        done = false
        busyPose = null
    }

    /**
     * Zap vérifie l'abonnement : expiré, ou déjà utilisé sur un autre écran (le serveur compte les écrans ouverts).
     * « @account:ok:échec » choisit la question suivante si tout va bien et s'il n'arrive pas à vérifier.
     */
    fun checkAccount(target: String) {
        val parts = target.split(':')
        val okNode = parts.getOrNull(1) ?: "accOk"
        val failNode = parts.getOrNull(2) ?: "ne3"
        resumed = false
        busyPose = ZapPose.WORK
        busyText = "Je vérifie votre abonnement…"
        voice.enqueue(busyText)
        scope.launch {
            val started = System.currentTimeMillis()
            suspend fun load() = runCatching { App.instance.repository()?.accountInfo() }.getOrNull()
            var info = load()
            // Une chaîne arrêtée il y a quelques secondes peut encore compter comme écran ouvert : Zap revérifie.
            if (info != null && accountBusy(info)) {
                delay(5000)
                info = load() ?: info
            }
            delay((1500 - (System.currentTimeMillis() - started)).coerceAtLeast(0))
            accountEnd = info?.expDate
            accountCons = info?.let { "${it.activeConnections} sur ${it.maxConnections}" }
            val expired = info != null && (
                !info.authenticated ||
                    (info.status != null && !info.status.equals("Active", ignoreCase = true)) ||
                    (info.expDate != null && info.expDate < System.currentTimeMillis())
                )
            val to = when {
                info == null -> failNode
                expired -> "exp"
                accountBusy(info) -> "accBusy"
                else -> okNode
            }
            if (to == "exp") restoreIfNeeded()
            jump(to)
        }
    }

    fun go(target: String, react: ZapPose?) {
        if (busy) return
        if (target.startsWith(ACCOUNT)) { checkAccount(target); return }
        when (target) {
            WITNESS -> {
                resumed = false
                witnessRun++
                jump("wt1")
                return
            }
            SPEED -> {
                resumed = false
                busyPose = ZapPose.WORK
                busyText = "Je mesure la vitesse…"
                voice.enqueue(busyText)
                scope.launch {
                    val mbps = com.extv.player.data.ZapTools.measureServerSpeed()
                    speed = mbps
                    jump(
                        when {
                            mbps == null -> "spErr"
                            mbps >= com.extv.player.data.ZapTools.FHD_MBPS -> "spFast"
                            mbps >= com.extv.player.data.ZapTools.HD_MBPS -> "spMid"
                            else -> "spSlow"
                        },
                    )
                }
                return
            }
            LINK -> {
                // Zap voit lui-même le branchement : plus besoin de le demander.
                val to = when (com.extv.player.data.ZapTools.link(context)) {
                    com.extv.player.data.ZapTools.Link.WIFI, com.extv.player.data.ZapTools.Link.MOBILE -> "cu4"
                    com.extv.player.data.ZapTools.Link.ETHERNET -> "cu6"
                    com.extv.player.data.ZapTools.Link.UNKNOWN -> "cu3"
                }
                go(to, react)
                return
            }
            CLOSE -> { close(); return }
            ANYDESK -> { restoreIfNeeded(); onAnyDesk(); return }
            RETRY -> {
                voice.stop()
                onDismiss()
                onRetryUpdate?.invoke()
                return
            }
            VERSION -> {
                resumed = false
                busyPose = ZapPose.WORK
                busyText = "Je vérifie votre version…"
                voice.enqueue(busyText)
                scope.launch {
                    val started = System.currentTimeMillis()
                    val result = runCatching { com.extv.player.data.Updater.check() }
                    delay((1500 - (System.currentTimeMillis() - started)).coerceAtLeast(0))
                    newVersion = result.getOrNull()
                    if (current != "mjErr") history.add(HistoryEntry(current, done))
                    current = when {
                        result.isFailure -> "mjErr"
                        newVersion == null -> "mjOk"
                        else -> "mjNew"
                    }
                    done = false
                    busyPose = null
                }
                return
            }
            UPDATE -> {
                voice.stop()
                onDismiss()
                if (onRetryUpdate != null) onRetryUpdate() else newVersion?.let { com.extv.player.data.Updater.requested.value = it }
                return
            }
            PERM -> {
                runCatching { com.extv.player.data.Updater.openInstallPermission(context) }
                // Au retour, l'installation repart : Zap explique déjà le bouton « Installer ».
                history.add(HistoryEntry(current, done))
                current = "mjI"
                done = false
                return
            }
            FLIP -> {
                touch = !touch
                go("start", react)
                return
            }
            TRY -> {
                busyPose = ZapPose.WAVE
                busyText = TRY_SAY
                voice.enqueue(TRY_SAY)
                ZapSession.saved = ZapSession.Saved(
                    current, done, appliedProfile, history.map { it.id to it.done }, snapshot, changed, touch,
                )
                scope.launch {
                    delay(3500)
                    onDismiss()
                }
                return
            }
        }
        resumed = false
        busyPose = react ?: ZapPose.THINK
        busyText = ""
        scope.launch {
            delay(if (react != null) 850 else 550)
            val to = resolve(target)
            history.add(HistoryEntry(current, done))
            if (to == "start") {
                restoreIfNeeded()
                solved = false
                history.clear()
            }
            if (to == "success") solved = true
            if (TREE[to]?.restore == true) restoreIfNeeded()
            if (TREE[to]?.profile1 == true) fallBackToProfile1()
            current = to
            done = false
            cheer = false
            busyPose = null
        }
    }

    fun act() {
        val f = node.fix ?: return
        if (busy) return
        busyPose = ZapPose.WORK
        busyText = "Je m'en occupe…"
        voice.enqueue(busyText)
        scope.launch {
            delay(1500)
            appliedProfile = profile
            applyFix(f, store, profile)
            if (f == ZapFix.PROFILE1) keepProfile1() else if (f != ZapFix.RELOAD) changed = true
            history.add(HistoryEntry(current, false))
            done = true
            cheer = true
            busyPose = null
            delay(1300)
            cheer = false
        }
    }

    fun back() {
        if (busy) return
        if (resumed) { resumed = false; return }
        if (history.isEmpty()) { close(); return }
        val h = history.removeAt(history.lastIndex)
        current = h.id
        done = h.done
    }

    Dialog(
        onDismissRequest = { back() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .background(Brush.radialGradient(listOf(Color(0xFF5C101C), Color(0xFF26080D), Color(0xFF120507)), radius = 1800f)),
        ) {
            val portrait = maxWidth < maxHeight
            val showDevice = current == "device" && !busy
            val screenHeight = maxHeight
            val cols = if (options.size > 4 && !portrait) 2 else 1
            val rows = (options.size + cols - 1) / cols
            val lookY = if (rows > 1) (focusIndex / cols).toFloat() / (rows - 1) * 10f - 2f else 3f
            val lookX = 6f + (focusIndex % cols) * 3f
            val stepCount = minOf(node.step, TOTAL_STEPS)

            // Marge de sécurité de l'écran (cadrage TV) : le dialogue est une fenêtre à part, il ne l'hérite pas.
            val overscan = effectiveOverscan() / 100f
            val padH = (if (portrait) 16.dp else 32.dp) + maxWidth * overscan
            val padV = (if (portrait) 16.dp else 18.dp) + screenHeight * overscan
            // Défilement propre à chaque question : la réponse sélectionnée est toujours ramenée à l'écran.
            val scroll = remember(current, done) { ScrollState(0) }

            val panel: @Composable (Modifier) -> Unit = { mod ->
                Box(mod, contentAlignment = Alignment.CenterStart) {
                Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(vertical = 8.dp, horizontal = 4.dp)) {
                    if (witnessRun > 0 && (current == "wt1" || current == "wtOk")) {
                        // Chaîne témoin, sans le son (Zap parle par-dessus). Zap passe tout seul au résultat.
                        WitnessVideo(
                            run = witnessRun,
                            modifier = Modifier
                                .fillMaxWidth(if (portrait) 1f else 0.55f)
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.Black),
                        ) { works ->
                            if (current == "wt1") {
                                current = if (works) "wtOk" else "wtKo"
                                done = false
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    Bubble(if (busy) busyText else say, if (busy) "" else sub, if (busy) "" else path, busy, portrait)
                    Spacer(Modifier.height(if (portrait) 14.dp else 14.dp))
                    OptionGrid(
                        key = "$current/$done",
                        options = options,
                        cols = cols,
                        enabled = !busy,
                        autoFocus = !touch,
                        onFocus = { focusIndex = it },
                        onClick = { o ->
                            // Zap ne répète pas la réponse : il dit « OK » ou « D'accord », chacun son tour (demande de
                            // JONATHAN). Pas pour les boutons qui ont déjà leur propre phrase (« Je m'en occupe… »).
                            if (!busy && o.kind != OptKind.ACTION && o.kind != OptKind.TRY) {
                                voice.say(ACKS[ackTurn % ACKS.size])
                                ackTurn++
                            }
                            if (o.to == ACT) act() else go(o.to, o.react)
                        },
                    )
                }
                }
            }

            Column(Modifier.fillMaxSize().padding(horizontal = padH, vertical = padV)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(C.Accent))
                    Text("ASSISTANCE EXTV", color = C.Accent, fontWeight = FontWeight.Black, fontSize = 14.sp, letterSpacing = 1.5.sp, modifier = Modifier.padding(start = 10.dp))
                    Spacer(Modifier.weight(1f))
                    if (touch) {
                        // Au doigt : boutons Retour et Fermer (pas de touche Retour de télécommande).
                        TouchChip("Retour") { back() }
                        Spacer(Modifier.width(8.dp))
                        TouchChip("Fermer") { close() }
                        Spacer(Modifier.width(14.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        repeat(TOTAL_STEPS) { i ->
                            Box(Modifier.size(8.dp).clip(CircleShape).background(if (i < stepCount) C.Accent else Color(0x26FFFFFF)))
                        }
                    }
                }
                if (portrait) {
                    Row(Modifier.fillMaxWidth().height(screenHeight * 0.3f)) {
                        ZapCharacter(pose, Modifier.weight(1f).fillMaxHeight(), lookX, lookY)
                        if (showDevice) ZapDevice(touch, Modifier.weight(0.8f).fillMaxHeight().padding(vertical = 18.dp))
                    }
                    panel(Modifier.weight(1f).fillMaxWidth())
                } else {
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        if (showDevice) {
                            // Question « On est bien sur… ? » : Zap se décale et montre l'appareil à sa droite.
                            ZapCharacter(pose, Modifier.weight(0.22f).fillMaxHeight().padding(vertical = 12.dp), lookX, lookY)
                            ZapDevice(touch, Modifier.weight(0.16f).fillMaxHeight().padding(vertical = 40.dp))
                        } else {
                            ZapCharacter(pose, Modifier.weight(0.38f).fillMaxHeight().padding(vertical = 12.dp), lookX, lookY)
                        }
                        Spacer(Modifier.width(12.dp))
                        panel(Modifier.weight(0.62f).fillMaxHeight())
                    }
                    Text(
                        if (touch) "Touchez une réponse" else "▲ ▼ ◀ ▶  choisir     OK  valider     Retour  question précédente",
                        color = C.TextDim, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally),
                    )
                }
            }
        }
    }
}

/**
 * Lit les chaînes témoins l'une après l'autre (15 s chacune au plus) et dit si une image est apparue.
 * Lecteur à part, coupé dès que Zap passe à une autre question.
 */
@Composable
private fun WitnessVideo(run: Int, modifier: Modifier, onResult: (Boolean) -> Unit) {
    val context = LocalContext.current
    val report by rememberUpdatedState(onResult)
    val player = remember(run) {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(App.instance.http)))
            .build()
            .apply { volume = 0f; playWhenReady = true }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    LaunchedEffect(player) {
        for (url in com.extv.player.data.ZapTools.WITNESS_STREAMS) {
            val shown = CompletableDeferred<Boolean>()
            val listener = object : Player.Listener {
                override fun onRenderedFirstFrame() { shown.complete(true) }
                override fun onPlayerError(error: PlaybackException) { shown.complete(false) }
            }
            player.addListener(listener)
            player.setMediaItem(MediaItem.fromUri(url))
            player.prepare()
            val works = withTimeoutOrNull(15_000) { shown.await() } ?: false
            player.removeListener(listener)
            if (works) { report(true); return@LaunchedEffect }
            player.stop()
        }
        report(false)
    }
    AndroidView(
        factory = { TextureView(it) },
        update = { player.setVideoTextureView(it) },
        modifier = modifier,
    )
}

@Composable
private fun Bubble(say: String, sub: String, path: String, busy: Boolean, portrait: Boolean) {
    AnimatedContent(
        targetState = Triple(say, sub, path) to busy,
        transitionSpec = { (fadeIn() + slideInVertically { it / 12 }) togetherWith fadeOut() },
        label = "bubble",
    ) { (texts, isBusy) ->
        val (s, sb, p) = texts
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(C.Text)
                .padding(horizontal = 22.dp, vertical = 14.dp),
        ) {
            if (s.isNotEmpty()) Text(s, color = Color(0xFF1B1012), fontWeight = FontWeight.Black, fontSize = if (portrait) 20.sp else 22.sp, lineHeight = if (portrait) 25.sp else 27.sp)
            if (isBusy) Text("• • •", color = Color(0x991B1012), fontWeight = FontWeight.Black, fontSize = 22.sp)
            if (sb.isNotEmpty()) Text(bold(sb), color = Color(0xFF4A3A3C), fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 6.dp))
            if (p.isNotEmpty()) {
                Text(
                    p, color = Color(0xFF5C101C), fontWeight = FontWeight.ExtraBold, fontSize = 14.sp,
                    modifier = Modifier.padding(top = 10.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x145C101C)).padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
        }
    }
}

private fun bold(text: String): AnnotatedString = buildAnnotatedString {
    text.split("**").forEachIndexed { i, part ->
        if (i % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight.Black, color = Color(0xFF5C101C))) { append(part) } else append(part)
    }
}

@Composable
private fun OptionGrid(key: String, options: List<ZapOpt>, cols: Int, enabled: Boolean, autoFocus: Boolean, onFocus: (Int) -> Unit, onClick: (ZapOpt) -> Unit) {
    val first = remember(key) { FocusRequester() }
    LaunchedEffect(key) {
        if (!autoFocus) return@LaunchedEffect
        delay(60)
        runCatching { first.requestFocus() }
    }
    Column(Modifier.alpha(if (enabled) 1f else 0.35f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.chunked(cols).forEachIndexed { r, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                row.forEachIndexed { c, o ->
                    val index = r * cols + c
                    OptionButton(
                        o,
                        Modifier.weight(1f),
                        focusRequester = if (index == 0) first else null,
                        onFocus = { onFocus(index) },
                        onClick = { if (enabled) onClick(o) },
                    )
                }
                if (row.size < cols) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun OptionButton(o: ZapOpt, modifier: Modifier, focusRequester: FocusRequester?, onFocus: () -> Unit, onClick: () -> Unit) {
    val (icon: ImageVector, iconBg: Color) = when (o.kind) {
        OptKind.YES -> Icons.Default.Check to Color(0xFF6FCF8E)
        OptKind.NO -> Icons.Default.Close to Color(0xFFF0A35B)
        OptKind.ACTION -> Icons.Default.Star to C.Accent
        OptKind.TRY -> Icons.Default.PlayArrow to Color(0xFF7FB2FF)
        OptKind.NORMAL -> when (o.to) {
            "start" -> Icons.Default.Refresh to Color(0x24FFFFFF)
            CLOSE -> Icons.Default.Close to Color(0x24FFFFFF)
            else -> Icons.Default.KeyboardArrowRight to Color(0x24FFFFFF)
        }
    }
    FocusTile(
        onClick = onClick,
        modifier = modifier,
        focusRequester = focusRequester,
        onFocus = onFocus,
        shape = RoundedCornerShape(14.dp),
        normalColor = if (o.kind == OptKind.ACTION) Color(0x33E6B450) else Color(0x14FFFFFF),
        focusedColor = C.Accent,
        focusScale = 1.04f,
    ) { focused ->
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(24.dp).clip(CircleShape).background(if (focused) Color(0xFF2A1606) else iconBg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = if (focused) C.Accent else if (o.kind == OptKind.NORMAL) C.Text else Color(0xFF1B1012), modifier = Modifier.size(16.dp))
            }
            Text(
                o.text,
                color = if (focused) Color(0xFF2A1606) else C.Text,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 15.sp,
                lineHeight = 19.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
}

@Composable
private fun TouchChip(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = C.Text,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 14.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0x22FFFFFF))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

/** Appareil deviné (Zap le fait confirmer) : une box, même déclarée comme tablette, n'a pas d'écran tactile. */
internal fun detectTouch(context: android.content.Context): Boolean {
    val pm = context.packageManager
    val tvMode = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK) ==
        android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
    val leanback = pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
    val touchscreen = pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN)
    return touchscreen && !tvMode && !leanback
}
