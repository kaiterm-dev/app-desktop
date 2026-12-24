package dev.kaiterm.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.window.PopupProperties
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberDialogState
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.geometry.Offset
import java.awt.KeyboardFocusManager
import java.awt.MouseInfo
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import javax.swing.SwingUtilities
import javax.swing.event.PopupMenuEvent
import javax.swing.event.PopupMenuListener

internal val StatusGreen = Color(0xFF3FB950)
internal val StatusRed = Color(0xFFF85149)
internal val StatusAmber = Color(0xFFD29922)

internal object DesktopShapes {
    val Small = RoundedCornerShape(6.dp)
    val Medium = RoundedCornerShape(8.dp)
}

internal object DesktopDimensions {
    val TitleBarHeight = 42.dp
    val SidebarWidth = 280.dp
    val SidebarMinWidth = 200.dp
    val SidebarMaxWidth = 560.dp
    val CollapsedSidebarWidth = 52.dp
    val CompactControlHeight = 30.dp
    // Every single-line field -- text inputs and dropdown triggers alike -- is this tall.
    val FieldHeight = 32.dp
    val FieldIconSize = 20.dp
    val TreeRowHeight = 28.dp
    val IconSize = 22.dp
    val SmallIconSize = 14.dp
    val SpacingXs = 6.dp
    val SpacingSm = 10.dp
    val SpacingMd = 14.dp
}

internal object CenteredPopupPositionProvider : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) =
        IntOffset((windowSize.width - popupContentSize.width) / 2, (windowSize.height - popupContentSize.height) / 2)
}

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun rememberParentCenteredDialogState(width: Dp, height: Dp): androidx.compose.ui.window.DialogState {
    val parent = LocalAwtWindow.current
    val positionWidth = if (width.value.isNaN()) 0.dp else width
    val positionHeight = if (height.value.isNaN()) 0.dp else height
    val position = parent?.let {
        WindowPosition(
            it.x.dp + (it.width.dp - positionWidth) / 2,
            it.y.dp + (it.height.dp - positionHeight) / 2
        )
    } ?: WindowPosition(Alignment.Center)
    return rememberDialogState(
        position = position,
        size = DpSize(width, height)
    )
}

@Composable
private fun CenterPackedDialog(state: androidx.compose.ui.window.DialogState, parent: Window?, dialog: Window) {
    DisposableEffect(parent, dialog) {
        fun center() {
            parent ?: return
            state.position = WindowPosition(
                (parent.x + (parent.width - dialog.width) / 2).dp,
                (parent.y + (parent.height - dialog.height) / 2).dp
            )
        }
        val listener = object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) = center()
        }
        dialog.addComponentListener(listener)
        // Terminal panes are hosted in Swing. On some Linux window managers that heavyweight
        // surface can otherwise be raised above a Compose dialog, leaving a quit confirmation
        // open but unreachable. Keep every prompt above its owner for its short lifetime.
        dialog.isAlwaysOnTop = true
        SwingUtilities.invokeLater {
            center()
            dialog.toFront()
            dialog.requestFocus()
        }
        onDispose {
            dialog.isAlwaysOnTop = false
            dialog.removeComponentListener(listener)
        }
    }
}

/** A small native popup window centered over the active window, above embedded Swing terminals. */
@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun PopupWindow(onDismiss: () -> Unit, width: Dp, height: Dp? = null, content: @Composable ColumnScope.() -> Unit) {
    val parent = LocalAwtWindow.current
    val state = rememberParentCenteredDialogState(width, height ?: Dp.Unspecified)
    DialogWindow(
        onCloseRequest = onDismiss,
        onPreviewKeyEvent = dismissOnEscape(onDismiss),
        title = "",
        state = state,
        resizable = false,
        undecorated = true,
        transparent = true
    ) {
        CenterPackedDialog(state, parent, window)
        DesktopSurface(
            if (height == null) Modifier.width(width) else Modifier.fillMaxSize(),
            shape = DesktopShapes.Medium,
            color = DesktopTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, DesktopTheme.colorScheme.outline)
        ) {
            Column(Modifier.padding(DesktopDimensions.SpacingMd), verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm), content = content)
        }
    }
}

