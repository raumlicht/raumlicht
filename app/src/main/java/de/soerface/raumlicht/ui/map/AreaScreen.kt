package de.soerface.raumlicht.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.soerface.raumlicht.R
import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.map.OrbitCamera
import de.soerface.raumlicht.map.PaintTool
import de.soerface.raumlicht.map.StrokeSize
import de.soerface.raumlicht.map.Viewport
import de.soerface.raumlicht.rooms.Room
import de.soerface.raumlicht.ui.AreaTools
import de.soerface.raumlicht.ui.BrushMode3D
import de.soerface.raumlicht.ui.Palette
import de.soerface.raumlicht.ui.PaintUiState
import de.soerface.raumlicht.ui.Session
import de.soerface.raumlicht.ui.common.BannerKind
import de.soerface.raumlicht.ui.common.StatusBanner
import de.soerface.raumlicht.ui.common.labelRes
import de.soerface.raumlicht.ui.common.rememberBannerState
import de.soerface.raumlicht.ui.theme.Amber
import de.soerface.raumlicht.ui.theme.RlIcons
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * What is done in the 2D and 3D areas. One choice for both: Paint and Effects change what is on
 * the strips, which are the same in both areas.
 */
enum class AreaTab(val icon: ImageVector, val label: Int) {
    PAINT(RlIcons.Brush, R.string.tab_paint),
    EFFECTS(RlIcons.Effects, R.string.tab_effects),
    SCENES(RlIcons.Scenes, R.string.tab_scenes),
}

/** How the open room's maps are looked at: the 2D map's zoom, the 3D view's camera. Each area keeps its own. */
@Stable
class MapViews {
    var viewport by mutableStateOf<Viewport?>(null)
    var camera by mutableStateOf<OrbitCamera?>(null)
}

/** The map's share of the height under the tabs: the same in every tab and both areas, whatever scrolls under it. */
private const val MAP_SHARE = 0.44f

/** The map's share of the width in landscape, where the controls are beside it. */
private const val MAP_SHARE_WIDE = 0.55f

/**
 * The frame both areas share, in this order: the room (strips, other rooms), Stop / Play and power
 * at the top; Paint, Effects, Scenes; the map, always at the same place and size; the controls
 * scrolling under it (beside it in landscape) in one column.
 */
@Composable
fun AreaFrame(
    topBar: @Composable () -> Unit,
    tab: AreaTab,
    onTab: (AreaTab) -> Unit,
    /** Problems, between map and controls: they never move or resize the map. */
    banners: @Composable () -> Unit,
    map: @Composable (Modifier) -> Unit,
    controls: @Composable (Modifier) -> Unit,
) {
    Scaffold(topBar = topBar) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            ChoiceBar(
                AreaTab.entries, selected = tab, onSelect = onTab, icon = { it.icon }, label = { stringResource(it.label) },
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(top = 6.dp)) {
                val fullWidth = maxWidth
                if (maxWidth > maxHeight * 1.2f) {
                    Row(Modifier.fillMaxSize()) {
                        map(Modifier.width(fullWidth * MAP_SHARE_WIDE).fillMaxHeight().padding(start = 12.dp, bottom = 6.dp))
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            banners()
                            controls(Modifier.weight(1f))
                        }
                    }
                } else {
                    val mapHeight = maxHeight * MAP_SHARE
                    Column(Modifier.fillMaxSize()) {
                        map(Modifier.fillMaxWidth().height(mapHeight).padding(horizontal = 12.dp))
                        banners()
                        controls(Modifier.weight(1f).padding(top = 8.dp))
                    }
                }
            }
        }
    }
}

