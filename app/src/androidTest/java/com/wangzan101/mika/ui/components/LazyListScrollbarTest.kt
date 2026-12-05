package com.wangzan101.mika.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class LazyListScrollbarTest {
    @get:Rule val compose = createComposeRule()

    @Test fun remeasuringWithoutAnItemCountChangeDoesNotRecomposeTheList() {
        lateinit var list: LazyListState
        var compositions = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val state = rememberLazyListState()
            SideEffect {
                list = state
                compositions++
            }
            LazyColumn(Modifier.fillMaxSize().lazyListScrollbar(state, color = Color.Black), state = state) {
                items(100) { Spacer(Modifier.height(48.dp)) }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        var settledCompositions = 0
        compose.runOnIdle {
            assertEquals(100, list.layoutInfo.totalItemsCount)
            settledCompositions = compositions
            list.requestScrollToItem(1)
        }
        repeat(5) {
            compose.waitForIdle()
            compose.mainClock.advanceTimeByFrame()
        }
        compose.runOnIdle {
            assertEquals(1, list.firstVisibleItemIndex)
            assertEquals(100, list.layoutInfo.totalItemsCount)
            assertEquals(settledCompositions, compositions)
        }
    }
}