@Composable
internal fun CompactAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    width: Dp = 420.dp,
    height: Dp? = null
) {
    PopupWindow(onDismissRequest, width, height) {
        title?.let { ProvideTextStyle(DesktopTheme.typography.titleLarge, it) }
        Box(if (height == null) Modifier else Modifier.weight(1f)) { text?.invoke() }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm, Alignment.End)) {
            dismissButton?.invoke()
            confirmButton()
        }
    }
}

internal object DesktopTheme {
    val colorScheme: DesktopColors
        @Composable get() = LocalDesktopColors.current
    val typography: DesktopTypography
        @Composable get() = LocalTextStyle().let {
            DesktopTypography(
                headlineMedium = it.copy(fontSize = 24.sp),
                headlineSmall = it.copy(fontSize = 20.sp),
                titleLarge = it.copy(fontSize = 18.sp),
                titleSmall = it.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            )
        }
}

private val DarkDesktopColors = DesktopColors(
    isDark = true, onPrimary = Color(0xFF0B1220), primary = Color(0xFF58A6FF), background = Color(0xFF101722), surfaceContainer = Color(0xFF182231),
    surfaceVariant = Color(0xFF253449), onSurface = Color(0xFFDFE1E5), onSurfaceVariant = Color(0xFF9DA0A8),
    outline = Color(0xFF4E5157), outlineVariant = Color(0xFF393B40), error = Color(0xFFF75464)
)
private val LightDesktopColors = DesktopColors(
    isDark = false, onPrimary = Color.White, primary = Color(0xFF0969DA), background = Color(0xFFF7F9FC), surfaceContainer = Color(0xFFEDF1F7),
    surfaceVariant = Color(0xFFE0E8F2), onSurface = Color(0xFF1E1F22), onSurfaceVariant = Color(0xFF6C707E),
    outline = Color(0xFFC9CCD6), outlineVariant = Color(0xFFEBECF0), error = Color(0xFFDB5860)
)
private val LocalDesktopColors = staticCompositionLocalOf { DarkDesktopColors }
private val LocalDesktopTextStyle = staticCompositionLocalOf { TextStyle(fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.sp) }
private val LocalDesktopContentColor = staticCompositionLocalOf { DarkDesktopColors.onSurface }

@Composable
private fun LocalTextStyle(): TextStyle = MaterialTheme.typography.bodyMedium

private val CompactText = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.sp)
private val CompactTypography = Typography(
    displayLarge = CompactText, displayMedium = CompactText, displaySmall = CompactText,
    headlineLarge = CompactText, headlineMedium = CompactText, headlineSmall = CompactText,
    titleLarge = CompactText, titleMedium = CompactText.copy(fontWeight = FontWeight.Medium), titleSmall = CompactText.copy(fontWeight = FontWeight.Medium),
    bodyLarge = CompactText, bodyMedium = CompactText, bodySmall = CompactText,
    labelLarge = CompactText.copy(fontWeight = FontWeight.Medium), labelMedium = CompactText, labelSmall = CompactText
)

@Composable
internal fun KaiTermTheme(isDark: Boolean, content: @Composable () -> Unit) {
    val colors = if (isDark) DarkDesktopColors else LightDesktopColors
    val scheme = (if (isDark) darkColorScheme() else lightColorScheme()).copy(
        primary = colors.primary, onPrimary = colors.onPrimary, primaryContainer = colors.surfaceVariant, onPrimaryContainer = colors.onSurface,
        secondary = colors.primary, onSecondary = colors.onPrimary, secondaryContainer = colors.outlineVariant, onSecondaryContainer = colors.onSurface,
        background = colors.background, onBackground = colors.onSurface, surface = colors.background, onSurface = colors.onSurface,
        surfaceVariant = colors.surfaceVariant, onSurfaceVariant = colors.onSurfaceVariant, surfaceContainer = colors.surfaceContainer,
        outline = colors.outline, outlineVariant = colors.outlineVariant, error = colors.error, onError = Color.White
    )
    CompositionLocalProvider(LocalDesktopColors provides colors, LocalDesktopTextStyle provides CompactText, LocalDesktopContentColor provides colors.onSurface) {
        MaterialTheme(colorScheme = scheme, typography = CompactTypography, shapes = Shapes(RoundedCornerShape(4.dp), RoundedCornerShape(4.dp), RoundedCornerShape(6.dp), RoundedCornerShape(6.dp), RoundedCornerShape(8.dp))) {
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) { content() }
        }
    }
}

