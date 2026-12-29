package com.linbox.core.input.gamepad

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.border
import androidx.compose.ui.draw.rotate
import com.winoid.desktop.DesktopAppearanceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linbox.LinBoxApp
import com.linbox.core.input.TrackpadRouter
import com.linbox.core.input.DesktopInputHitRegions
import com.linbox.core.input.VirtualKeyboardController
import com.linbox.core.input.desktopInputHitRegion
import com.linbox.core.input.boundsInWindowCompat
import com.linbox.core.theme.KeepBaseDensity
import com.winoid.desktop.apps.x11.X11WindowController
import com.winoid.desktop.apps.x11.X11SettingsBridge
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import kotlin.math.roundToInt

private class BallPalette(val modern: Boolean, val dark: Boolean) {
    val panel = when { dark -> Color(0xFF202235); modern -> Color(0xFFF0F3FF); else -> Color(0xFFECE9D8) }
    val text = if (dark) Color(0xFFF3F5FF) else Color(0xFF172742)
    val accent = when { dark -> Color(0xFFA7C6FF); modern -> Color(0xFF4356C4); else -> Color(0xFF125ACA) }
    val edge = if (modern) text.copy(alpha = 0.15f) else Color(0xFF1352B7)
    val shape = RoundedCornerShape(if (modern) 20.dp else 9.dp)
    val tile = RoundedCornerShape(if (modern) 13.dp else 5.dp)
    val header = Brush.verticalGradient(when {
        dark -> listOf(Color(0xFF303550), panel)
        modern -> listOf(Color(0xFFDFE6FF), panel)
        else -> listOf(Color(0xFF529AFF), Color(0xFF1066EB), Color(0xFF0545BD))
    })
}

@Composable
private fun ballPalette(): BallPalette {
    val modern = DesktopAppearanceState.modern
    val dark = DesktopAppearanceState.dark
    return remember(modern, dark) { BallPalette(modern, dark) }
}

@Composable
fun GamepadFloatingBall(onPersistConfig: (() -> Unit)? = null) {

    KeepBaseDensity {
        GamepadFloatingBallContent(onPersistConfig)
    }
}

