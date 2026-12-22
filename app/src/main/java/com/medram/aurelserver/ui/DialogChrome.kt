package com.medram.aurelserver.ui

import android.view.View
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.tr

/** The window every dialog shares: title, optional subtitle, the caller's content, then Cancel / Confirm pills. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DialogChrome(
    title: String, subtitle: String?, content: View?, negText: String?, posText: String?, posColor: Int?,
    onNeg: () -> Unit, onPos: () -> Unit,
) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(Jx.R_CARD)
    Column(Modifier.fillMaxWidth().clip(shape).background(Jx.card).border(1.dp, Jx.line, shape).padding(20.dp)) {
        Text(tr(title), color = Jx.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        if (!subtitle.isNullOrEmpty()) Text(tr(subtitle), color = Jx.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        if (content != null) {
            Spacer(Modifier.height(12.dp))
            // measured last, in the room that is left: a long text scrolls and never pushes the buttons off the screen
            AndroidView(factory = { content }, modifier = Modifier.fillMaxWidth().weight(1f, fill = false))
        }
        if (negText != null || posText != null) {
            Spacer(Modifier.height(20.dp))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (negText != null) PillButton(negText, onNeg, style = PillStyle.OUTLINE, compact = true)
                if (posText != null) {
                    val danger = posColor != null && posColor == com.medram.aurelserver.AppTheme.danger()
                    PillButton(posText, onPos, style = if (danger) PillStyle.DANGER else PillStyle.PRIMARY, compact = true)
                }
            }
        }
    }
}