@Composable
internal fun Text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LocalDesktopContentColor.current,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    style: TextStyle = LocalTextStyle()
) {
    androidx.compose.material3.Text(text = text, modifier = modifier, color = color, fontSize = fontSize, fontWeight = fontWeight, fontFamily = fontFamily, textAlign = textAlign, maxLines = maxLines, overflow = overflow, style = style)
}

@Composable
internal fun Text(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    color: Color = LocalDesktopContentColor.current,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    style: TextStyle = LocalTextStyle()
) {
    androidx.compose.material3.Text(text = text, modifier = modifier, color = color, fontSize = fontSize, fontWeight = fontWeight, fontFamily = fontFamily, textAlign = textAlign, maxLines = maxLines, overflow = overflow, style = style)
}

@Composable
internal fun Icon(imageVector: ImageVector, contentDescription: String?, modifier: Modifier = Modifier, tint: Color = LocalDesktopContentColor.current) {
    androidx.compose.material3.Icon(imageVector, contentDescription, modifier, tint)
}

@Composable
internal fun Icon(painter: Painter, contentDescription: String?, modifier: Modifier = Modifier, tint: Color = LocalDesktopContentColor.current) {
    androidx.compose.material3.Icon(painter, contentDescription, modifier, tint)
}

@Composable
internal fun LinearProgressIndicator(modifier: Modifier = Modifier, color: Color = DesktopTheme.colorScheme.primary, trackColor: Color = DesktopTheme.colorScheme.outlineVariant) {
    androidx.compose.material3.LinearProgressIndicator(modifier, color = color, trackColor = trackColor)
}

@Composable
internal fun Slider(value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier) {
    androidx.compose.material3.Slider(value, onValueChange, modifier)
}

@Composable
internal fun DesktopNavigationItem(label: @Composable () -> Unit, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, selectedColor: Color = DesktopTheme.colorScheme.primary) {
    androidx.compose.material3.NavigationDrawerItem(
        label = label, selected = selected, onClick = onClick, modifier = modifier, shape = DesktopShapes.Small,
        colors = androidx.compose.material3.NavigationDrawerItemDefaults.colors(
            selectedContainerColor = selectedColor.copy(alpha = 0.18f), selectedTextColor = selectedColor,
            unselectedTextColor = DesktopTheme.colorScheme.onSurface
        )
    )
}

@Composable
internal fun Tab(selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    androidx.compose.material3.Tab(selected = selected, onClick = onClick, modifier = modifier) { content() }
}

internal fun dismissOnEscape(onDismiss: () -> Unit): (androidx.compose.ui.input.key.KeyEvent) -> Boolean = { event ->
    // An open dropdown gets Escape (and Up/Down/Enter) first, so Escape closes just the dropdown, not the dialog.
    if (DropdownKeys.handle(event)) true
    else if (SearchKeys.handle(event)) true
    else if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) { onDismiss(); true } else false
}

/** Escape handler for an editor dialog: closes at once when nothing changed, otherwise asks before discarding. */
@Composable
internal fun dismissOnEscapeUnlessDirty(isDirty: () -> Boolean, onDismiss: () -> Unit): (androidx.compose.ui.input.key.KeyEvent) -> Boolean {
    var confirming by remember { mutableStateOf(false) }
    if (confirming) {
        TerminalPromptWindow(
            title = "Discard changes?",
            message = "Your unsaved changes will be lost.",
            confirmLabel = "Discard",
            onConfirm = onDismiss,
            onDismiss = { confirming = false }
        )
    }
    return dismissOnEscape { if (isDirty()) confirming = true else onDismiss() }
}

internal data class DesktopColors(
    val isDark: Boolean,
    val onPrimary: Color,
    val primary: androidx.compose.ui.graphics.Color,
    val background: androidx.compose.ui.graphics.Color,
    val surfaceContainer: androidx.compose.ui.graphics.Color,
    val surfaceVariant: androidx.compose.ui.graphics.Color,
    val onSurface: androidx.compose.ui.graphics.Color,
    val onSurfaceVariant: androidx.compose.ui.graphics.Color,
    val outline: androidx.compose.ui.graphics.Color,
    val outlineVariant: androidx.compose.ui.graphics.Color,
    val error: androidx.compose.ui.graphics.Color
)