@Composable
private fun GamepadFloatingBallContent(onPersistConfig: (() -> Unit)?) {
    val app = LinBoxApp.get()
    val scope = rememberCoroutineScope()
    // v3.4.7：调用方（LinBoxShell）不传回调时，缺省走标准持久化
    // （与 GamepadOverlay.persistConfig 同源：写 gamepad_config v3）。
    val persistConfig: () -> Unit = onPersistConfig ?: {
        scope.persistGamepadConfig(GamepadController.toJson(), app.settingsStore::setGamepadConfig)
    }
    val profileIo = rememberGamepadProfileIo(persistConfig)

    // v5.0：手柄总开关（球菜单“开启手柄”需感知当前态）
    val gamepadEnabled by app.settingsStore.gamepadEnabled.collectAsState(initial = false)
    val mouseControlMode by app.settingsStore.mouseControlMode.collectAsState(initial = "touch")
    val mouseCursorEnabled by app.settingsStore.mouseCursorEnabled.collectAsState(initial = true)
    // v1.1.0（用户需求 2）：屏幕方向设置（竖屏/横屏/自动循环切换）
    val displayOrientation by app.settingsStore.displayOrientation.collectAsState(initial = "portrait")
    // LinBrowser 独立版：应用即浏览器 —— 浏览器组随内容组合常驻
    //（BrowserQuickBus.available 由浏览器内容组合时注册）。
    // LinBox 的 X11 组 / 终端组已随容器栈移除。
    val inBrowser = com.linbox.apps.browser.BrowserQuickBus.available
    val x11State by X11WindowController.state.collectAsState()

    val activation = DesktopAppearanceState.activation
    val palette = ballPalette()
    val still = DesktopAppearanceState.reduceMotion
    var expanded by remember(activation) { mutableStateOf(false) }
    var pressed by remember(activation) { mutableStateOf(false) }
    var measuredMenuSize by remember { mutableStateOf(IntSize.Zero) }
    val ballSize = 42.dp
    val pressScale by animateFloatAsState(if (pressed) 0.89f else 1f,
        animationSpec = tween(if (still) 0 else 110), label = "gpBallPress")
    val turn by animateFloatAsState(if (expanded) 90f else 0f,
        animationSpec = tween(if (still) 0 else 210), label = "gpBallTurn")

    // 退场清理：注销球/菜单命中与直通区（防陈旧矩形吞掉后续正常触摸）
    DisposableEffect(Unit) {
        onDispose {
            TrackpadRouter.registerPassthrough("gpBall", null)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        // The first measure can use Android density before desktop scaling arrives.
        // Keep positions in physical pixels and derive menu dp using one density.
        val screenWpxTotal = constraints.maxWidth.toFloat()
        val screenHpxTotal = constraints.maxHeight.toFloat()
        val viewportWidthDp = with(density) { screenWpxTotal.toDp() }
        val viewportHeightDp = with(density) { screenHpxTotal.toDp() }
        val ballPx = with(density) { ballSize.roundToPx().toFloat() }
        val freeWpx = (screenWpxTotal - ballPx).coerceAtLeast(0f)
        val freeHpx = (screenHpxTotal - ballPx).coerceAtLeast(0f)
        // Use the actual constrained viewport shape, not a fixed dp height:
        // desktop density scaling can make a physical landscape display report
        // >460dp while it is still a short, wide viewport.
        val splitPanels = GamepadFloatingBallLayoutPolicy.shouldSplitPanels(
            viewportWidth = viewportWidthDp.value,
            viewportHeight = viewportHeightDp.value,
            hasBrowserItems = inBrowser
        )
        // Leave each three-column group enough width for circular buttons and
        // short captions; the viewport cap still governs narrow embedded windows.
        val menuWidth = (if (splitPanels) 506.dp else 258.dp).coerceAtMost((viewportWidthDp - 12.dp).coerceAtLeast(1.dp))
        val menuWpx = with(density) { menuWidth.toPx() }

        // Recompute the corner after final layout. Imported profiles never move the ball.
        val margin = with(density) { 9.dp.roundToPx().toFloat() }
        var moved by remember(activation, freeWpx, freeHpx) { mutableStateOf<Offset?>(null) }
        val inset = GamepadFloatingBallLayoutPolicy.cornerInset(freeWpx, freeHpx, margin)
        val corner = Offset(freeWpx - inset.x, inset.y)
        val pos = moved ?: corner

        // ==============================================================
        fun menuOverlapsElements(left: Float, top: Float, w: Float, h: Float): Boolean {
            if (!GamepadController.hasElementHits()) return false
            val right = left + w
            val bottom = top + h
            val pts = arrayOf(
                left to top, right to top, left to bottom, right to bottom,
                (left + right) / 2f to (top + bottom) / 2f
            )
            return pts.any { (x, y) -> GamepadController.isOverPadElement(x, y) }
        }

        // Chip spacing may tighten on very short viewports; panel splitting is
        // determined independently from the actual width/height ratio above.
        val menuCompact = viewportHeightDp < 460.dp
        val menuPad = with(density) { 10.dp.toPx() }

        // The panel may contain many browser shortcuts. Its measured height is
        // authoritative; use the viewport cap only for the first frame before
        // onGloballyPositioned reports the real size.
        val menuMaxH = with(density) { (viewportHeightDp - 68.dp).toPx() }.coerceAtLeast(0f)
        val measuredMenuHpx = measuredMenuSize.height.toFloat().takeIf { expanded && it > 0f }
        val layoutMenuHpx = (measuredMenuHpx ?: menuMaxH).coerceIn(0f, menuMaxH)
        val menuLeft = GamepadFloatingBallLayoutPolicy.leftForBall(
            ballLeft = pos.x,
            ballSize = ballPx,
            menuWidth = menuWpx,
            viewportWidth = screenWpxTotal
        )

        // 2) 垂直避让：默认上半屏向下弹 / 下半屏向上弹，碰撞则翻侧。
        val ballCenterY = pos.y + ballPx / 2f
        val belowTop = pos.y + ballPx + menuPad
        val aboveTop = pos.y - menuPad - layoutMenuHpx
        val preferBelow = ballCenterY < screenHpxTotal / 2f
        val menuTopCandidate = when {
            moved == null -> belowTop
            preferBelow && menuOverlapsElements(menuLeft, belowTop, menuWpx, layoutMenuHpx) &&
                !menuOverlapsElements(menuLeft, aboveTop, menuWpx, layoutMenuHpx) -> aboveTop
            !preferBelow && menuOverlapsElements(menuLeft, aboveTop, menuWpx, layoutMenuHpx) &&
                !menuOverlapsElements(menuLeft, belowTop, menuWpx, layoutMenuHpx) -> belowTop
            else -> if (preferBelow) belowTop else aboveTop
        }
        val menuTop = GamepadFloatingBallLayoutPolicy.clampTop(
            candidateTop = menuTopCandidate,
            menuHeight = layoutMenuHpx,
            viewportHeight = screenHpxTotal,
            inset = with(density) { 4.dp.toPx() }
        )

        // ===== v3.2.24（用户问题 2）：点菜单外任意处收起的透明捕获层 =====
        // 【z 序修复】必须声明在菜单与悬浮球【之前】：Compose 的 Box 子
        // 件按声明顺序绘制 z 序（后声明者在上）。v3.2.23 把它放在最后 →
        // 全屏捕获层盖在菜单上方，四个菜单项的点击全部被它拦截 →
        // “悬浮球四个按键没有一个能用”（点击只触发收起，onClick 永不执行）。
        // 现在顺序：捕获层（最底）→ 菜单（中）→ 悬浮球（最顶，展开时
        // 仍可拖动/点击）。
        // The desktop owns outside clicks. Dismiss without installing a full-screen
        // pointerInput surface, so even an expanded menu leaves other windows usable.
        DisposableEffect(expanded) {
            DesktopInputHitRegions.onOutsideTouch("gpBall") { expanded = false }
            onDispose { DesktopInputHitRegions.onOutsideTouch("gpBall", null) }
        }

        // ===== 展开的控制菜单（捕获层之上，点击直达菜单项） =====
        // v6.0：展开/收起加缩放+淡入淡出弹性动画（用户："调出菜单没有任何
        // 动态感"）；菜单高度钳制在屏内（可滚动）—— 横屏再矮也完整可见
        // 可交互（用户："横屏直接看不全也无法交互"）。
        val menuTopClamped = menuTop
        val pivot = androidx.compose.ui.graphics.TransformOrigin(
            ((pos.x + ballPx / 2 - menuLeft) / menuWpx).coerceIn(0f, 1f),
            if (ballCenterY < menuTop + layoutMenuHpx / 2) 0f else 1f
        )
        // v6.0：菜单收起即清命中矩形（防收起后原地 X11 触摸被陈旧矩形剥离）
        LaunchedEffect(expanded) {
            if (!expanded) {
                measuredMenuSize = IntSize.Zero
                GamepadController.clearMenuHit()
            }
        }
        // 菜单高度上限（Dp）——提前取出：AnimatedVisibility 内容 lambda 的
        // 隐式接收者链里 maxHeight 无法隐式解析，必须在此层取值
        val menuMaxHeightDp = (viewportHeightDp - 68.dp).coerceAtLeast(0.dp)
        Box(
            modifier = Modifier
                .absoluteOffset { IntOffset(menuLeft.roundToInt(), menuTopClamped.roundToInt()) }
                .width(menuWidth)
                .heightIn(max = menuMaxHeightDp)
                .onGloballyPositioned {
                    if (expanded && it.size != measuredMenuSize) measuredMenuSize = it.size
                }
        ) {
            AnimatedVisibility(
                visible = expanded,
                enter = if (still) androidx.compose.animation.EnterTransition.None else fadeIn(tween(155)) + scaleIn(
                    initialScale = 0.82f,
                    transformOrigin = pivot,
                    animationSpec = spring(dampingRatio = 0.78f, stiffness = 620f)
                ),
                exit = if (still) androidx.compose.animation.ExitTransition.None else fadeOut(tween(110)) + scaleOut(
                    targetScale = 0.9f,
                    transformOrigin = pivot,
                    animationSpec = tween(110, easing = FastOutSlowInEasing)
                )
            ) {
                // =====================================================
                // v1.2.0（用户需求 3，用户："悬浮球调用的菜单排版在横屏
                // 显示不完整啊，说了很多次了，可以用多个嵌入箱盒"）：
                // 按实际约束宽高比判断横屏；浏览器组在场且宽度足够时拆为
                // 【双箱盒并排】：主功能左箱盒、浏览器快捷右箱盒。
                // 两栏各自滚动；字体放大、内容增长时仍能触达首尾。
                // 竖屏 / 非浏览器保持原单列堆叠形态。
                // =====================================================

                // ---- 芯片清单提前抽取（双箱盒 / 单列两形态共用） ----
                val mainMenuItems = listOf(
                    BallChipItem(BallIconKind.KEYBOARD, if (VirtualKeyboardController.visible) "收起手机键盘" else "手机键盘",
                        active = VirtualKeyboardController.visible, shortLabel = if (VirtualKeyboardController.visible) "收起键盘" else "手机键盘") {
                        VirtualKeyboardController.toggle()
                        expanded = false
                    },
                    BallChipItem(BallIconKind.GAMEPAD, when {
                        !gamepadEnabled -> "开启手柄"
                        GamepadController.visible -> "收起手柄"
                        else -> "显示手柄"
                    }, active = gamepadEnabled && GamepadController.visible) {
                        if (!gamepadEnabled) {
                            // v6.0：visible 与总开关同步落盘 —— 全局加载只发生一次，
                            // 此处不持久化的话下次启动仍是旧 padVisible
                            GamepadController.visible = true
                            persistConfig()
                            scope.launch { app.settingsStore.setGamepadEnabled(true) }
                        } else {
                            GamepadController.releaseAllKeys()
                            GamepadController.visible = !GamepadController.visible
                            persistConfig()
                        }
                        expanded = false
                    },
                    BallChipItem(BallIconKind.GEAR, if (mouseCursorEnabled) "显示鼠标：开" else "显示鼠标：关",
                        shortLabel = if (mouseCursorEnabled) "鼠标：开" else "鼠标：关",
                        active = mouseCursorEnabled) {
                        val router = GamepadController.inputRouter
                        if (router != null) router.toggleDesktopSetting("mouseCursorEnabled")
                        else scope.launch { app.settingsStore.setMouseCursorEnabled(!mouseCursorEnabled) }
                        expanded = false
                    },
                    BallChipItem(BallIconKind.TOUCH, if (mouseControlMode == "trackpad") "触控板模式：开" else "触控板模式：关",
                        shortLabel = if (mouseControlMode == "trackpad") "触控板开" else "触控板关",
                        active = mouseControlMode == "trackpad") {
                        GamepadController.releaseAllKeys()
                        val router = GamepadController.inputRouter
                        if (router != null) router.toggleDesktopSetting("mouseControlMode")
                        else scope.launch { app.settingsStore.setMouseControlMode(if (mouseControlMode == "trackpad") "touch" else "trackpad") }
                        expanded = false
                    },
                    BallChipItem(BallIconKind.SETTINGS, "手柄设置") {
                        GamepadController.releaseAllKeys()
                        GamepadController.settingsOpen = true
                        expanded = false
                    },
                    BallChipItem(BallIconKind.EDIT, "编辑布局", active = GamepadController.editMode) {
                        GamepadController.releaseAllKeys()
                        GamepadController.editMode = !GamepadController.editMode
                        if (!GamepadController.editMode) GamepadController.selectElement(null)
                        expanded = false
                    },
                    // v3.4.6：配置文件（主菜单位置 —— 先读取，再编辑）
                    BallChipItem(BallIconKind.SAVE, "保存配置") {
                        GamepadController.releaseAllKeys()
                        profileIo.saveProfile()
                        expanded = false
                    },
                    BallChipItem(BallIconKind.FOLDER, "读取配置") {
                        GamepadController.releaseAllKeys()
                        profileIo.loadProfile()
                        expanded = false
                    },
                    BallChipItem(BallIconKind.CLOSE, "关闭手柄", danger = true) {
                        GamepadController.releaseAllKeys()
                        GamepadController.editMode = false
                        expanded = false
                        scope.launch { app.settingsStore.setGamepadEnabled(false) }
                    }
                ) + if (x11State != X11WindowController.State.Idle) listOf(
                    BallChipItem(BallIconKind.SETTINGS, "X11 设置") {
                        X11SettingsBridge.requestShow()
                        expanded = false
                    }
                ) else emptyList()

                val browserMenuItems = if (inBrowser) listOf(
                        BallChipItem(BallIconKind.BACK, "后退",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.goBack != null) {
                            com.linbox.apps.browser.BrowserQuickBus.goBack?.invoke()
                            expanded = false
                        },
                        BallChipItem(BallIconKind.FORWARD, "前进",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.goForward != null) {
                            com.linbox.apps.browser.BrowserQuickBus.goForward?.invoke()
                            expanded = false
                        },
                        BallChipItem(BallIconKind.REFRESH, "刷新",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.refresh != null) {
                            com.linbox.apps.browser.BrowserQuickBus.refresh?.invoke()
                            expanded = false
                        },
                        BallChipItem(BallIconKind.HOME, "主页",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.goHome != null) {
                            com.linbox.apps.browser.BrowserQuickBus.goHome?.invoke()
                            expanded = false
                        },
                        BallChipItem(BallIconKind.BOOKMARK, "收藏",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.bookmarkCurrent != null) {
                            com.linbox.apps.browser.BrowserQuickBus.bookmarkCurrent?.invoke()
                            expanded = false
                        },
                        BallChipItem(BallIconKind.FOLDER, "书签",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.showBookmarks != null) {
                            com.linbox.apps.browser.BrowserQuickBus.showBookmarks?.invoke()
                            expanded = false
                        },
                        BallChipItem(BallIconKind.HISTORY, "历史",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.showHistory != null) {
                            com.linbox.apps.browser.BrowserQuickBus.showHistory?.invoke()
                            expanded = false
                        },
                        BallChipItem(BallIconKind.ADD, "标签页",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.showTabs != null) {
                            com.linbox.apps.browser.BrowserQuickBus.showTabs?.invoke()
                            expanded = false
                        },
                        BallChipItem(BallIconKind.SETTINGS, "Flash诊断",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.showFlashInfo != null) {
                            com.linbox.apps.browser.BrowserQuickBus.showFlashInfo?.invoke()
                            expanded = false
                        },
                        BallChipItem(BallIconKind.FOLDER, "打开本地SWF", shortLabel = "本地SWF",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.openSwf != null) {
                            com.linbox.apps.browser.BrowserQuickBus.openSwf?.invoke()
                            expanded = false
                        },
                        BallChipItem(BallIconKind.FOLDER, "SWF资源目录", shortLabel = "SWF目录",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.openSwfDirectory != null) {
                            com.linbox.apps.browser.BrowserQuickBus.openSwfDirectory?.invoke()
                            expanded = false
                        },
                        BallChipItem(BallIconKind.PASTE, "设置背景",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.pickBackground != null) {
                            com.linbox.apps.browser.BrowserQuickBus.pickBackground?.invoke()
                            expanded = false
                        },
                        BallChipItem(BallIconKind.CLOSE, "恢复背景",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.clearBackground != null) {
                            com.linbox.apps.browser.BrowserQuickBus.clearBackground?.invoke()
                            expanded = false
                        },
                        BallChipItem(BallIconKind.KEYBOARD, "手机键盘",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.showSystemKeyboard != null) {
                            com.linbox.apps.browser.BrowserQuickBus.showSystemKeyboard?.invoke()
                            expanded = false
                        },
                        BallChipItem(
                            BallIconKind.UA,
                            if (com.linbox.apps.browser.BrowserQuickBus.uaIsDesktop) "手机模式" else "桌面模式",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.toggleUaMode != null
                        ) {
                            com.linbox.apps.browser.BrowserQuickBus.toggleUaMode?.invoke()
                            expanded = false
                        },
                        BallChipItem(BallIconKind.GEAR, "浏览：${when (com.linbox.apps.browser.BrowserQuickBus.browserMode) { "compatibility" -> "兼容"; "speed" -> "极速"; else -> "默认" }}") {
                            val next = when (com.linbox.apps.browser.BrowserQuickBus.browserMode) {
                                "default" -> "compatibility"
                                "compatibility" -> "speed"
                                else -> "default"
                            }
                            com.linbox.apps.browser.BrowserQuickBus.setBrowserMode?.invoke(next)
                            expanded = false
                        },
                        BallChipItem(
                            BallIconKind.FULLSCREEN,
                            if (com.linbox.apps.browser.BrowserQuickBus.fullscreenActive) "退出全屏" else "全屏",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.toggleFullscreen != null
                        ) {
                            com.linbox.apps.browser.BrowserQuickBus.toggleFullscreen?.invoke()
                            expanded = false
                        },
                        BallChipItem(BallIconKind.DISPLAY, "3D 视角",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.toggleView3d != null) {
                            com.linbox.apps.browser.BrowserQuickBus.toggleView3d?.invoke()
                            expanded = false
                        },
                        // v1.3.0：资源嗅探（swf/图片/媒体/脚本，勾选批量下载）
                        BallChipItem(BallIconKind.SNIFF, "资源嗅探",
                            enabled = com.linbox.apps.browser.BrowserQuickBus.openSniffer != null) {
                            com.linbox.apps.browser.BrowserQuickBus.openSniffer?.invoke()
                            expanded = false
                        },
                        // v1.1.0（用户需求 2）：屏幕方向 —— 竖屏/横屏/自动循环
                        // 切换并持久化；标签实时显示当前方向，点一下切到下一档
                        BallChipItem(
                            BallIconKind.DISPLAY,
                            when (displayOrientation) {
                                "landscape" -> "横屏"
                                "auto" -> "自动"
                                else -> "竖屏"
                            },
                            active = displayOrientation == "landscape" || displayOrientation == "portrait"
                        ) {
                            val next = when (displayOrientation) {
                                "portrait" -> "landscape"
                                "landscape" -> "auto"
                                else -> "portrait"
                            }
                            scope.launch { app.settingsStore.setDisplayOrientation(next) }
                            expanded = false
                        },
                        // 关闭浏览器：收起应用回桌面（标签会话跨进出
                        // 存活，再进不丢；与系统返回键同链路）。
                        BallChipItem(BallIconKind.CLOSE, "关闭浏览器", danger = true) {
                            com.linbox.apps.browser.BrowserQuickBus.exitBrowser?.invoke()
                            expanded = false
                        }
                ) else emptyList()

                fun Modifier.menuPanelStyle(): Modifier = this
                    .shadow(12.dp, palette.shape)
                    .clip(palette.shape)
                    .background(palette.panel)
                    .border(if (palette.modern) 1.dp else 2.dp, palette.edge, palette.shape)
                    .desktopInputHitRegion()
                    // 菜单登记：X11 触摸剥离 + 触控板直通（见类 KDoc）
                    .onGloballyPositioned {
                        val b = it.boundsInWindowCompat()
                        GamepadController.registerMenuHit(b.left, b.top, b.right, b.bottom)
                        TrackpadRouter.registerPassthrough("gpBall", b)
                    }

                if (splitPanels) {
                    // ===== 双箱盒（横屏）：左箱盒主功能 / 右箱盒浏览器快捷 =====
                    Row(
                        modifier = Modifier
                            .heightIn(max = menuMaxHeightDp)
                            .menuPanelStyle()
                            .padding(start = 2.dp, end = 2.dp, top = 2.dp, bottom = 8.dp)
                    ) {
                        // 左箱盒：标题头 + 主功能组
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState())
                        ) {
                            BallMenuHeader()
                            BallMenuSectionDivider()
                            BallChipGrid(compact = true, items = mainMenuItems)
                        }
                        // 仅保留两栏原有间距，不绘制贯穿透明菜单的竖线。
                        Spacer(Modifier.width(2.dp))
                        // 右箱盒：浏览器快捷组
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState())
                        ) {
                            BallMenuHeader(browser = true)
                            BallMenuSectionDivider()
                            BallChipGrid(compact = true, items = browserMenuItems)
                        }
                    }
                } else {
                    // ===== 单列（竖屏 / 非浏览器）：原堆叠形态 =====
                    Column(
                        modifier = Modifier
                            .heightIn(max = menuMaxHeightDp)
                            .menuPanelStyle()
                            .verticalScroll(rememberScrollState())
                            .padding(top = 1.dp, bottom = 8.dp)
                    ) {
                        BallMenuHeader()
                        BallMenuSectionDivider()
                        BallChipGrid(compact = menuCompact, items = mainMenuItems)
                        if (inBrowser) {
                            BallMenuSectionDivider()
                            BallMenuHeader(browser = true)
                            BallMenuSectionDivider()
                            BallChipGrid(compact = menuCompact, items = browserMenuItems)
                        }
                    }
                }
            }
        }

        // ===== 悬浮球本体（42dp，矢量手柄图标替代 emoji） =====
        Box(
            modifier = Modifier
                // Anchor to the measured right edge even before the first interaction.
                .align(AbsoluteAlignment.TopRight)
                .absoluteOffset { IntOffset((pos.x - freeWpx).roundToInt(), pos.y.roundToInt()) }
                .size(ballSize)
                .desktopInputHitRegion(circle = true)
                .semantics { contentDescription = if (expanded) "收起输入控制" else "展开输入控制" }
                .scale(pressScale)
                .shadow(4.dp, CircleShape)
                .clip(CircleShape)
                .drawBehind {
                    val r = size.minDimension / 2f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = if (palette.modern) listOf(Color(0xFF94CAFF), Color(0xFF596CEC), Color(0xFF4334A0)) else listOf(
                                Color(0xFF71B2FF), Color(0xFF3B8CF4),
                                Color(0xFF0054E3), Color(0xFF003399)
                            ),
                            center = Offset(r * 0.7f, r * 0.35f),
                            radius = r * 1.35f
                        )
                    )
                    // 高光
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(Color(0x8CFFFFFF), Color.Transparent),
                            center = Offset(r * 0.68f, r * 0.32f),
                            radius = r * 0.55f
                        )
                    )
                    drawCircle(Color.White.copy(alpha = if (expanded) 0.94f else 0.5f),
                        radius = r - 1.dp.toPx(), style = Stroke(1.4.dp.toPx()))
                }
                // 命中登记（X11 触摸剥离 + 触控板直通）：菜单未展开时球本体
                // 占用 gpBall 直通槽位；展开后由菜单登记（面积大、覆盖球心）
                .onGloballyPositioned {
                    val b = it.boundsInWindowCompat()
                    GamepadController.registerToolbarHit(b.left, b.top, b.right, b.bottom)
                    if (!expanded) {
                        TrackpadRouter.registerPassthrough("gpBall", b)
                    }
                }
                .pointerInput(activation) {
                    detectTapGestures(
                        onPress = {
                            pressed = true
                            try { awaitRelease() } finally { pressed = false }
                        },
                        onTap = { expanded = !expanded }
                    )
                }
                .pointerInput(activation, freeWpx, freeHpx) {
                    detectDragGestures(onDragStart = { expanded = false }) { change, amount ->
                        change.consume()
                        val next = (moved ?: corner) + amount
                        moved = Offset(next.x.coerceIn(0f, freeWpx), next.y.coerceIn(0f, freeHpx))
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Box(Modifier.rotate(turn)) {
                BallMenuIcon(if (expanded) BallIconKind.CLOSE else BallIconKind.GAMEPAD, Color.White, 23.dp)
            }
        }

        // ===== v3.4.6：.vgp 保存/读取结果气泡（挂在球旁，2.4s 自动消失；
        // 纯展示层 —— 无 pointerInput，不拦截底层触摸） =====
        val ioMsg = profileIo.message.value
        if (ioMsg != null) {
            val toastHalfW = with(density) { 105.dp.toPx() }
            val toastX = (pos.x + ballPx / 2f - toastHalfW)
                .coerceIn(0f, (screenWpxTotal - toastHalfW * 2f).coerceAtLeast(0f))
            val toastBelowY = pos.y + ballPx + 8f
            val toastY = if (toastBelowY + with(density) { 40.dp.toPx() } <= screenHpxTotal) {
                toastBelowY
            } else {
                (pos.y - 8f - with(density) { 40.dp.toPx() }).coerceAtLeast(0f)
            }
            Box(
                Modifier.fillMaxSize(),
                contentAlignment = Alignment.TopStart
            ) {
                GamepadIoToast(
                    ioMsg,
                    Modifier
                        .offset { IntOffset(toastX.roundToInt(), toastY.roundToInt()) }
                        .width(210.dp)
                )
            }
        }
    }
}

