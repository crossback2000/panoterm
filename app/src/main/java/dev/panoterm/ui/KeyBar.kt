package dev.panoterm.ui

import dev.panoterm.str
import dev.panoterm.R
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

sealed interface BarKey {
    val id: String
    val label: String

    /** Text. A single printable character honours sticky Ctrl/Alt. */
    data class Text(override val id: String, override val label: String, val text: String) : BarKey

    /** Raw control sequence; ignores sticky modifiers. */
    data class Raw(override val id: String, override val label: String, val bytes: String) : BarKey

    /** Special key encoded by KeyEncoder (honours sticky modifiers and cursor mode). */
    data class Code(override val id: String, override val label: String, val keyCode: Int, val shift: Boolean = false, val repeat: Boolean = false) : BarKey

    data class Toggle(override val id: String, override val label: String, val ctrl: Boolean) : BarKey

    /** Cursor pad: drag left/right (or up/down) to send arrow keys. */
    data class Pad(override val id: String, override val label: String) : BarKey

    /** Opens the command palette. */
    data class Palette(override val id: String, override val label: String) : BarKey
}

/** Every key that can be placed on the bottom row (order here = order in the editor). */
val ALL_KEYS: List<BarKey> get() = listOf(
    BarKey.Code("esc", "Esc", KeyEvent.KEYCODE_ESCAPE),
    BarKey.Code("stab", "⇧Tab", KeyEvent.KEYCODE_TAB, shift = true),
    BarKey.Raw("esc2", "Esc²", "\u001b\u001b"),
    BarKey.Raw("ctrlc", "^C", "\u0003"),
    BarKey.Code("tab", "Tab", KeyEvent.KEYCODE_TAB),
    BarKey.Toggle("ctrl", "Ctrl", ctrl = true),
    BarKey.Toggle("alt", "Alt", ctrl = false),
    BarKey.Pad("pad", "◀ ▶"),
    BarKey.Code("left", "←", KeyEvent.KEYCODE_DPAD_LEFT, repeat = true),
    BarKey.Code("down", "↓", KeyEvent.KEYCODE_DPAD_DOWN, repeat = true),
    BarKey.Code("up", "↑", KeyEvent.KEYCODE_DPAD_UP, repeat = true),
    BarKey.Code("right", "→", KeyEvent.KEYCODE_DPAD_RIGHT, repeat = true),
    BarKey.Palette("palette", "⚡"),
    BarKey.Text("slash", "/", "/"),
    BarKey.Text("at", "@", "@"),
    BarKey.Text("pipe", "|", "|"),
    BarKey.Text("tilde", "~", "~"),
    BarKey.Text("dash", "-", "-"),
    BarKey.Text("bang", "!", "!"),
    BarKey.Text("hash", "#", "#"),
    BarKey.Code("bs", "⌫", KeyEvent.KEYCODE_DEL, repeat = true),
    BarKey.Code("home", "Home", KeyEvent.KEYCODE_MOVE_HOME),
    BarKey.Code("end", "End", KeyEvent.KEYCODE_MOVE_END),
    BarKey.Raw("ctrlr", "^R", "\u0012"),
    BarKey.Raw("ctrlo", "^O", "\u000f"),
    BarKey.Raw("ctrlx", "^X", "\u0018"),
    BarKey.Raw("ctrld", "^D", "\u0004"),
    BarKey.Raw("nl", str(R.string.key_newline), "\u001b\r"),
)

/** What a key does, shown under its label in the key bar editor (short labels like ⇧Tab are cryptic). */
/** Each key's one-line description (string resource). */
val KEY_HELP_RES: Map<String, Int> = mapOf(
    "esc" to R.string.keyhelp_esc,
    "stab" to R.string.keyhelp_stab,
    "esc2" to R.string.keyhelp_esc2,
    "ctrlc" to R.string.keyhelp_ctrlc,
    "tab" to R.string.keyhelp_tab,
    "ctrl" to R.string.keyhelp_ctrl,
    "alt" to R.string.keyhelp_alt,
    "pad" to R.string.keyhelp_pad,
    "palette" to R.string.keyhelp_palette,
    "bs" to R.string.keyhelp_bs,
    "home" to R.string.keyhelp_home,
    "end" to R.string.keyhelp_end,
    "ctrlr" to R.string.keyhelp_ctrlr,
    "ctrlo" to R.string.keyhelp_ctrlo,
    "ctrlx" to R.string.keyhelp_ctrlx,
    "ctrld" to R.string.keyhelp_ctrld,
    "nl" to R.string.keyhelp_nl,
    "left" to R.string.keyhelp_left,
    "right" to R.string.keyhelp_right,
    "up" to R.string.keyhelp_up,
    "down" to R.string.keyhelp_down,
    "slash" to R.string.keyhelp_slash,
    "at" to R.string.keyhelp_at,
    "pipe" to R.string.keyhelp_pipe,
    "tilde" to R.string.keyhelp_tilde,
    "dash" to R.string.keyhelp_dash,
    "bang" to R.string.keyhelp_bang,
    "hash" to R.string.keyhelp_hash,
)

