package app.annex.wear

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.wear.compose.material.Text
import kotlin.math.abs
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal val Lime = Color(0xFFC1FA68)
internal val Mint = Color(0xFF63E6C0)
internal val Sky = Color(0xFF8ACEFF)
internal val Coral = Color(0xFFFF8C95)
internal val Violet = Color(0xFFC2ACFF)
internal val Amber = Color(0xFFFFC77A)
internal val White = Color(0xFFF6F9F8)
internal val Muted = Color(0xFFAFB8BC)
internal val Ink = Color(0xFF0B0F10)
internal val Surface = Color(0xFF191E20)

// Shared 24-unit paths keep the glyphs consistent on circular buttons and lists.
internal enum class Symbol(val data: String, val solid: Boolean = false) {
    Back("M14.5 5 L7.5 12 L14.5 19"),
    Next("M9 6 L15 12 L9 18"),
    Grid("M4 4H9V9H4Z M15 4H20V9H15Z M4 15H9V20H4Z M15 15H20V20H15Z",true),
    Bell("M4 17 Q3 17 4 15 Q6 13 6 9 C6 1 18 1 18 9 Q18 13 20 15 Q21 17 20 17 Z M10 20 Q12 22 14 20"),
    Music("M9 17 V5 L20 3 V15 M9 9 L20 7 M9 17 C9 21 2 22 2 18 C2 14 9 13 9 17 Z M20 15 C20 19 13 20 13 16 C13 12 20 11 20 15 Z"),
    Heart("M12 21 C10 19 2 14 2 8 C2 2 9 1 12 6 C15 1 22 2 22 8 C22 14 14 19 12 21 Z", true),
    Run("M15 3.5A1.2 1.2 0 1 0 15 3.6 M5 10 L8 7 L13 7 L17 11 L21 11 M13 7 L10 13 L15 16 L15 21 M10 13 L7 18 L3 18"),
    Settings("M3 7H7 M13 7H21 M3 17H12 M18 17H21 M7 7A3 3 0 1 0 13 7A3 3 0 1 0 7 7 M12 17A3 3 0 1 0 18 17A3 3 0 1 0 12 17"),
    Pulse("M2 12H7L10 4L14 20L17 12H22"),
    Phone("M8 2H16Q19 2 19 5V19Q19 22 16 22H8Q5 22 5 19V5Q5 2 8 2Z M11 18H13"),
    Link("M8 6L16 18L12 22V2L16 6L8 14L5 17 M5 3L8 6"),
    Scan("M3 8V3H8 M16 3H21V8 M21 16V21H16 M8 21H3V16 M8 8H10V10H8Z M14 8H16V10H14Z M8 14H10V16H8Z M14 14L16 16"),
    Play("M6 4Q6 2 8 3L21 11Q23 12 21 13L8 21Q6 22 6 20Z",true),
    Pause("M5 4H10V20H5Z M14 4H19V20H14Z",true),
    Skip("M4 5L16 12L4 19Z M16 5H19V19H16Z",true),
    Prev("M20 5L8 12L20 19Z M5 5H8V19H5Z",true),
    Plus("M5 12H19M12 5V19"), Minus("M5 12H19"),
    Sound("M3 9H7L12 4V20L7 15H3Z M16 9Q19 12 16 15 M19 6Q25 12 19 18"),
    Check("M4 12L9 17L20 6"), Close("M6 6L18 18 M18 6L6 18"),
    Shield("M12 2L20 5V11Q20 18 12 22Q4 18 4 11V5Z M8.5 11.5L11 14L16 9"),
    Clock("M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12 M12 7V12L16 14"),
    Pin("M12 22Q4 14 4 10A8 8 0 1 1 20 10Q20 14 12 22Z M15 10A3 3 0 1 1 9 10A3 3 0 1 1 15 10"),
    Sync("M3 10A9 9 0 0 1 19 6L21 8 M21 3V8H16 M21 14A9 9 0 0 1 5 18L3 16 M3 21V16H8"),
    Storage("M4 4H20V11H4Z M4 13H20V20H4Z M8 7.5H8.2 M8 16.5H8.2"),
    Info("M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12 M12 11V16 M12 7.5V7.6"),
    Stop("M5 5H19V19H5Z",true)
}

