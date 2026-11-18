package com.superline.app.personal

import androidx.compose.foundation.layout.Column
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
internal fun XiaoyinHeader(status: XiaoyinStatus) {
    val color = MikaTheme.colors
    Column(
        Modifier.padding(top = 7.dp).semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(Product.ASSISTANT, style = MikaType.Title, color = color.ink)
        Text(status.label, style = MikaType.Caption, color = color.ink2)
    }
}