/** Groups for the key row editor's hidden keys (a key in none of them falls under "control"). */
val KEY_GROUPS: List<Pair<Int, List<String>>> = listOf(
    R.string.keygroup_claude to listOf("stab", "esc2", "ctrlx", "ctrlo", "nl"),
    R.string.keygroup_control to listOf("esc", "tab", "ctrl", "alt", "ctrlc", "ctrlr", "ctrld", "palette"),
    R.string.keygroup_move to listOf("pad", "left", "right", "up", "down", "home", "end", "bs"),
    R.string.keygroup_symbols to listOf("slash", "at", "pipe", "tilde", "dash", "bang", "hash"),
)

val DEFAULT_KEY_IDS = listOf(
    "tab", "esc", "pad", "left", "down", "up", "right", "palette", "slash", "bs",
)

/**
 * Autocomplete bubbles shown right above the key row. Tapping one types the rest of
 * the word. Uses raw pointer input (like the keys) so the soft keyboard stays open.
 */
@Composable
fun SuggestionBar(items: List<dev.panoterm.term.Suggestion>, onPick: (dev.panoterm.term.Suggestion) -> Unit) {
    val fire by rememberUpdatedState(onPick)
    val view = LocalView.current
    Row(
        Modifier.fillMaxWidth().background(pano.bg).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEach { s ->
            var pressed by remember(s) { mutableStateOf(false) }
            Box(
                Modifier
                    .padding(horizontal = 3.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (pressed) pano.accent else pano.raised)
                    .pointerInput(s) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            pressed = true
                            val up = waitForUpOrCancellation()
                            pressed = false
                            if (up != null) {
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                fire(s)
                            }
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.label, color = if (pressed) pano.raised else pano.chipFg, fontSize = 15.sp, maxLines = 1)
                    if (s.hint.isNotEmpty()) {
                        Text("  " + s.hint, color = if (pressed) pano.raised else pano.accent, fontSize = 12.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

fun keysFor(ids: List<String>): List<BarKey> {
    val byId = ALL_KEYS.associateBy { it.id }
    // distinct: a saved row could hold the same key twice (it showed Tab twice).
    return (ids.ifEmpty { DEFAULT_KEY_IDS }).distinct().mapNotNull { byId[it] }
}

/** tmux row (top, optional). Assumes the default prefix Ctrl+B. */
val TmuxKeys: List<BarKey> get() = listOf(
    BarKey.Raw("t_pre", "^B", "\u0002"),
    BarKey.Raw("t_new", str(R.string.tmuxkey_new), "\u0002c"),
    BarKey.Raw("t_next", str(R.string.tmuxkey_next), "\u0002n"),
    BarKey.Raw("t_prev", str(R.string.tmuxkey_prev), "\u0002p"),
    BarKey.Raw("t_zoom", str(R.string.tmuxkey_zoom), "\u0002z"),
    BarKey.Raw("t_copy", str(R.string.tmuxkey_copy), "\u0002["),
    BarKey.Raw("t_det", str(R.string.tmuxkey_det), "\u0002d"),
    BarKey.Code("t_pgup", "PgUp", KeyEvent.KEYCODE_PAGE_UP, repeat = true),
    BarKey.Code("t_pgdn", "PgDn", KeyEvent.KEYCODE_PAGE_DOWN, repeat = true),
    BarKey.Text("t_q", "q", "q"),
)

val EnterKey = BarKey.Raw("enter", "⏎ Enter", "\r")

/** What a key press means for the terminal. Pad drags arrive as Code keys. */
@Composable
fun KeyBar(
    keys: List<BarKey>,
    showTmux: Boolean,
    ctrlOn: Boolean,
    altOn: Boolean,
    onKey: (BarKey) -> Unit,
) {
    Column(Modifier.fillMaxWidth().background(pano.bar).padding(horizontal = 3.dp, vertical = 3.dp)) {
        if (showTmux) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                TmuxKeys.forEach { KeyCap(it, active = false, onKey = onKey) }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                keys.forEach { k ->
                    val active = k is BarKey.Toggle && (if (k.ctrl) ctrlOn else altOn)
                    if (k is BarKey.Pad) CursorPad(k, onKey) else KeyCap(k, active = active, onKey = onKey)
                }
            }
            KeyCap(EnterKey, active = false, wide = true, accent = true, onKey = onKey)
        }
    }
}

private val ARROW_LEFT = BarKey.Code("left", "←", KeyEvent.KEYCODE_DPAD_LEFT)
private val ARROW_RIGHT = BarKey.Code("right", "→", KeyEvent.KEYCODE_DPAD_RIGHT)
private val ARROW_UP = BarKey.Code("up", "↑", KeyEvent.KEYCODE_DPAD_UP)
private val ARROW_DOWN = BarKey.Code("down", "↓", KeyEvent.KEYCODE_DPAD_DOWN)

/** Drag on this key to move the cursor: every ~18dp of travel sends one arrow key. */
@Composable
private fun CursorPad(k: BarKey, onKey: (BarKey) -> Unit) {
    val view = LocalView.current
    val fire by rememberUpdatedState(onKey)
    var pressed by remember { mutableStateOf(false) }
    Box(
        Modifier
            .padding(horizontal = 2.dp, vertical = 2.dp)
            .height(42.dp)
            .widthIn(min = 72.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (pressed) pano.keyPressed else pano.key)
            .pointerInput(Unit) {
                val step = 18.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    var accX = 0f
                    var accY = 0f
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        val d = ch.positionChange()
                        ch.consume() // keep the row from scrolling while using the pad
                        accX += d.x; accY += d.y
                        while (abs(accX) >= step) {
                            fire(if (accX > 0) ARROW_RIGHT else ARROW_LEFT)
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            accX -= if (accX > 0) step else -step
                        }
                        while (abs(accY) >= step * 1.5f) {
                            fire(if (accY > 0) ARROW_DOWN else ARROW_UP)
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            accY -= if (accY > 0) step * 1.5f else -step * 1.5f
                        }
                    }
                    pressed = false
                }
            }
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        // Left/right chevrons: drag sideways (or up/down) to move the cursor.
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = k.label,
                tint = pano.accent, modifier = Modifier.size(20.dp),
            )
            androidx.compose.material3.Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null,
                tint = pano.accent, modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * Key cap using raw pointer input (not clickable) so tapping never steals focus
 * from the terminal input view — the soft keyboard stays open.
 * Fires on release; repeat keys auto-repeat while held. Scrolling the row cancels.
 */
@Composable
fun KeyCap(k: BarKey, active: Boolean, wide: Boolean = false, accent: Boolean = false, onKey: (BarKey) -> Unit) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val fire by rememberUpdatedState(onKey)
    var pressed by remember { mutableStateOf(false) }
    val repeat = (k as? BarKey.Code)?.repeat == true

    val bg = when {
        pressed -> pano.keyPressed
        active -> pano.primarySoft
        accent -> pano.primary
        else -> pano.key
    }
    val fg = when {
        pressed -> pano.fg
        active -> pano.onPrimarySoft
        accent -> pano.onPrimary
        else -> pano.fg
    }
    // Pressed keys sink a little and spring back (felt with the tap haptic).
    val scale by androidx.compose.animation.core.animateFloatAsState(
        if (pressed) 0.92f else 1f,
        androidx.compose.animation.core.spring(dampingRatio = 0.55f, stiffness = 900f), label = "press",
    )
    Box(
        Modifier
            .padding(horizontal = 2.dp, vertical = 2.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .height(42.dp)
            .widthIn(min = if (wide) 84.dp else 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .then(if (active && !pressed) Modifier.border(1.dp, pano.accent, RoundedCornerShape(10.dp)) else Modifier)
            .pointerInput(k) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    var fired = false
                    var job: Job? = null
                    if (repeat) {
                        job = scope.launch {
                            delay(350)
                            while (true) {
                                fired = true
                                fire(k)
                                delay(45)
                            }
                        }
                    }
                    val up = waitForUpOrCancellation()
                    job?.cancel()
                    pressed = false
                    if (up != null && !fired) fire(k)
                }
            }
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        // The palette key is the same bolt icon as the top bar's palette action.
        if (k is BarKey.Palette) {
            androidx.compose.material3.Icon(
                Icons.Rounded.Bolt, contentDescription = androidx.compose.ui.res.stringResource(R.string.keyhelp_palette),
                tint = if (pressed) pano.fg else pano.accent, modifier = Modifier.size(20.dp),
            )
            return@Box
        }
        Text(
            k.label,
            color = fg,
            fontSize = if (wide) 16.sp else 15.sp,
            fontWeight = if (wide || active) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}
