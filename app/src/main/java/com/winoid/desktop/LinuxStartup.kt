package com.winoid.desktop

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.progressSemantics
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

internal val terminalAccent = Color(0xFF67E4C2)
internal val displayAccent = Color(0xFF91BCFF)
internal val linuxSurface = Color(0xFF0B1220)
internal val LocalLinuxEnglish = staticCompositionLocalOf { false }

@Composable
internal fun linuxText(zh: String, en: String) = if (LocalLinuxEnglish.current) en else zh

@Composable
internal fun linuxMotion() = !DesktopAppearanceState.reduceMotion && android.animation.ValueAnimator.areAnimatorsEnabled()

internal data class LinuxSteps(val labels: List<String>, val current: Int)

/** Only the foreground animates. The renderer and PTY retain their measured bounds. */
@Composable
internal fun LinuxStartup(
    title: String,
    detail: String,
    x11: Boolean = false,
    busy: Boolean = false,
    progress: Float? = null,
    failed: Boolean = false,
    steps: LinuxSteps? = null,
    actions: @Composable ColumnScope.() -> Unit = {}
) {
    val accent = if (failed) Color(0xFFFFAD96) else if (x11) displayAccent else terminalAccent
    val motion = linuxMotion()
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val reveal by animateFloatAsState(if (entered || !motion) 1f else 0f, tween(if (motion) 230 else 0), label = "startup")
    val tint = if (x11) Color(0xFF1C345C) else Color(0xFF13343F)
    val panel = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(tint, linuxSurface)))
            .verticalScroll(rememberScrollState()).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
    ) {
        Column(
            Modifier.widthIn(max = 460.dp).fillMaxWidth().graphicsLayer {
                alpha = reveal
                translationY = (1f - reveal) * 8.dp.toPx()
            }.background(Color(0xD90C1524), panel).border(1.dp, accent.copy(.20f), panel)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val tile = RoundedCornerShape(16.dp)
            Box(Modifier.size(56.dp).background(accent.copy(.10f), tile).border(1.dp, accent.copy(.25f), tile),
                contentAlignment = Alignment.Center) {
                Icon(if (x11) Icons.Outlined.DesktopWindows else Icons.Outlined.Terminal,
                    contentDescription = null, modifier = Modifier.size(30.dp), tint = accent)
            }
            Text(title, modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, color = if (failed) accent else Color.White, fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Text(detail, color = Color(0xFFC0D2E6), fontSize = 13.sp, lineHeight = 19.sp, textAlign = TextAlign.Center)
            if (steps != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    steps.labels.forEachIndexed { index, label ->
                        val current = index == steps.current
                        val color by animateColorAsState(when {
                            index < steps.current -> accent.copy(.8f)
                            current -> accent
                            else -> Color(0xFF9BAEC8)
                        }, tween(if (motion) 200 else 0), label = "step color")
                        val shape = RoundedCornerShape(6.dp)
                        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { selected = current }
                            .background(color.copy(if (current) .16f else .055f), shape)
                            .border(1.dp, if (current) accent.copy(.38f) else Color.Transparent, shape)
                            .padding(horizontal = 4.dp, vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (index < steps.current) "✓" else (index + 1).toString().padStart(2, '0'), color = color, fontSize = 10.sp)
                            Text(label, color = color, fontSize = 11.sp, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
            val bar = Modifier.height(5.dp)
            if (progress != null) {
                val value = progress.coerceIn(0f, 1f)
                val animated by animateFloatAsState(value, tween(if (motion) 200 else 0), label = "installation")
                Row(Modifier.fillMaxWidth(.82f), verticalAlignment = Alignment.CenterVertically) {
                    LinearProgressIndicator(progress = { animated }, modifier = bar.weight(1f), color = accent, trackColor = Color(0x28FFFFFF))
                    Text("${(value * 100).roundToInt()}%", Modifier.widthIn(min = 44.dp), color = accent, fontSize = 12.sp, textAlign = TextAlign.End)
                }
            } else if (busy) {
                if (motion) LinearProgressIndicator(modifier = bar.fillMaxWidth(.72f), color = accent, trackColor = Color(0x28FFFFFF))
                else Box(bar.fillMaxWidth(.72f).progressSemantics().background(accent.copy(.28f), RoundedCornerShape(3.dp)))
            }
            actions()
        }
    }
}
