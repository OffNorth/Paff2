package com.trackforge.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.trackforge.app.AppViewModel
import com.trackforge.core.io.ShareLink
import com.trackforge.core.model.Circuit

/** Partage par lien `trackforge://c/…` : texte (presse-papiers / messagerie) ou QR code à scanner avec l'appareil photo. */
@Composable
fun ShareLinkDialog(vm: AppViewModel, c: Circuit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val enc = remember(c.id, c.updatedAt) { runCatching { ShareLink.encode(c) } }
    val matrix = remember(enc) {
        enc.getOrNull()?.let { e ->
            runCatching { QRCodeWriter().encode(e.link, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.MARGIN to 1)) }.getOrNull()
        }
    }
    AlertDialog(onDismissRequest = onClose, confirmButton = { TextButton(onClose) { Text("Fermer") } },
        title = { Text("Partager « ${c.name} »") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val e = enc.getOrNull()
                if (e == null) Text("Impossible : ${enc.exceptionOrNull()?.message}", color = MaterialTheme.colorScheme.error)
                else {
                    if (matrix != null) Canvas(Modifier.size(240.dp)) {
                        drawRect(Color.White)
                        val n = matrix.width; val cell = size.width / n
                        for (y in 0 until n) for (x in 0 until n) if (matrix.get(x, y)) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
                    } else Text("QR trop dense pour ce circuit : utilisez le lien texte.", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    Text(if (e.simplified) "Tracé simplifié pour tenir dans le lien : ${e.pointsKept}/${e.pointsTotal} points (écart ≤ ${"%.1f".format(e.toleranceM)} m)." else "Tracé complet (${e.pointsTotal} points).",
                        style = MaterialTheme.typography.labelMedium)
                    Text("Le lien ne contient ni altitude ni réglages de piste. Scanner le QR avec l'appareil photo propose d'ouvrir TrackForge (si le lecteur accepte ce type de lien) ; sinon copiez le lien et utilisez « Importer un lien » dans Mes circuits.",
                        style = MaterialTheme.typography.labelSmall, color = Muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({
                            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("TrackForge", e.link)); vm.toast("Lien copié")
                        }) { Text("Copier") }
                        OutlinedButton({
                            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, e.link), "Partager le lien"))
                        }) { Text("Envoyer…") }
                    }
                }
            }
        })
}
