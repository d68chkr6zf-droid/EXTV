package com.extv.player.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.extv.player.data.TvCast
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Téléphone : liste des TV du Wi-Fi (Chromecast / Google TV et TV DLNA) ; un appui y envoie [media].
 * [onSent] reçoit le nom de la TV : le lecteur du téléphone se ferme alors (une seule connexion par abonnement).
 */
@Composable
fun SendToTvDialog(media: TvCast.Media, onDismiss: () -> Unit, onSent: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var targets by remember { mutableStateOf<List<TvCast.Target>>(emptyList()) }
    var searching by remember { mutableStateOf(true) }
    var sending by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        val stop = TvCast.discover(context) { targets = it }
        onDispose { stop() }
    }
    LaunchedEffect(Unit) {
        delay(12_000)
        searching = false
    }

    fun go(target: TvCast.Target) {
        if (sending != null) return
        sending = target.id
        message = null
        scope.launch {
            val error = TvCast.play(context, target, media)
            sending = null
            if (error == null) onSent(target.name) else message = error
        }
    }

    AlertDialog(
        onDismissRequest = { if (sending == null) onDismiss() },
        containerColor = C.Surface2,
        title = { Text("Envoyer sur la TV", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(
                    "TV et téléphone sur le même Wi-Fi. La lecture continue sur la TV et s'arrête ici.",
                    color = C.TextDim,
                    fontSize = 14.sp,
                )
                Spacer(Modifier.size(12.dp))
                targets.forEach { t ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp)
                            .background(C.Surface, RoundedCornerShape(10.dp))
                            .clickable { go(t) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CastIcon(Modifier.size(22.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(t.name, fontWeight = FontWeight.Bold)
                            Text(if (t.kind == TvCast.Kind.CAST) "Chromecast / Google TV" else "TV connectée (DLNA)", color = C.TextDim, fontSize = 12.sp)
                        }
                        if (sending == t.id) CircularProgressIndicator(Modifier.size(20.dp), color = C.Accent, strokeWidth = 2.dp)
                    }
                }
                if (searching) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = C.Accent, strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Recherche des TV…")
                    }
                } else if (targets.isEmpty()) {
                    Text(
                        "Aucune TV trouvée. Vérifiez que la TV est allumée et sur le même Wi-Fi, ou essayez la recopie d'écran.",
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                // Pour les TV qui ne savent faire que la recopie (Miracast, Smart View…) : réglage Android.
                Text(
                    "Recopie de tout l'écran du téléphone",
                    color = C.Accent,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 10.dp).clickable {
                        val opened = runCatching {
                            context.startActivity(Intent(Settings.ACTION_CAST_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }.isSuccess
                        message = if (opened) null else
                            "Sur ce téléphone, ouvrez le volet du haut puis « Smart View », « Caster » ou « Recopie de l'écran »."
                    },
                )
                message?.let { Text(it, color = C.Error, modifier = Modifier.padding(top = 12.dp)) }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = { if (sending == null) onDismiss() }) { Text("Annuler", color = C.TextDim) }
        },
    )
}

/** Icône « Cast » habituelle : écran ouvert en bas à gauche, avec trois ondes qui en partent. */
@Composable
fun CastIcon(modifier: Modifier = Modifier, color: Color = Color.White) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.09f
        // Cadre de l'écran, ouvert sur le coin bas gauche (là où partent les ondes).
        val frame = Path().apply {
            moveTo(w * 0.06f, h * 0.36f)
            lineTo(w * 0.06f, h * 0.16f)
            lineTo(w * 0.94f, h * 0.16f)
            lineTo(w * 0.94f, h * 0.84f)
            lineTo(w * 0.62f, h * 0.84f)
        }
        drawPath(frame, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val origin = Offset(w * 0.06f, h * 0.84f)
        // Point d'origine puis deux arcs concentriques.
        drawCircle(color, radius = w * 0.075f, center = Offset(origin.x + w * 0.04f, origin.y - w * 0.04f))
        for (r in listOf(w * 0.26f, w * 0.46f)) {
            drawArc(
                color,
                startAngle = 270f,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = Offset(origin.x - r, origin.y - r),
                size = Size(r * 2, r * 2),
                style = Stroke(stroke, cap = StrokeCap.Round),
            )
        }
    }
}
