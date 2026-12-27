package de.soerface.raumlicht.ui.common

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity

/**
 * For a text field in a scrolling page whose scroll area shrinks with the keyboard
 * (`imePadding()` before `verticalScroll()`): while the field is focused, scrolls it back into
 * view whenever the keyboard grows (opening, switching to emoji, landscape), so it is never left
 * under the keyboard. The keyboard's height is watched outside composition (no recomposition
 * while it animates), and nothing scrolls when it shrinks or closes.
 */
@Composable
fun Modifier.keepInViewWithKeyboard(): Modifier {
    val requester = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    LaunchedEffect(focused) {
        if (!focused) return@LaunchedEffect
        var last = 0
        snapshotFlow { ime.getBottom(density) }.collectLatest { h ->
            val grew = h > last
            last = h
            if (grew) requester.bringIntoView()
        }
    }
    return bringIntoViewRequester(requester).onFocusChanged { focused = it.isFocused }
}