/** One choice of a few, side by side with icons: the area's tabs, the paint tools. [stacked]: the label under the icon (for four). */
@Composable
internal fun <T> ChoiceBar(
    items: List<T>,
    selected: T?,
    onSelect: (T) -> Unit,
    icon: (T) -> ImageVector,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier,
    stacked: Boolean = false,
) {
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        items.forEachIndexed { i, t ->
            SegmentedButton(
                selected = selected == t,
                onClick = { onSelect(t) },
                shape = SegmentedButtonDefaults.itemShape(i, items.size),
                icon = {},
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                label = {
                    if (stacked) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(icon(t), null, Modifier.size(20.dp))
                        Text(label(t), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                    } else Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(icon(t), null, Modifier.size(18.dp))
                        Text(label(t), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp))
                    }
                },
            )
        }
    }
}

/**
 * The areas' top bar: the room's name opens the choice of its strips and of the other rooms;
 * Stop hands the strips back to WLED while something plays, else Play starts it again; power.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AreaTopBar(
    title: String,
    session: Session?,
    ledCount: Int,
    /** Whether something of ours is on the strips. */
    playing: Boolean,
    /** Plays the tab's content again, null: nothing to play. */
    onPlay: (() -> Unit)?,
    onStop: () -> Unit,
    onPower: (Boolean) -> Unit,
    /** Whole room (null) or one strip of it. */
    onView: (String?) -> Unit,
    /** The other rooms with their names. */
    others: List<Pair<Room, String>>,
    onOpenRoom: (Room) -> Unit,
    /** The room's page: its strips and maps. */
    onEditRoom: (() -> Unit)?,
) {
    var menu by remember { mutableStateOf(false) }
    TopAppBar(
        title = {
            Box {
                Column(Modifier.clickable(onClickLabel = stringResource(R.string.room_choose)) { menu = true }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f, fill = false))
                        Icon(RlIcons.ExpandMore, contentDescription = null, modifier = Modifier.padding(start = 2.dp).size(22.dp))
                    }
                    if (session != null) {
                        val solo = session.roomDevices.firstOrNull { it.id == session.soloDeviceId }
                        Text(
                            listOfNotNull(
                                solo?.let { stringResource(R.string.room_only_strip, it.label) }
                                    ?: if (session.roomDevices.size > 1) stringResource(R.string.room_all_strips) else null,
                                stringResource(R.string.leds_count, ledCount),
                                if (session.demo) stringResource(R.string.demo) else null,
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (solo != null) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (session != null && session.roomDevices.size > 1) {
                        MenuChoice(stringResource(R.string.room_all_strips), session.soloDeviceId == null) { menu = false; if (session.soloDeviceId != null) onView(null) }
                        session.roomDevices.forEach { d ->
                            MenuChoice(stringResource(R.string.room_only_strip, d.label), session.soloDeviceId == d.id) { menu = false; if (session.soloDeviceId != d.id) onView(d.id) }
                        }
                        HorizontalDivider()
                    }
                    others.forEach { (r, name) ->
                        DropdownMenuItem(text = { Text(name) }, leadingIcon = { Icon(RlIcons.Room, null) }, onClick = { menu = false; onOpenRoom(r) })
                    }
                    if (others.isNotEmpty() && onEditRoom != null) HorizontalDivider()
                    if (onEditRoom != null) DropdownMenuItem(text = { Text(stringResource(R.string.room_edit)) }, leadingIcon = { Icon(RlIcons.Edit, null) }, onClick = { menu = false; onEditRoom() })
                }
            }
        },
        actions = {
            if (playing) IconButton(onClick = onStop) { Icon(RlIcons.Stop, contentDescription = stringResource(R.string.menu_back_to_wled)) }
            else if (onPlay != null) IconButton(onClick = onPlay) { Icon(RlIcons.Play, contentDescription = stringResource(R.string.action_play)) }
            if (session?.on != null) {
                IconButton(onClick = { onPower(!session.on) }) {
                    Icon(
                        RlIcons.Power,
                        contentDescription = stringResource(if (session.on) R.string.action_switch_off else R.string.action_switch_on),
                        tint = if (session.on) Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
    )
}

@Composable
private fun MenuChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, color = if (selected) Amber else MaterialTheme.colorScheme.onSurface) },
        leadingIcon = { if (selected) Icon(RlIcons.Check, null, tint = Amber) else Spacer(Modifier.size(24.dp)) },
        onClick = onClick,
    )
}

