package de.soerface.raumlicht.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.R
import de.soerface.raumlicht.ui.theme.Amber
import de.soerface.raumlicht.ui.theme.RlIcons

enum class BannerKind { INFO, WARNING, ERROR }

private fun BannerKind.colors(): Triple<Color, Color, Color> = when (this) {
    // container, content, icon
    BannerKind.INFO -> Triple(Color(0xFF202024), Color(0xFFE8E4DE), Color(0xFFB4AFA8))
    BannerKind.WARNING -> Triple(Color(0xFF3A2E14), Color(0xFFFFE2B0), Amber)
    BannerKind.ERROR -> Triple(Color(0xFF3B1F1F), Color(0xFFFFDAD6), Color(0xFFFFB4AB))
}

/**
 * The app's one pattern for problems and notes: an icon, what happened (title), optionally why or
 * what to do (text), up to two actions, and the technical text folded away under "Details".
 */
@Composable
fun StatusBanner(
    kind: BannerKind,
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = when (kind) {
        BannerKind.INFO -> RlIcons.Info
        else -> RlIcons.Error
    },
    text: String? = null,
    action: String? = null,
    onAction: () -> Unit = {},
    secondAction: String? = null,
    onSecondAction: () -> Unit = {},
    /** Technical details (an exception text): shown only after a tap on "Details". */
    details: String? = null,
    /** Set: the banner can be swiped away (either side); see [rememberBannerState]. */
    onDismiss: (() -> Unit)? = null,
) {
    if (onDismiss != null) {
        val state = rememberSwipeToDismissBoxState()
        SwipeToDismissBox(
            state = state,
            backgroundContent = {},
            modifier = modifier,
            onDismiss = { onDismiss() },
        ) {
            StatusBanner(kind, title, Modifier, icon, text, action, onAction, secondAction, onSecondAction, details, onDismiss = null)
        }
        return
    }
    val (container, content, iconColor) = kind.colors()
    var open by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(12.dp), color = container, contentColor = content, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 14.dp, top = 10.dp, bottom = 4.dp, end = 4.dp), verticalAlignment = Alignment.Top) {
            Icon(icon, contentDescription = null, tint = iconColor, modifier = Modifier.padding(top = 2.dp).size(22.dp))
            Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                text?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (open && details != null) Text(details, style = MaterialTheme.typography.bodySmall, color = content.copy(alpha = 0.7f))
                if (action != null || secondAction != null || details != null) {
                    Row {
                        action?.let { TextButton(onClick = onAction) { Text(it, color = iconColor) } }
                        secondAction?.let { TextButton(onClick = onSecondAction) { Text(it, color = iconColor) } }
                        if (details != null) TextButton(onClick = { open = !open }) {
                            Text(stringResource(if (open) R.string.action_hide_details else R.string.action_details), color = content.copy(alpha = 0.7f))
                        }
                    }
                } else Row(Modifier.padding(bottom = 6.dp)) {}
            }
        }
    }
}
