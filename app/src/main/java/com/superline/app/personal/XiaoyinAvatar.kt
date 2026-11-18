package com.superline.app.personal

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import com.wangzan101.mika.R

@Composable
fun XiaoyinAvatar(size: Dp) {
    Image(painterResource(R.drawable.xiaoyin_avatar), null, Modifier.size(size))
}
