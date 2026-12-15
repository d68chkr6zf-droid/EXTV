package com.extv.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.extv.player.data.SendToTv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Téléphone : liste des box EXTV trouvées sur le Wi-Fi ; un appui envoie la lecture en cours.
 * [send] (appelé hors du fil principal) renvoie null si la box a accepté, sinon le message d'erreur.
 * [onSent] reçoit le nom de la box : le lecteur du téléphone se ferme alors (une seule connexion par abonnement).
 */
@Composable
fun SendToTvDialog(onDismiss: () -> Unit, send: (host: String, port: Int) -> String?, onSent: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val boxes = remember { mutableStateListOf<SendToTv.Box>() }
    var searching by remember { mutableStateOf(true) }
    var sending by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var manual by remember { mutableStateOf(false) }
    var host by remember { mutableStateOf(SendToTv.lastManualHost(context)) }

    DisposableEffect(Unit) {
        val stop = SendToTv.discover(context) { box ->
            if (boxes.none { it.host == box.host && it.port == box.port }) boxes.add(box)
        }
        onDispose { stop() }
    }
    LaunchedEffect(Unit) {
        delay(8_000)
        searching = false
    }

    fun go(name: String, h: String, port: Int) {
        if (sending != null) return
        sending = name
        message = null
        scope.launch {
            val error = withContext(Dispatchers.IO) { send(h, port) }
            sending = null
            if (error == null) onSent(name) else message = error
        }
    }

    AlertDialog(
        onDismissRequest = { if (sending == null) onDismiss() },
        containerColor = C.Surface2,
        title = { Text("Envoyer sur la TV", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(
                    "Ouvrez EXTV sur la TV (même Wi-Fi que ce téléphone), puis choisissez-la. " +
                        "La lecture continue sur la TV et s'arrête ici.",
                    color = C.TextDim,
                    fontSize = 14.sp,
                )
                Spacer(Modifier.size(12.dp))
                boxes.forEach { box ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp)
                            .background(C.Surface, RoundedCornerShape(10.dp))
                            .clickable { go(box.name, box.host, box.port) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("📺", fontSize = 20.sp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(box.name, fontWeight = FontWeight.Bold)
                            Text(box.host, color = C.TextDim, fontSize = 12.sp)
                        }
                        if (sending == box.name) CircularProgressIndicator(Modifier.size(20.dp), color = C.Accent, strokeWidth = 2.dp)
                    }
                }
                if (boxes.isEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                        if (searching) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = C.Accent, strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text("Recherche des TV avec EXTV…")
                        } else {
                            Text("Aucune TV trouvée. Vérifiez qu'EXTV est ouvert sur la TV, ou entrez son adresse ci-dessous.")
                        }
                    }
                }
                if (manual || (!searching && boxes.isEmpty())) {
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it.trim() },
                        label = { Text("Adresse de la TV (ex. 192.168.1.20)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                    Text(
                        "Elle s'affiche sur la TV dans Paramètres > Envoyer sur la TV.",
                        color = C.TextDim,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                } else {
                    Text(
                        "Entrer l'adresse de la TV",
                        color = C.Accent,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 10.dp).clickable { manual = true },
                    )
                }
                message?.let { Text(it, color = C.Error, modifier = Modifier.padding(top = 12.dp)) }
            }
        },
        confirmButton = {
            if (manual || (!searching && boxes.isEmpty())) {
                TextButton(onClick = {
                    val h = host.substringBefore(':')
                    val port = host.substringAfter(':', "").toIntOrNull() ?: SendToTv.PORT
                    if (h.isNotBlank()) {
                        SendToTv.saveManualHost(context, host)
                        go(h, h, port)
                    }
                }) {
                    Text(if (sending != null) "Envoi…" else "Envoyer", color = C.Accent, fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = { if (sending == null) onDismiss() }) { Text("Annuler", color = C.TextDim) }
        },
    )
}
