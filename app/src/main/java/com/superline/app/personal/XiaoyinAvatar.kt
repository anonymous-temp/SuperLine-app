package com.superline.app.personal

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import com.wangzan101.mika.R

@Composable
fun XiaoyinAvatar(size: Dp, modifier: Modifier = Modifier) {
    Image(
        painterResource(R.drawable.superline_launcher),
        contentDescription = null,
        modifier = modifier.size(size).clip(CircleShape),
        contentScale = ContentScale.Crop,
    )
}

@Composable
internal fun PersonalAssistantAvatar(size: Dp, medical: Boolean) {
    if (medical || !com.superline.app.Product.UPSTREAM_UPDATES) XiaoyinAvatar(size)
    else Image(
        painterResource(R.drawable.mika_launcher_art),
        contentDescription = null,
        modifier = Modifier.size(size).clip(RoundedCornerShape(size / 2)),
        contentScale = ContentScale.Crop,
    )
}
