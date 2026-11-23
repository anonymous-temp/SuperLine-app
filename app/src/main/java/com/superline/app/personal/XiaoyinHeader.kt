package com.superline.app.personal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.superline.app.Product
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType

@Composable
internal fun XiaoyinHeader(status: XiaoyinStatus?) {
    val color = MikaTheme.colors
    Column(
        Modifier.padding(top = 7.dp).semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(Product.ASSISTANT, style = MikaType.Title, color = color.ink)
        status?.let {
            val waiting = it == XiaoyinStatus.Waiting
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (waiting) Box(Modifier.size(6.dp).background(color.warnSolid, CircleShape))
                Text(it.label, style = MikaType.Caption, color = if (waiting) color.warn else color.ink2)
            }
        }
    }
}