/** An area with nothing to show yet: what is missing and the one button that gets it. */
@Composable
fun AreaEmpty(
    icon: ImageVector,
    title: String,
    text: String?,
    action: String?,
    actionIcon: ImageVector?,
    onAction: () -> Unit,
    busy: Boolean = false,
    modifier: Modifier = Modifier,
    extra: @Composable () -> Unit = {},
) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(48.dp))
        else Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(64.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        text?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
        action?.let {
            Button(onClick = onAction, modifier = Modifier.widthIn(min = 200.dp).heightIn(min = 48.dp)) {
                actionIcon?.let { i -> Icon(i, null, Modifier.padding(end = 8.dp).size(18.dp)) }
                Text(it)
            }
        }
        extra()
    }
}

/** Key of the link-lost banner while all strips are shown (not one on its own). */
private const val ALL_STRIPS = "all"

/** A strip does not answer, or the strips stopped following the stream ([linkLost]: why). Each can be swiped away until what it reports changes. */
@Composable
fun AreaBanners(session: Session, linkLost: String?, onReconnect: () -> Unit, onRetryAp: () -> Unit) {
    val offline = session.offline
    val offlineBanner = rememberBannerState(offline.map { it.deviceId }.toSet().ifEmpty { null })
    val linkBanner = rememberBannerState(if (linkLost != null) session.soloDeviceId ?: ALL_STRIPS else null)
    if (offlineBanner.visible) {
        val names = offline.joinToString { it.label }
        val otherOnAp = offline.any { de.soerface.raumlicht.wled.DeviceIdentity.otherName(it.error) != null }
        StatusBanner(
            kind = BannerKind.WARNING,
            icon = RlIcons.Wifi,
            title = if (offline.size == 1) stringResource(R.string.room_strip_offline, names) else stringResource(R.string.room_strips_offline, names),
            text = listOfNotNull(
                // another WLED answers on the access point of a strip (wled/DeviceIdentity): nothing is sent to it
                offline.mapNotNull { de.soerface.raumlicht.wled.DeviceIdentity.otherName(it.error) }.distinct().takeIf { it.isNotEmpty() }
                    ?.let { stringResource(R.string.err_ap_other_device, it.joinToString()) + "." },
                // the room asked for its AP several times and another WLED still answers: the user decides
                if (session.apGaveUp && otherOnAp) stringResource(R.string.room_ap_gave_up, de.soerface.raumlicht.discovery.WledAp.MAX_WRONG_AP_TRIES) else null,
                // the saved BSSID of the strips' AP was not found: "Try again" asks by name
                if (session.apBssidMissed) stringResource(R.string.room_ap_bssid_missed) else null,
                // a strip on its own access point (WLED-AP) the phone is not connected to
                if (offline.any { it.error?.contains(de.soerface.raumlicht.discovery.WledAp.NOT_CONNECTED) == true }) stringResource(R.string.room_ap_offline) else null,
                if (offline.size < session.devices.size) stringResource(R.string.room_others_keep_playing) else null,
            ).joinToString(" ").ifEmpty { null },
            action = stringResource(R.string.action_try_again),
            onAction = { if (session.apRetry) onRetryAp() else onReconnect() },
            onDismiss = offlineBanner.dismiss,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
        )
    }
    if (linkLost != null && linkBanner.visible) {
        StatusBanner(
            kind = BannerKind.ERROR,
            icon = RlIcons.Wifi,
            title = stringResource(R.string.room_link_lost),
            text = linkLost,
            action = stringResource(R.string.action_reconnect),
            onAction = onReconnect,
            onDismiss = linkBanner.dismiss,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
        )
    }
}