internal data class DesktopTypography(
    val headlineMedium: TextStyle,
    val headlineSmall: TextStyle,
    val titleLarge: TextStyle,
    val titleSmall: TextStyle
)

internal class DesktopMenuScope {
    internal class Entry(val text: @Composable () -> Unit, val onClick: () -> Unit, val enabled: Boolean, val selected: Boolean)
    internal val entries = mutableListOf<Entry>()
}

// selected = the current value: the dropdown opens scrolled to it and highlights it.
internal fun DesktopMenuScope.DesktopDropdownMenuItem(text: @Composable () -> Unit, onClick: () -> Unit, enabled: Boolean = true, selected: Boolean = false) {
    entries += DesktopMenuScope.Entry(text, onClick, enabled, selected)
}

/**
 * Key routing for the open dropdown. Dialogs pass their preview key events through [dismissOnEscape], which asks
 * this first; the dropdown consumes Up/Down/Enter/Escape and leaves every other key (typing) to the focused field.
 */
internal object DropdownKeys {
    private val handlers = mutableListOf<(androidx.compose.ui.input.key.KeyEvent) -> Boolean>()
    fun register(handler: (androidx.compose.ui.input.key.KeyEvent) -> Boolean) { handlers += handler }
    fun unregister(handler: (androidx.compose.ui.input.key.KeyEvent) -> Boolean) { handlers -= handler }
    fun handle(event: androidx.compose.ui.input.key.KeyEvent): Boolean = handlers.lastOrNull()?.invoke(event) ?: false
}

/** Lets the focused search field consume Escape before its containing dialog can close. */
internal object SearchKeys {
    private val handlers = mutableListOf<(androidx.compose.ui.input.key.KeyEvent) -> Boolean>()
    fun register(handler: (androidx.compose.ui.input.key.KeyEvent) -> Boolean) { handlers += handler }
    fun unregister(handler: (androidx.compose.ui.input.key.KeyEvent) -> Boolean) { handlers -= handler }
    fun handle(event: androidx.compose.ui.input.key.KeyEvent): Boolean = handlers.lastOrNull()?.invoke(event) ?: false
}

@Composable
internal fun DesktopDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    width: Dp,
    content: DesktopMenuScope.() -> Unit
) {
    if (!expanded) return
    val entries = DesktopMenuScope().apply(content).entries
    val currentEntries by rememberUpdatedState(entries)
    val currentDismiss by rememberUpdatedState(onDismissRequest)
    val selectedIndex = entries.indexOfFirst { it.selected && it.enabled }
    var highlighted by remember { mutableIntStateOf(if (selectedIndex >= 0) selectedIndex else entries.indexOfFirst { it.enabled }) }
    // Open already scrolled to the current value, with a little context above it.
    val scrollState = rememberScrollState()
    val rowHeightPx = with(LocalDensity.current) { DesktopDimensions.FieldHeight.roundToPx() }
    fun move(step: Int) {
        val list = currentEntries
        if (list.none { it.enabled }) return
        var next = if (highlighted < 0) (if (step > 0) -1 else 0) else highlighted
        repeat(list.size) {
            next = (next + step + list.size) % list.size
            if (list[next].enabled) { highlighted = next; return }
        }
    }
    DisposableEffect(Unit) {
        val handler: (androidx.compose.ui.input.key.KeyEvent) -> Boolean = handler@{ event ->
            val ours = event.key in setOf(Key.Escape, Key.DirectionUp, Key.DirectionDown, Key.Enter, Key.NumPadEnter)
            if (!ours) return@handler false
            if (event.type != KeyEventType.KeyDown) return@handler true
            when (event.key) {
                Key.Escape -> currentDismiss()
                Key.DirectionDown -> move(1)
                Key.DirectionUp -> move(-1)
                else -> currentEntries.getOrNull(highlighted)?.takeIf { it.enabled }?.onClick?.invoke()
            }
            true
        }
        DropdownKeys.register(handler)
        onDispose { DropdownKeys.unregister(handler) }
    }
    LaunchedEffect(highlighted) {
        if (highlighted >= 0) scrollState.animateScrollTo(((highlighted - 2) * rowHeightPx).coerceAtLeast(0))
    }
    val colors = DesktopTheme.colorScheme
    androidx.compose.material3.DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = Modifier.width(width).heightIn(max = 320.dp),
        scrollState = scrollState,
        properties = PopupProperties(focusable = false)
    ) {
        entries.forEachIndexed { index, entry ->
            androidx.compose.material3.DropdownMenuItem(
                text = { ProvideTextStyle(TextStyle(fontSize = 14.sp)) { entry.text() } }, onClick = entry.onClick, enabled = entry.enabled,
                modifier = Modifier.height(DesktopDimensions.FieldHeight).background(when {
                    index == highlighted -> colors.primary.copy(alpha = 0.24f)
                    entry.selected -> colors.primary.copy(alpha = 0.10f)
                    else -> Color.Transparent
                }), contentPadding = PaddingValues(horizontal = 10.dp)
            )
        }
    }
}

