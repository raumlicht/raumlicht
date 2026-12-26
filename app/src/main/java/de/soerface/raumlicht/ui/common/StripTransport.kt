package de.soerface.raumlicht.ui.common

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.stringResource

/** Whether the strips of the open view hang on a USB cable (texts then name the cable, not the Wi-Fi). */
val LocalUsbStrips = staticCompositionLocalOf { false }

/** [network] or, for strips on a USB cable ([LocalUsbStrips]), [usb]. */
@Composable
fun stripText(@StringRes network: Int, @StringRes usb: Int): String = stringResource(if (LocalUsbStrips.current) usb else network)