/** An entry of the map's "View" menu; [checked] non-null: an option that is on or off. */
data class ViewOption(val icon: ImageVector, val label: String, val checked: Boolean? = null, val enabled: Boolean = true, val onClick: () -> Unit)

/** What lies on the map in both areas: "View" (top right), a running test pattern (top left), the gesture hint (bottom, for a moment). */
@Composable
fun MapOverlays(options: List<ViewOption>, pattern: String?, onStopPattern: () -> Unit, hint: String?, hintKey: Any?, modifier: Modifier = Modifier) {
    // the hint shows for a few seconds after the tool (or area) changed, then gets out of the way
    var hintVisible by remember { mutableStateOf(true) }
    LaunchedEffect(hintKey) {
        hintVisible = true
        delay(5_000)
        hintVisible = false
    }
    var menu by remember { mutableStateOf(false) }
    val surface = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f)
    Box(modifier) {
        Row(Modifier.align(Alignment.TopEnd).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            pattern?.let { p ->
                Surface(shape = RoundedCornerShape(20.dp), color = surface) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 14.dp)) {
                        Text(stringResource(R.string.pattern_running, p), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = onStopPattern) { Text(stringResource(R.string.action_stop)) }
                    }
                }
            }
            Box {
                Surface(shape = RoundedCornerShape(20.dp), color = surface) {
                    TextButton(onClick = { menu = true }) {
                        Icon(RlIcons.Visibility, null, Modifier.size(18.dp))
                        Text(stringResource(R.string.map_view), Modifier.padding(start = 6.dp))
                    }
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    options.forEach { o ->
                        DropdownMenuItem(
                            text = { Text(o.label) },
                            leadingIcon = { Icon(o.icon, null) },
                            trailingIcon = if (o.checked == true) ({ Icon(RlIcons.Check, stringResource(R.string.state_on), tint = Amber) }) else null,
                            enabled = o.enabled,
                            onClick = { menu = false; o.onClick() },
                        )
                    }
                }
            }
        }
        if (hint != null && hintVisible) {
            Surface(shape = RoundedCornerShape(12.dp), color = surface, modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)) {
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
            }
        }
    }
}

/** A paint tool as offered in an area: moving the view, or one of the [PaintTool]s. */
private data class ToolChoice(val tool: PaintTool?)

