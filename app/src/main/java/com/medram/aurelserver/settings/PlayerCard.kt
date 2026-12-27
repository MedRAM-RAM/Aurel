package com.medram.aurelserver.settings

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import com.medram.aurelserver.install.PlayerDownload
import com.medram.aurelserver.install.PlayerInstall
import com.medram.aurelserver.ui.design.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun PlayerCard(kit: SettingsKit) {
    val act = kit.act
    val version by produceState<String?>(null) {
        value = withContext(Dispatchers.IO) { PlayerDownload.version(act.applicationContext) }
    }
    Group("Get Aurel Player") {
        Inside {
            Text(tr("TV") + (version?.let { " · " + ltr(it) } ?: ""), color = Jx.text, fontSize = 18.sp)
            val code = PlayerDownload.DOWNLOADER_CODE_TV
            if (code.isEmpty()) {
                Text(tr("Type this address in the Downloader app"), color = Jx.muted, fontSize = 14.sp)
            } else {
                Text(ltr("Downloader"), color = Jx.muted, fontSize = 14.sp)
                Text(ltr(code), color = Jx.text, fontSize = 30.sp, fontFamily = FontFamily.Monospace)
                PillButton(tr("Copy code"), { kit.copyToClipboard("Downloader", code) })
            }
            Address(kit, PlayerDownload.TV)
            var show by remember { mutableStateOf(false) }
            PillButton(tr("QR code"), { show = !show }, Modifier.fillMaxWidth().padding(top = 8.dp))
            if (show) {
                val qr by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null) {
                    value = withContext(Dispatchers.Default) {
                        BarcodeEncoder().encodeBitmap(PlayerDownload.TV, BarcodeFormat.QR_CODE, 480, 480).asImageBitmap()
                    }
                }
                qr?.let { Image(it, tr("QR code"), Modifier.align(Alignment.CenterHorizontally).size(200.dp)) }
            }
            PillButton(tr("Share"), {
                val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, PlayerDownload.TV)
                act.startActivity(Intent.createChooser(intent, null))
            }, Modifier.fillMaxWidth().padding(top = 8.dp), style = PillStyle.OUTLINE)
            Text(tr("Phone"), Modifier.padding(top = 20.dp), color = Jx.text, fontSize = 18.sp)
            PillButton(tr("Install now"), { PlayerInstall.start(act) }, Modifier.fillMaxWidth().padding(top = 8.dp), style = PillStyle.PRIMARY)
            Address(kit, PlayerDownload.PHONE)
        }
    }
}

@Composable
private fun Address(kit: SettingsKit, url: String) {
    Text(ltr(url), Modifier.padding(vertical = 8.dp), color = Jx.text, fontSize = 14.sp)
    PillButton(tr("Copy link"), { kit.copyToClipboard("Aurel Player", url) }, Modifier.fillMaxWidth(), style = PillStyle.OUTLINE)
}