@Composable internal fun Glyph(symbol: Symbol, color: Color, size: Dp = 21.dp) {
    val path = remember(symbol) { PathParser().parsePathString(symbol.data).toPath() }
    Canvas(Modifier.size(size)) {
        scale(this.size.width / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            drawPath(path, color, style = if (symbol.solid) Fill else Stroke(2.1f,cap=StrokeCap.Round,join=StrokeJoin.Round))
        }
    }
}

// Keep bezel motion off the composition state path. One frame loop handles a
// burst of detents, including a reversal before the previous turn settles.
private class BezelMotion {
    val easing = BezelEasing()
    var job: Job? = null
}

@Composable internal fun Modifier.rotary(scroll: ScrollableState): Modifier {
    val focus = remember { FocusRequester() }
    val density = LocalDensity.current.density
    val motion = remember(scroll, density) { BezelMotion() }
    val scope = rememberCoroutineScope()
    DisposableEffect(motion) { onDispose { motion.job?.cancel() } }
    LaunchedEffect(focus) { focus.requestFocus() }
    return onRotaryScrollEvent { event ->
        val delta = event.verticalScrollPixels
        if (delta == 0f) return@onRotaryScrollEvent false
        motion.easing.turn(delta / density)
        if (motion.job?.isActive != true) {
            motion.job = scope.launch {
                try {
                    // Default priority lets a finger drag interrupt the animation.
                    scroll.scroll {
                        var lastFrame = 0L
                        while (motion.easing.moving) {
                            val now = withFrameNanos { it }
                            val elapsed = if (lastFrame == 0L) 16f else (now - lastFrame) / 1_000_000f
                            lastFrame = now
                            val step = motion.easing.advance(elapsed) * density
                            if (abs(scrollBy(step) - step) > 0.5f) break
                        }
                    }
                } finally {
                    motion.easing.stop()
                }
            }
        }
        true
    }.focusRequester(focus).focusable()
}

@Composable internal fun Heading(title: String, back: () -> Unit) {
    Row(Modifier.clip(CircleShape).clickable(role = Role.Button, onClickLabel = "Go back", onClick = back)
        .heightIn(min=46.dp).padding(horizontal=6.dp), verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.Center) {
        Glyph(Symbol.Back, Lime, 19.dp)
        Spacer(Modifier.width(3.dp))
        Text(title, fontSize=17.sp, fontWeight=FontWeight.SemiBold, color=White, textAlign=TextAlign.Center)
        Spacer(Modifier.width(8.dp))
    }
}

@Composable internal fun Caption(label: String, tint: Color = Muted) {
    Text(label, fontSize=12.sp, lineHeight=16.sp, color=tint, textAlign=TextAlign.Center,
        modifier=Modifier.fillMaxWidth().padding(horizontal=5.dp,vertical=2.dp))
}

@Composable internal fun Section(label: String) {
    Text(label, fontSize=12.sp, fontWeight=FontWeight.SemiBold, color=Lime,
        modifier=Modifier.padding(top=6.dp,bottom=2.dp), textAlign=TextAlign.Center)
}

@Composable internal fun Action(
    label: String, icon: Symbol? = null, tint: Color = Lime, detail: String? = null,
    link: Boolean = false, selected: Boolean? = null, primary: Boolean = false, action: () -> Unit
) {
    val fg = if (primary) Ink else tint
    val shape = RoundedCornerShape(25.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(if (primary) tint else Surface)
        .then(if (selected != null) Modifier.semantics { stateDescription = if (selected) "On" else "Off" } else Modifier)
        .clickable(role=Role.Button, onClick=action)
        .heightIn(min=49.dp).padding(horizontal=14.dp,vertical=9.dp),
        verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        icon?.let { Glyph(it, fg, 19.dp) }
        Column(Modifier.weight(1f)) {
            Text(label, color=if (primary) Ink else White, fontSize=14.sp, lineHeight=17.sp,
                fontWeight=FontWeight.Medium)
            if (detail != null) Text(detail, color=if (primary) Ink else Muted, fontSize=11.sp,lineHeight=14.sp)
        }
        if (selected != null) {
            Box(Modifier.size(27.dp,16.dp).clip(CircleShape).background(if (selected) tint else Color(0xFF51575C)).padding(3.dp),
                contentAlignment=if (selected) Alignment.CenterEnd else Alignment.CenterStart) {
                Box(Modifier.size(10.dp).background(if (selected) Ink else White,CircleShape))
            }
        } else if (link) Glyph(Symbol.Next,Muted,15.dp)
    }
}

@Composable internal fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Surface,RoundedCornerShape(22.dp)).padding(14.dp),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(4.dp),content=content)
}