@Composable
private fun BallMenuHeader(browser: Boolean = false) {
    val palette = ballPalette()
    val ink = if (palette.modern) palette.text else Color.White
    Row(Modifier.fillMaxWidth().background(palette.header).padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BallMenuIcon(if (browser) BallIconKind.HOME else BallIconKind.GAMEPAD, ink, 18.dp)
        Spacer(Modifier.width(7.dp))
        Text(if (browser) "浏览器快捷" else "输入控制", color = ink, fontSize = 13.sp,
            fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.weight(1f))
        if (!browser) Text(GamepadController.elements.size.toString() + " 组件", color = ink, fontSize = 10.sp,
            modifier = Modifier.background(ink.copy(alpha = 0.12f), CircleShape).padding(horizontal = 8.dp, vertical = 2.dp))
    }
}

@Composable
private fun BallMenuSectionDivider() = Spacer(Modifier.height(7.dp))

/** Menu action with a compact visible caption and a complete accessible name. */
private class BallChipItem(
    val icon: BallIconKind,
    val label: String,
    val shortLabel: String = label,
    val active: Boolean = false,
    val danger: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit
)

/** Three-column grid with separate opaque icon and caption backgrounds. */
@Composable
private fun BallChipGrid(
    items: List<BallChipItem>,
    compact: Boolean = false
) {
    Column(verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 5.dp)) {
        items.chunked(3).forEach { rowItems ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 5.dp)
            ) {
                rowItems.forEach { item ->
                    X11QuickChip(
                        icon = item.icon,
                        label = item.label,
                        shortLabel = item.shortLabel,
                        active = item.active,
                        danger = item.danger,
                        enabled = item.enabled,
                        compact = compact,
                        modifier = Modifier.weight(1f)
                    ) { item.onClick() }
                }
                // 补齐占位（3 列对齐）
                repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Circular icon button with a single-line caption; the caption also activates it. */
@Composable
private fun X11QuickChip(
    icon: BallIconKind,
    label: String,
    shortLabel: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    compact: Boolean = false,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val palette = ballPalette()
    val still = DesktopAppearanceState.reduceMotion
    val tint = when {
        !enabled -> palette.text.copy(alpha = 0.4f)
        danger -> if (palette.dark) Color(0xFFFF9999) else Color(0xFFB3291A)
        active -> Color.White
        palette.modern -> palette.accent
        else -> icon.tint(false)
    }
    val fill by animateColorAsState(when {
        pressed -> Color(0xFF244FA6)
        active -> if (palette.modern) Color(0xFF4659BD) else Color(0xFF2269D1)
        palette.dark -> Color(0xFF31354B)
        palette.modern -> Color(0xFFFCFDFF)
        else -> Color(0xFFFFFEF7)
    }, tween(if (still) 0 else 145), label = "tileFill")
    val scale by animateFloatAsState(if (pressed) 0.93f else 1f,
        animationSpec = tween(if (still) 0 else 90), label = "ballChip")
    Column(horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.scale(scale).clip(palette.tile)
            .background(fill)
            .border(1.dp, if (active) palette.accent else palette.text.copy(alpha = 0.13f), palette.tile)
            .semantics(mergeDescendants = true) { contentDescription = label }
            .clickable(enabled = enabled, role = Role.Button, interactionSource = interactionSource,
                indication = null, onClick = onClick)
            .padding(vertical = if (compact) 6.dp else 8.dp)) {
        BallMenuIcon(icon, if (pressed) Color.White else tint, if (compact) 21.dp else 24.dp)
        Spacer(Modifier.height(4.dp))
        Text(shortLabel, color = when {
            active || pressed -> Color.White
            danger || !enabled -> tint
            else -> palette.text
        }, fontSize = if (compact) 10.sp else 11.sp, lineHeight = 13.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            modifier = Modifier.clearAndSetSemantics { })
    }
}

/** 菜单图标类型（v3.4.6；v5.0 增 X11 组七枚；v6.2 增终端组七枚）。 */
private enum class BallIconKind {
    GAMEPAD, SETTINGS, EDIT, SAVE, FOLDER, CLOSE,
    KEYBOARD, TOUCH, FSGAME, CYCLE, FULLSCREEN, GEAR, HOME,
    ADD, PASTE, FONT_MINUS, FONT_PLUS, SYMBOL, X11, DISPLAY, PIP, STRETCH,
    // v6.9：浏览器组六枚
    BACK, FORWARD, REFRESH, BOOKMARK, HISTORY, UA,
    // v1.3.0：资源嗅探
    SNIFF
}

/** 图标配色（危险项统一红系；v6.2 增终端组七枚）。 */
private fun BallIconKind.tint(danger: Boolean): Color = if (danger) Color(0xFF990000) else when (this) {
    BallIconKind.FOLDER, BallIconKind.BOOKMARK -> Color(0xFF996600)
    BallIconKind.REFRESH, BallIconKind.SAVE, BallIconKind.ADD -> Color(0xFF287A28)
    else -> Color(0xFF003399)
}

/**
 * 线性图标（1.8 单位圆头笔画，Canvas 自绘 —— 零字体字形依赖；
 * v6.2 默认 16dp —— 随菜单/球体整体缩小 50%）。
 */
@Composable
private fun BallMenuIcon(kind: BallIconKind, tint: Color, iconSize: Dp = 16.dp) {
    Canvas(modifier = Modifier.size(iconSize)) {
        val u = size.width / 22f
        val s = Stroke(width = 1.8f * u, cap = StrokeCap.Round)
        when (kind) {
            // 手柄：圆角机身 + 左右摇杆圆点 + 中央十字
            BallIconKind.GAMEPAD -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(3.2f * u, 6.8f * u),
                    size = Size(15.6f * u, 8.6f * u),
                    cornerRadius = CornerRadius(4.2f * u, 4.2f * u),
                    style = s
                )
                drawCircle(color = tint, radius = 1.15f * u, center = Offset(7.6f * u, 11.1f * u))
                drawCircle(color = tint, radius = 1.15f * u, center = Offset(14.4f * u, 11.1f * u))
                drawLine(tint, Offset(11f * u, 9.6f * u), Offset(11f * u, 12.6f * u), s.width)
                drawLine(tint, Offset(9.5f * u, 11.1f * u), Offset(12.5f * u, 11.1f * u), s.width)
            }
            // 齿轮：外圈 + 中心孔 + 4 短齿辐
            BallIconKind.SETTINGS -> {
                drawCircle(color = tint, radius = 3.1f * u, center = Offset(11f * u, 11f * u), style = s)
                drawCircle(color = tint, radius = 1.0f * u, center = Offset(11f * u, 11f * u))
                val r1 = 4.6f * u
                val r2 = 6.4f * u
                for (a in 0..3) {
                    val ang = Math.toRadians((45 + 90 * a).toDouble())
                    val c = kotlin.math.cos(ang).toFloat()
                    val sn = kotlin.math.sin(ang).toFloat()
                    drawLine(
                        tint,
                        Offset(11f * u + r1 * c, 11f * u + r1 * sn),
                        Offset(11f * u + r2 * c, 11f * u + r2 * sn),
                        s.width
                    )
                }
            }
            // 铅笔：斜杆 + 笔尖两线
            BallIconKind.EDIT -> {
                drawLine(tint, Offset(6.4f * u, 15.6f * u), Offset(15.2f * u, 6.8f * u), s.width)
                drawLine(tint, Offset(5.6f * u, 12.4f * u), Offset(9.6f * u, 16.4f * u), s.width)
                drawLine(tint, Offset(5.6f * u, 12.4f * u), Offset(5.6f * u, 16.4f * u), s.width)
                drawLine(tint, Offset(5.6f * u, 16.4f * u), Offset(9.6f * u, 16.4f * u), s.width)
            }
            // 软盘：外框 + 顶标贴 + 底读写窗
            BallIconKind.SAVE -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(4.2f * u, 4.2f * u),
                    size = Size(13.6f * u, 13.6f * u),
                    cornerRadius = CornerRadius(1.6f * u, 1.6f * u),
                    style = s
                )
                drawLine(tint, Offset(8.2f * u, 4.6f * u), Offset(8.2f * u, 8.6f * u), s.width)
                drawLine(tint, Offset(13.2f * u, 4.6f * u), Offset(13.2f * u, 8.6f * u), s.width)
                drawLine(tint, Offset(8.2f * u, 8.6f * u), Offset(13.2f * u, 8.6f * u), s.width)
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(7.8f * u, 11.4f * u),
                    size = Size(6.4f * u, 6.0f * u),
                    cornerRadius = CornerRadius(1.0f * u, 1.0f * u),
                    style = s
                )
            }
            // 文件夹：经典折角轮廓
            BallIconKind.FOLDER -> {
                val p = Path().apply {
                    moveTo(3.4f * u, 6.4f * u)
                    lineTo(9.2f * u, 6.4f * u)
                    lineTo(11.2f * u, 8.6f * u)
                    lineTo(18.6f * u, 8.6f * u)
                    lineTo(18.6f * u, 16.0f * u)
                    lineTo(3.4f * u, 16.0f * u)
                    close()
                }
                drawPath(p, color = tint, style = s)
            }
            // 关闭：两斜线
            BallIconKind.CLOSE -> {
                drawLine(tint, Offset(7.2f * u, 7.2f * u), Offset(14.8f * u, 14.8f * u), s.width)
                drawLine(tint, Offset(14.8f * u, 7.2f * u), Offset(7.2f * u, 14.8f * u), s.width)
            }
            // v5.0 X11 组：键盘（外框 + 三排键点）
            BallIconKind.KEYBOARD -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(3.0f * u, 6.2f * u),
                    size = Size(16.0f * u, 9.6f * u),
                    cornerRadius = CornerRadius(1.4f * u, 1.4f * u),
                    style = s
                )
                for (row in 0..2) {
                    for (col in 0..4) {
                        drawCircle(
                            color = tint,
                            radius = 0.55f * u,
                            center = Offset((5.2f + col * 2.9f) * u, (8.6f + row * 2.4f) * u)
                        )
                    }
                }
            }
            // 触摸方式：手指点击波纹（指尖 + 两圈波）
            BallIconKind.TOUCH -> {
                drawCircle(color = tint, radius = 1.0f * u, center = Offset(11f * u, 7.4f * u))
                drawCircle(color = tint, radius = 3.2f * u, center = Offset(11f * u, 7.4f * u), style = s)
                drawCircle(color = tint, radius = 5.6f * u, center = Offset(11f * u, 7.4f * u), style = s)
                drawLine(tint, Offset(11f * u, 8.4f * u), Offset(11f * u, 15.8f * u), s.width)
            }
            // 游戏全屏：四角括号 + 中心箭头
            BallIconKind.FSGAME -> {
                drawLine(tint, Offset(4.0f * u, 7.0f * u), Offset(4.0f * u, 4.4f * u), s.width)
                drawLine(tint, Offset(4.0f * u, 4.4f * u), Offset(7.4f * u, 4.4f * u), s.width)
                drawLine(tint, Offset(18.0f * u, 15.0f * u), Offset(18.0f * u, 17.6f * u), s.width)
                drawLine(tint, Offset(18.0f * u, 17.6f * u), Offset(14.6f * u, 17.6f * u), s.width)
                drawLine(tint, Offset(7.2f * u, 14.8f * u), Offset(14.8f * u, 7.2f * u), s.width)
                drawLine(tint, Offset(14.8f * u, 7.2f * u), Offset(14.8f * u, 11.4f * u), s.width)
                drawLine(tint, Offset(14.8f * u, 7.2f * u), Offset(10.6f * u, 7.2f * u), s.width)
            }
            // 切窗：两层叠框
            BallIconKind.CYCLE -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(4.0f * u, 6.4f * u),
                    size = Size(10.4f * u, 9.6f * u),
                    cornerRadius = CornerRadius(1.2f * u, 1.2f * u),
                    style = s
                )
                drawLine(tint, Offset(8.0f * u, 9.2f * u), Offset(8.0f * u, 7.4f * u), s.width)
                drawLine(tint, Offset(8.0f * u, 7.4f * u), Offset(10.6f * u, 7.4f * u), s.width)
                drawLine(tint, Offset(8.0f * u, 7.4f * u), Offset(9.4f * u, 6.0f * u), s.width)
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(8.6f * u, 10.8f * u),
                    size = Size(9.4f * u, 8.8f * u),
                    cornerRadius = CornerRadius(1.2f * u, 1.2f * u),
                    style = s
                )
            }
            // 全屏：四角外扩箭头
            BallIconKind.FULLSCREEN -> {
                drawLine(tint, Offset(4.4f * u, 8.4f * u), Offset(4.4f * u, 4.4f * u), s.width)
                drawLine(tint, Offset(4.4f * u, 4.4f * u), Offset(8.4f * u, 4.4f * u), s.width)
                drawLine(tint, Offset(17.6f * u, 13.6f * u), Offset(17.6f * u, 17.6f * u), s.width)
                drawLine(tint, Offset(17.6f * u, 17.6f * u), Offset(13.6f * u, 17.6f * u), s.width)
                drawLine(tint, Offset(17.6f * u, 8.4f * u), Offset(17.6f * u, 4.4f * u), s.width)
                drawLine(tint, Offset(17.6f * u, 4.4f * u), Offset(13.6f * u, 4.4f * u), s.width)
                drawLine(tint, Offset(4.4f * u, 13.6f * u), Offset(4.4f * u, 17.6f * u), s.width)
                drawLine(tint, Offset(4.4f * u, 17.6f * u), Offset(8.4f * u, 17.6f * u), s.width)
            }
            // X11 设置：滑杆（两条横杆 + 圆钮）
            BallIconKind.GEAR -> {
                drawLine(tint, Offset(4.2f * u, 8.2f * u), Offset(17.8f * u, 8.2f * u), s.width)
                drawCircle(color = tint, radius = 1.8f * u, center = Offset(13.4f * u, 8.2f * u))
                drawLine(tint, Offset(4.2f * u, 14.2f * u), Offset(17.8f * u, 14.2f * u), s.width)
                drawCircle(color = tint, radius = 1.8f * u, center = Offset(8.6f * u, 14.2f * u))
            }
            // 回主页：屋顶 + 墙体
            BallIconKind.HOME -> {
                drawLine(tint, Offset(4.4f * u, 10.6f * u), Offset(11f * u, 5.4f * u), s.width)
                drawLine(tint, Offset(11f * u, 5.4f * u), Offset(17.6f * u, 10.6f * u), s.width)
                drawLine(tint, Offset(6.2f * u, 9.4f * u), Offset(6.2f * u, 16.4f * u), s.width)
                drawLine(tint, Offset(15.8f * u, 9.4f * u), Offset(15.8f * u, 16.4f * u), s.width)
                drawLine(tint, Offset(6.2f * u, 16.4f * u), Offset(15.8f * u, 16.4f * u), s.width)
                drawLine(tint, Offset(9.8f * u, 16.4f * u), Offset(9.8f * u, 12.4f * u), s.width)
                drawLine(tint, Offset(9.8f * u, 12.4f * u), Offset(12.2f * u, 12.4f * u), s.width)
                drawLine(tint, Offset(12.2f * u, 12.4f * u), Offset(12.2f * u, 16.4f * u), s.width)
            }
            // ---- v6.2 终端组七枚 ----
            // 新会话：圆 + 中央十字加号
            BallIconKind.ADD -> {
                drawCircle(color = tint, radius = 7.4f * u, center = Offset(11f * u, 11f * u), style = s)
                drawLine(tint, Offset(11f * u, 7.6f * u), Offset(11f * u, 14.4f * u), s.width)
                drawLine(tint, Offset(7.6f * u, 11f * u), Offset(14.4f * u, 11f * u), s.width)
            }
            // 粘贴：剪贴板（板体 + 顶部夹扣）
            BallIconKind.PASTE -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(5.2f * u, 5.6f * u),
                    size = Size(11.6f * u, 12.4f * u),
                    cornerRadius = CornerRadius(1.4f * u, 1.4f * u),
                    style = s
                )
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(8.4f * u, 3.8f * u),
                    size = Size(5.2f * u, 3.2f * u),
                    cornerRadius = CornerRadius(1.0f * u, 1.0f * u),
                    style = s
                )
                drawLine(tint, Offset(8.2f * u, 12.2f * u), Offset(13.8f * u, 12.2f * u), s.width)
                drawLine(tint, Offset(8.2f * u, 14.6f * u), Offset(13.8f * u, 14.6f * u), s.width)
            }
            // 字号－：字母 A + 底部减号
            BallIconKind.FONT_MINUS -> {
                drawLine(tint, Offset(6.0f * u, 13.2f * u), Offset(10.0f * u, 5.2f * u), s.width)
                drawLine(tint, Offset(10.0f * u, 5.2f * u), Offset(14.0f * u, 13.2f * u), s.width)
                drawLine(tint, Offset(7.6f * u, 10.2f * u), Offset(12.4f * u, 10.2f * u), s.width)
                drawLine(tint, Offset(5.6f * u, 16.8f * u), Offset(16.4f * u, 16.8f * u), s.width)
            }
            // 字号＋：字母 A + 底部加号
            BallIconKind.FONT_PLUS -> {
                drawLine(tint, Offset(5.4f * u, 11.6f * u), Offset(9.0f * u, 4.6f * u), s.width)
                drawLine(tint, Offset(9.0f * u, 4.6f * u), Offset(12.6f * u, 11.6f * u), s.width)
                drawLine(tint, Offset(6.8f * u, 9.0f * u), Offset(11.2f * u, 9.0f * u), s.width)
                drawLine(tint, Offset(13.4f * u, 14.6f * u), Offset(18.2f * u, 14.6f * u), s.width)
                drawLine(tint, Offset(15.8f * u, 13.0f * u), Offset(15.8f * u, 16.2f * u), s.width)
            }
            // 符号层：并排两符号（◆ + ＃）
            BallIconKind.SYMBOL -> {
                drawLine(tint, Offset(4.4f * u, 7.4f * u), Offset(10.4f * u, 7.4f * u), s.width)
                drawLine(tint, Offset(5.6f * u, 4.4f * u), Offset(5.6f * u, 10.4f * u), s.width)
                drawLine(tint, Offset(9.2f * u, 4.4f * u), Offset(9.2f * u, 10.4f * u), s.width)
                drawLine(tint, Offset(13.2f * u, 13.4f * u), Offset(18.0f * u, 13.4f * u), s.width)
                drawLine(tint, Offset(13.2f * u, 16.6f * u), Offset(18.0f * u, 16.6f * u), s.width)
                drawLine(tint, Offset(14.2f * u, 11.4f * u), Offset(14.2f * u, 18.6f * u), s.width)
                drawLine(tint, Offset(17.0f * u, 11.4f * u), Offset(17.0f * u, 18.6f * u), s.width)
            }
            // X11 桌面：斜杠 + 字符 X 形（终端窗口风）
            BallIconKind.X11 -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(3.6f * u, 4.6f * u),
                    size = Size(14.8f * u, 12.8f * u),
                    cornerRadius = CornerRadius(1.6f * u, 1.6f * u),
                    style = s
                )
                drawLine(tint, Offset(3.6f * u, 8.0f * u), Offset(18.4f * u, 8.0f * u), s.width)
                drawLine(tint, Offset(8.0f * u, 10.4f * u), Offset(14.0f * u, 16.0f * u), s.width)
                drawLine(tint, Offset(14.0f * u, 10.4f * u), Offset(8.0f * u, 16.0f * u), s.width)
            }
            // DAC 显示：显示器（屏幕 + 底座）
            BallIconKind.DISPLAY -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(3.4f * u, 4.6f * u),
                    size = Size(15.2f * u, 10.4f * u),
                    cornerRadius = CornerRadius(1.6f * u, 1.6f * u),
                    style = s
                )
                drawLine(tint, Offset(8.4f * u, 15.0f * u), Offset(13.6f * u, 15.0f * u), s.width)
                drawLine(tint, Offset(11f * u, 15.0f * u), Offset(11f * u, 17.4f * u), s.width)
                drawLine(tint, Offset(7.2f * u, 17.4f * u), Offset(14.8f * u, 17.4f * u), s.width)
            }
            // v6.6 小窗口：大窗 + 右下角悬浮小窗（画中画）
            BallIconKind.PIP -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(3.2f * u, 4.4f * u),
                    size = Size(15.6f * u, 11.2f * u),
                    cornerRadius = CornerRadius(1.8f * u, 1.8f * u),
                    style = s
                )
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(12.2f * u, 11.6f * u),
                    size = Size(6.4f * u, 5.2f * u),
                    cornerRadius = CornerRadius(1.2f * u, 1.2f * u),
                    style = Fill
                )
            }
            // v6.7 拉伸：画面框 + 左右外扩箭头（拉伸铺满）
            BallIconKind.STRETCH -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(6.0f * u, 6.6f * u),
                    size = Size(10.0f * u, 8.8f * u),
                    cornerRadius = CornerRadius(1.4f * u, 1.4f * u),
                    style = s
                )
                // 左箭头（向左外拉）
                drawLine(tint, Offset(1.6f * u, 11f * u), Offset(4.6f * u, 11f * u), s.width)
                drawLine(tint, Offset(1.6f * u, 11f * u), Offset(3.2f * u, 9.4f * u), s.width)
                drawLine(tint, Offset(1.6f * u, 11f * u), Offset(3.2f * u, 12.6f * u), s.width)
                // 右箭头（向右外拉）
                drawLine(tint, Offset(20.4f * u, 11f * u), Offset(17.4f * u, 11f * u), s.width)
                drawLine(tint, Offset(20.4f * u, 11f * u), Offset(18.8f * u, 9.4f * u), s.width)
                drawLine(tint, Offset(20.4f * u, 11f * u), Offset(18.8f * u, 12.6f * u), s.width)
            }

            // ---- v6.9：浏览器组六枚 ----
            BallIconKind.BACK -> {
                drawLine(tint, Offset(13.5f * u, 5.2f * u), Offset(7.2f * u, 11f * u), s.width)
                drawLine(tint, Offset(7.2f * u, 11f * u), Offset(13.5f * u, 16.8f * u), s.width)
                drawLine(tint, Offset(8.2f * u, 11f * u), Offset(15.8f * u, 11f * u), s.width)
            }
            BallIconKind.FORWARD -> {
                drawLine(tint, Offset(8.5f * u, 5.2f * u), Offset(14.8f * u, 11f * u), s.width)
                drawLine(tint, Offset(14.8f * u, 11f * u), Offset(8.5f * u, 16.8f * u), s.width)
                drawLine(tint, Offset(13.8f * u, 11f * u), Offset(6.2f * u, 11f * u), s.width)
            }
            BallIconKind.REFRESH -> {
                drawArc(
                    color = tint,
                    startAngle = -55f,
                    sweepAngle = 300f,
                    useCenter = false,
                    topLeft = Offset(4.6f * u, 4.6f * u),
                    size = Size(12.8f * u, 12.8f * u),
                    style = s
                )
                drawLine(tint, Offset(15.6f * u, 4.6f * u), Offset(18.2f * u, 7.4f * u), s.width)
                drawLine(tint, Offset(15.6f * u, 4.6f * u), Offset(12.2f * u, 5.8f * u), s.width)
            }
            BallIconKind.BOOKMARK -> {
                drawPath(
                    Path().apply {
                        moveTo(6.8f * u, 3.8f * u)
                        lineTo(15.2f * u, 3.8f * u)
                        lineTo(15.2f * u, 18.2f * u)
                        lineTo(11f * u, 14.2f * u)
                        lineTo(6.8f * u, 18.2f * u)
                        close()
                    },
                    color = tint,
                    style = s
                )
            }
            BallIconKind.HISTORY -> {
                drawCircle(color = tint, radius = 7.4f * u, center = Offset(11f * u, 11f * u), style = s)
                drawLine(tint, Offset(11f * u, 11f * u), Offset(11f * u, 6.4f * u), s.width)
                drawLine(tint, Offset(11f * u, 11f * u), Offset(14.6f * u, 12.8f * u), s.width)
            }
            BallIconKind.UA -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(6.2f * u, 3.6f * u),
                    size = Size(9.6f * u, 13.2f * u),
                    cornerRadius = CornerRadius(2.2f * u, 2.2f * u),
                    style = s
                )
                drawLine(tint, Offset(9.4f * u, 18.6f * u), Offset(12.6f * u, 18.6f * u), s.width)
            }
            // v1.3.0 资源嗅探：放大镜 + 信号弧（嗅探意象）
            BallIconKind.SNIFF -> {
                drawCircle(color = tint, radius = 5.2f * u, center = Offset(9.6f * u, 9.2f * u), style = s)
                drawLine(tint, Offset(13.4f * u, 13.2f * u), Offset(17.6f * u, 17.4f * u), s.width)
                drawArc(
                    color = tint,
                    startAngle = -60f,
                    sweepAngle = 45f,
                    useCenter = false,
                    topLeft = Offset(7.2f * u, 6.8f * u),
                    size = Size(4.8f * u, 4.8f * u),
                    style = s
                )
            }
        }
    }
}