/** The paint controls, the same in both areas; only the brush's reach (what lies behind) is 3D's own. */
@Composable
internal fun PaintControls(
    in3D: Boolean,
    paint: PaintUiState,
    tools: AreaTools,
    radius3D: Float,
    savedColors: de.soerface.raumlicht.effects.SavedColors,
    colorActions: ColorActions?,
    onTool: (PaintTool) -> Unit,
    onMove: () -> Unit,
    onStrokeSize: (Float) -> Unit,
    onBrushMode3D: (BrushMode3D) -> Unit,
    onColor: (Int) -> Unit,
    onBrightness: (Float) -> Unit,
    onFill: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ChoiceBar(
            items = listOf(ToolChoice(null)) + PaintTool.entries.map(::ToolChoice),
            selected = ToolChoice(if (tools.move) null else tools.tool),
            onSelect = { c -> c.tool?.let(onTool) ?: onMove() },
            icon = { c -> c.tool?.icon() ?: if (in3D) RlIcons.Rotate else RlIcons.Move },
            label = { c -> stringResource(c.tool?.labelRes() ?: if (in3D) R.string.tool_view else R.string.tool_move) },
            stacked = true,
        )
        ColorChoice(
            selected = paint.color,
            recent = savedColors.recent,
            onPick = onColor,
            onCustom = { c -> colorActions?.picked(c); onColor(c) },
            actions = colorActions,
        ) {
            Swatch(selected = paint.color == Palette.OFF, onClick = { onColor(Palette.OFF) }, size = 40) {
                Icon(
                    RlIcons.Eraser,
                    contentDescription = stringResource(R.string.paint_eraser),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(5.dp),
                )
            }
        }
        if (!tools.move && (tools.tool == PaintTool.BRUSH || tools.tool == PaintTool.LIGHT)) {
            val size = tools.sizeOf(tools.tool)
            LabeledSlider(
                stringResource(R.string.paint_size),
                StrokeSize.toSlider(size),
                { v -> onStrokeSize(StrokeSize.fromSlider(v)) },
                0f..1f,
                if (in3D) "%.0f cm".format(radius3D * 100) else "%.1f×".format(size),
            )
        }
        BrightnessRow(paint.brightness, onBrightness)
        if (in3D && !tools.move && tools.tool == PaintTool.BRUSH) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.paint_reach), style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(84.dp))
                BrushMode3D.entries.forEach { m ->
                    FilterChip(selected = paint.brushMode3D == m, onClick = { onBrushMode3D(m) }, label = { Text(stringResource(m.labelRes()), maxLines = 1) })
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            OutlinedButton(onClick = onFill, modifier = Modifier.weight(1f)) {
                Icon(RlIcons.Fill, null, Modifier.size(18.dp))
                Text(stringResource(R.string.paint_fill_all), Modifier.padding(start = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(onClick = onClear, modifier = Modifier.weight(1f)) {
                Icon(RlIcons.Eraser, null, Modifier.size(18.dp))
                Text(stringResource(R.string.paint_clear_all), Modifier.padding(start = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private fun PaintTool.icon(): ImageVector = when (this) {
    PaintTool.BRUSH -> RlIcons.Brush
    PaintTool.TAP -> RlIcons.Tap
    PaintTool.LIGHT -> RlIcons.Light
}

/** How to touch the map with the tool (or, in the Effects tab, for the effect) selected. */
@Composable
internal fun mapHint(tab: AreaTab, in3D: Boolean, tools: AreaTools, brushMode: BrushMode3D, kind: EffectKind): String? = when (tab) {
    AreaTab.SCENES -> null
    AreaTab.EFFECTS -> stringResource(
        when {
            kind == EffectKind.PATH -> R.string.hint_fx_path
            kind.usesDirection && in3D -> R.string.hint_fx_direction_3d
            kind.usesDirection -> R.string.hint_fx_direction
            kind.usesOrigin -> R.string.hint_fx_origin
            in3D -> R.string.hint3d_view
            else -> R.string.hint_fx_watch
        },
    )
    AreaTab.PAINT -> stringResource(
        when {
            tools.move -> if (in3D) R.string.hint3d_view else R.string.hint_move
            tools.tool == PaintTool.BRUSH && !in3D -> R.string.hint_brush
            tools.tool == PaintTool.BRUSH && brushMode == BrushMode3D.THROUGH -> R.string.hint3d_brush_through
            tools.tool == PaintTool.BRUSH -> R.string.hint3d_brush
            tools.tool == PaintTool.TAP -> if (in3D) R.string.hint3d_tap else R.string.hint_tap
            else -> if (in3D) R.string.hint3d_light else R.string.hint_light
        },
    )
}

@Composable
internal fun BrightnessRow(brightness: Float, onBrightness: (Float) -> Unit) {
    LabeledSlider(stringResource(R.string.brightness), brightness, onBrightness, 0.05f..1f, "${(brightness * 100).roundToInt()} %")
}

/** The stroke size circle shows on the map for a moment after its slider moved: whether it does, and the call for a move. */
@Composable
internal fun rememberSizePreview(): Pair<Boolean, () -> Unit> {
    var changes by remember { mutableIntStateOf(0) }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(changes) {
        if (changes == 0) return@LaunchedEffect
        visible = true
        delay(1_200)
        visible = false
    }
    return visible to { changes++ }
}