internal fun dangerMenuItemColor(): java.awt.Color =
    if (com.formdev.flatlaf.FlatLaf.isLafDark()) java.awt.Color(0xff, 0xb3, 0xbd) else java.awt.Color(0xcf, 0x22, 0x2e)

internal class DesktopContextMenuScope(private val menu: JPopupMenu) {
    fun item(label: String, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
        menu.add(JMenuItem(label).apply {
            isEnabled = enabled
            if (danger) foreground = dangerMenuItemColor()
            addActionListener { onClick() }
        })
    }

    fun submenu(label: String, enabled: Boolean = true, content: DesktopContextMenuScope.() -> Unit) {
        menu.add(JMenu(label).apply {
            isEnabled = enabled
            DesktopContextMenuScope(popupMenu).content()
        })
    }

    fun separator() = menu.addSeparator()
}

@Composable
internal fun DesktopContextMenu(expanded: Boolean, onDismissRequest: () -> Unit, content: DesktopContextMenuScope.() -> Unit) {
    val currentContent by rememberUpdatedState(content)
    val currentDismiss by rememberUpdatedState(onDismissRequest)
    DisposableEffect(expanded) {
        if (!expanded) return@DisposableEffect onDispose {}

        val popup = JPopupMenu().apply {
            DesktopContextMenuScope(this).currentContent()
            useHeavyweightPopups()
        }
        var disposed = false
        var dismissed = false
        fun dismiss() {
            if (!dismissed) {
                dismissed = true
                currentDismiss()
            }
        }
        popup.addPopupMenuListener(object : PopupMenuListener {
            override fun popupMenuWillBecomeVisible(event: PopupMenuEvent) = Unit
            override fun popupMenuWillBecomeInvisible(event: PopupMenuEvent) = dismiss()
            override fun popupMenuCanceled(event: PopupMenuEvent) = dismiss()
        })
        SwingUtilities.invokeLater {
            val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
            val location = owner?.let(Automation::takeMenuLocation)
                ?: MouseInfo.getPointerInfo()?.location?.also { if (owner != null) SwingUtilities.convertPointFromScreen(it, owner) }
            if (disposed || owner == null || location == null) {
                dismiss()
            } else {
                popup.show(owner, location.x, location.y)
            }
        }
        onDispose {
            disposed = true
            popup.isVisible = false
        }
    }
}

@Composable
internal fun DesktopSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    color: androidx.compose.ui.graphics.Color = DesktopTheme.colorScheme.background,
    border: BorderStroke? = null,
    shadowElevation: Dp = 0.dp,
    content: @Composable () -> Unit
) {
    androidx.compose.material3.Surface(modifier = modifier, shape = shape, color = color, border = border, shadowElevation = shadowElevation, content = content)
}

@Composable
internal fun DesktopHorizontalDivider(modifier: Modifier = Modifier, color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified) {
    androidx.compose.material3.HorizontalDivider(modifier, color = color.takeIf { it != Color.Unspecified } ?: DesktopTheme.colorScheme.outlineVariant)
}

@Composable
internal fun DesktopVerticalDivider(modifier: Modifier = Modifier, color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified) {
    androidx.compose.material3.VerticalDivider(modifier, color = color.takeIf { it != Color.Unspecified } ?: DesktopTheme.colorScheme.outlineVariant)
}

/** A dialog's save action, run when Enter is pressed in one of its single-line text fields. */
internal val LocalDialogSubmit = staticCompositionLocalOf<(() -> Unit)?> { null }

@Composable
internal fun DesktopOutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle().copy(fontSize = 14.sp),
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    singleLine: Boolean = false,
    minLines: Int = 1,
    isError: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    selectAllRequest: Int = 0,
    onComposingChange: ((Boolean) -> Unit)? = null,
    fieldModifier: Modifier = Modifier,
    // Starts with the whole text selected, so naming prompts can be overtyped straight away.
    selectAllInitially: Boolean = false,
) {
    var fieldValue by remember { mutableStateOf(TextFieldValue(value, if (selectAllInitially) TextRange(0, value.length) else TextRange(value.length))) }
    // Adopted during composition: an effect would compare against the value captured when it launched, and a keystroke typed
    // before it ran made it reset the field to the previous text.
    if (fieldValue.text != value) fieldValue = TextFieldValue(value, TextRange(value.length))
    val initialSelectAllRequest = remember { selectAllRequest }
    LaunchedEffect(selectAllRequest) {
        if (selectAllRequest != initialSelectAllRequest) fieldValue = fieldValue.copy(selection = TextRange(0, fieldValue.text.length))
    }
    val submit = LocalDialogSubmit.current.takeIf { singleLine && keyboardActions === KeyboardActions.Default }
    val interaction = remember { MutableInteractionSource() }
    val colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        label?.invoke()
        BasicTextField(
            value = fieldValue,
            onValueChange = { fieldValue = it; onComposingChange?.invoke(it.composition != null); onValueChange(it.text) },
            modifier = fieldModifier.fillMaxWidth().then(if (singleLine) Modifier.height(DesktopDimensions.FieldHeight) else Modifier.heightIn(min = 72.dp)),
            enabled = enabled,
            readOnly = readOnly,
            textStyle = textStyle.copy(color = if (enabled) DesktopTheme.colorScheme.onSurface else DesktopTheme.colorScheme.onSurfaceVariant),
            cursorBrush = SolidColor(DesktopTheme.colorScheme.primary),
            visualTransformation = visualTransformation,
            keyboardOptions = if (submit != null) keyboardOptions.copy(imeAction = ImeAction.Done) else keyboardOptions,
            keyboardActions = if (submit != null) KeyboardActions(onDone = { submit() }) else keyboardActions,
            singleLine = singleLine,
            maxLines = if (singleLine) 1 else if (minLines > 1) minLines.coerceAtLeast(3) else Int.MAX_VALUE,
            interactionSource = interaction,
            decorationBox = { innerTextField ->
                androidx.compose.material3.OutlinedTextFieldDefaults.DecorationBox(
                    value = fieldValue.text,
                    innerTextField = innerTextField,
                    enabled = enabled,
                    singleLine = singleLine,
                    visualTransformation = visualTransformation,
                    interactionSource = interaction,
                    isError = isError,
                    label = null,
                    placeholder = placeholder,
                    leadingIcon = leadingIcon,
                    trailingIcon = trailingIcon,
                    supportingText = null,
                    colors = colors,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                )
            }
        )
        supportingText?.invoke()
    }
}

@Composable
internal fun DesktopSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    fieldModifier: Modifier = Modifier,
    selectAllRequest: Int = 0
) {
    var focused by remember { mutableStateOf(false) }
    val clear by rememberUpdatedState { onValueChange("") }
    DisposableEffect(focused) {
        if (!focused) return@DisposableEffect onDispose {}
        val handler: (androidx.compose.ui.input.key.KeyEvent) -> Boolean = { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) { clear(); true } else false
        }
        SearchKeys.register(handler)
        onDispose { SearchKeys.unregister(handler) }
    }
    DesktopOutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        label = label,
        placeholder = placeholder,
        leadingIcon = if (leadingIcon != null) ({
            Box(Modifier.padding(start = 8.dp, end = 4.dp)) { leadingIcon() }
        }) else null,
        trailingIcon = if (value.isBlank()) null else ({
            IconButton(onClick = { onValueChange("") }, enabled = enabled, modifier = Modifier.size(DesktopDimensions.FieldIconSize)) {
                Icon(phosphorIcon("x"), "Clear search", Modifier.size(DesktopDimensions.FieldIconSize))
            }
        }),
        fieldModifier = fieldModifier
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) { onValueChange(""); true } else false
            }
            .onFocusChanged { focused = it.isFocused },
        singleLine = true,
        selectAllRequest = selectAllRequest
    )
}

@Composable
internal fun DesktopSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true) =
    androidx.compose.material3.Switch(
        checked = checked, onCheckedChange = onCheckedChange, enabled = enabled, modifier = Modifier.scale(0.75f),
        colors = androidx.compose.material3.SwitchDefaults.colors(checkedThumbColor = DesktopTheme.colorScheme.onPrimary, checkedTrackColor = DesktopTheme.colorScheme.primary)
    )

@Composable
internal fun DesktopCheckbox(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    androidx.compose.material3.Checkbox(
        checked = checked, onCheckedChange = onCheckedChange, enabled = enabled, modifier = Modifier.scale(0.85f),
        colors = CheckboxDefaults.colors(checkedColor = DesktopTheme.colorScheme.primary, uncheckedColor = DesktopTheme.colorScheme.outline)
    )
}

@Composable
internal fun DesktopRadioButton(selected: Boolean, onClick: () -> Unit) {
    androidx.compose.material3.RadioButton(selected = selected, onClick = onClick, colors = RadioButtonDefaults.colors(selectedColor = DesktopTheme.colorScheme.primary, unselectedColor = DesktopTheme.colorScheme.outline))
}

private val ButtonShape = RoundedCornerShape(4.dp)
private val ButtonPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)

/** Filled primary button. */
@Composable
internal fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val colors = DesktopTheme.colorScheme
    androidx.compose.material3.Button(onClick = onClick, modifier = modifier.height(DesktopDimensions.CompactControlHeight), enabled = enabled, shape = ButtonShape, contentPadding = ButtonPadding,
        colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary, disabledContainerColor = colors.outlineVariant, disabledContentColor = colors.onSurfaceVariant), content = content)
}

/** Outlined secondary button. */
@Composable
internal fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val colors = DesktopTheme.colorScheme
    androidx.compose.material3.OutlinedButton(onClick = onClick, modifier = modifier.height(DesktopDimensions.CompactControlHeight), enabled = enabled, shape = ButtonShape, contentPadding = ButtonPadding,
        border = BorderStroke(1.dp, if (enabled) colors.outline else colors.outlineVariant),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSurface, disabledContentColor = colors.onSurfaceVariant), content = content)
}

/** The app's secondary action button (an outlined button; the name is kept from the call sites). */
@Composable
internal fun TextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    OutlinedButton(onClick, modifier, enabled, content)

/** Icon button; [focusable] = false keeps keyboard focus where it is (for toolbar buttons next to a terminal). */
@Composable
internal fun IconButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, focusable: Boolean = true, shape: Shape = RoundedCornerShape(50), content: @Composable () -> Unit) =
    androidx.compose.material3.IconButton(onClick = onClick, modifier = if (focusable) modifier else modifier.focusProperties { canFocus = false }, enabled = enabled, shape = shape, content = content)

@Composable
internal fun DesktopDropdownArrow(modifier: Modifier = Modifier) =
    Icon(phosphorIcon("caret-down"), null, modifier.size(DesktopDimensions.FieldIconSize), tint = DesktopTheme.colorScheme.onSurface)

/** The arrow button of an editable dropdown; the same size as a plain arrow so the field keeps its height. */
@Composable
internal fun DesktopDropdownArrowButton(onClick: () -> Unit, enabled: Boolean = true) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(DesktopDimensions.FieldIconSize)) {
        DesktopDropdownArrow()
    }
}

/** A read-only field that opens a dropdown when its field surface is clicked. */
@Composable
internal fun DesktopDropdownTrigger(
    displayText: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: (@Composable () -> Unit)? = null,
    placeholder: String = ""
) {
    Box(modifier) {
        DesktopOutlinedTextField(
            value = displayText,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            label = label,
            placeholder = placeholder.takeIf(String::isNotBlank)?.let { text -> { Text(text) } },
            trailingIcon = { DesktopDropdownArrow() },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        Box(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().height(DesktopDimensions.FieldHeight)
                .clickable(remember { MutableInteractionSource() }, null, enabled = enabled, onClick = onClick)
        )
    }
}
