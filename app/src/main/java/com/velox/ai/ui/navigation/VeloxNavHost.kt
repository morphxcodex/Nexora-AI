package com.velox.ai.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.hilt.navigation.compose.hiltViewModel
import com.velox.ai.ui.components.ConfirmCard
import com.velox.ai.ui.components.FloatingMascotBubble
import com.velox.ai.ui.mascot.MascotViewModel
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.velox.ai.ui.chat.ChatScreen
import com.velox.ai.ui.components.VeloxBackground
import com.velox.ai.ui.home.HomeScreen
import com.velox.ai.ui.settings.SettingsAboutPage
import com.velox.ai.ui.settings.SettingsApiPage
import com.velox.ai.ui.settings.SettingsAppearancePage
import com.velox.ai.ui.settings.SettingsDashboardPage
import com.velox.ai.ui.settings.SettingsDataPage
import com.velox.ai.ui.settings.SettingsGatewayPage
import com.velox.ai.ui.settings.SettingsInstructionsPage
import com.velox.ai.ui.settings.SettingsPersonalisationPage
import com.velox.ai.ui.settings.SettingsMascotPage
import com.velox.ai.ui.settings.SettingsMemoryPage
import com.velox.ai.ui.settings.SettingsPermissionsPage
import com.velox.ai.ui.settings.SettingsPersonaPage
import com.velox.ai.ui.settings.SettingsRoutes
import com.velox.ai.ui.settings.SettingsScreen
import com.velox.ai.ui.settings.SettingsSessionsPage
import com.velox.ai.ui.settings.SettingsVoicePage
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.haze
import dev.chrisbanes.haze.hazeChild
import com.velox.ai.ui.splash.SplashScreen
import com.velox.ai.ui.theme.VeloxTheme
import com.velox.ai.ui.voice.VoiceAgentScreen

/** Destinations. `VOICE` is a full-screen page, not a tab. */
object Route {
    const val SPLASH = "splash"
    const val MAIN = "main"
    const val HOME = "home"
    const val VOICE = "voice"      // full live dashboard (not a tab – opened from Home)
    const val CHAT = "chat"
    const val SETTINGS = "settings"
}

/** A bottom-nav tab: icon only (no visible label; the label is the accessibility description). */
private class Tab(val route: String, val label: String, val icon: ImageVector)

private val TABS = listOf(
    Tab(Route.HOME, "Home", Icons.Rounded.Home),
    Tab(Route.CHAT, "Chat", Icons.Rounded.ChatBubble),
    Tab(Route.SETTINGS, "Settings", Icons.Rounded.Settings),
)

/** Splash → main scaffold. */
@Composable
fun VeloxRoot() {
    val nav = rememberNavController()
    NavHost(
        navController = nav,
        startDestination = Route.SPLASH,
        enterTransition = { fadeIn(tween(500)) },
        exitTransition = { fadeOut(tween(500)) },
    ) {
        composable(Route.SPLASH) {
            SplashScreen(onFinished = {
                nav.navigate(Route.MAIN) { popUpTo(Route.SPLASH) { inclusive = true } }
            })
        }
        composable(Route.MAIN) { MainScaffold() }
    }
}

/**
 * Hosts the three tabs (Home, Chat, Settings), the full-screen voice dashboard and the floating
 * liquid-glass pill navigation. One ambient background is drawn behind every destination so tab
 * switches never flash.
 */
@Composable
fun MainScaffold(mascotVm: MascotViewModel = hiltViewModel()) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val currentRoute = entry?.destination?.route ?: Route.HOME
    val onTab = TABS.any { it.route == currentRoute }       // settings sub-pages hide the pill
    // Shared by the page content (haze source) and the nav pill (haze child) → real backdrop blur.
    val hazeState = remember { HazeState() }

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (onTab) FloatingGlassNavBar(selected = currentRoute, onSelect = { nav.navigateTab(it) }, hazeState = hazeState)
        },
    ) { padding ->
        // When the keyboard is open the Scaffold's bottom padding (nav pill) must not
        // stack with the IME inset, otherwise the input bar floats above the keyboard.
        val density = LocalDensity.current
        val imeVisible = WindowInsets.ime.getBottom(density) > 0
        Box(
            Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding(), bottom = if (imeVisible) 0.dp else padding.calculateBottomPadding())
                .imePadding()
                .haze(hazeState),
        ) {
            VeloxBackground()
            NavHost(
                navController = nav,
                startDestination = Route.HOME,
                enterTransition = { fadeIn(tween(220)) + slideInVertically(tween(260)) { it / 24 } },
                exitTransition = { fadeOut(tween(160)) },
                popEnterTransition = { fadeIn(tween(220)) },
                popExitTransition = { fadeOut(tween(160)) + slideOutVertically(tween(220)) { it / 24 } },
            ) {
                composable(Route.HOME) {
                    HomeScreen(
                        onOpenChat = { nav.navigateTab(Route.CHAT) },
                        onOpenSettings = { nav.navigateTab(Route.SETTINGS) },
                        onOpenVoice = { nav.navigate(Route.VOICE) },
                    )
                }
                composable(Route.VOICE) {
                    VoiceAgentScreen(
                        onOpenSettings = { nav.navigateTab(Route.SETTINGS) },
                        onOpenChat = { nav.navigateTab(Route.CHAT) },
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(Route.CHAT) { ChatScreen() }
                composable(Route.SETTINGS) { SettingsScreen(onOpen = { nav.navigate(it) { launchSingleTop = true } }) }
                // Settings sub-pages: one destination per area, each with its own back stack entry.
                composable(SettingsRoutes.API) { SettingsApiPage(onBack = { nav.popBackStack() }, onOpenGateway = { nav.navigate(SettingsRoutes.GATEWAY) { launchSingleTop = true } }) }
                composable(SettingsRoutes.GATEWAY) { SettingsGatewayPage(onBack = { nav.popBackStack() }) }
                composable(SettingsRoutes.PERSONALISATION) { SettingsPersonalisationPage(onBack = { nav.popBackStack() }) }
                composable(SettingsRoutes.INSTRUCTIONS) { SettingsInstructionsPage(onBack = { nav.popBackStack() }) }
                composable(SettingsRoutes.VOICE) { SettingsVoicePage(onBack = { nav.popBackStack() }, onOpenSessions = { nav.navigate(SettingsRoutes.SESSIONS) }) }
                composable(SettingsRoutes.SESSIONS) { SettingsSessionsPage(onBack = { nav.popBackStack() }) }
                composable(SettingsRoutes.MASCOT) { SettingsMascotPage(onBack = { nav.popBackStack() }) }
                composable(SettingsRoutes.PERSONA) {
                    SettingsPersonaPage(
                        onBack = { nav.popBackStack() },
                        onOpenInstructions = { nav.navigate(SettingsRoutes.INSTRUCTIONS) { launchSingleTop = true } },
                        onOpenPersonalisation = { nav.navigate(SettingsRoutes.PERSONALISATION) { launchSingleTop = true } },
                    )
                }
                composable(SettingsRoutes.PERMISSIONS) { SettingsPermissionsPage(onBack = { nav.popBackStack() }) }
                composable(SettingsRoutes.APPEARANCE) { SettingsAppearancePage(onBack = { nav.popBackStack() }) }
                composable(SettingsRoutes.DASHBOARD) { SettingsDashboardPage(onBack = { nav.popBackStack() }) }
                composable(SettingsRoutes.DATA) { SettingsDataPage(onBack = { nav.popBackStack() }) }
                composable(SettingsRoutes.MEMORY) { SettingsMemoryPage(onBack = { nav.popBackStack() }) }
                composable(SettingsRoutes.ABOUT) { SettingsAboutPage(onBack = { nav.popBackStack() }) }
            }

            /* ── in-app speaking bubble + safety confirmation card (above every tab) ── */
            val mascotVisible by mascotVm.visible.collectAsState()
            val mood by mascotVm.mood.collectAsState()
            val level by mascotVm.level.collectAsState()
            val pending by mascotVm.pending.collectAsState()
            val ms by mascotVm.settings.collectAsState()
            val buttons = remember(ms.mascotButtons) { ms.mascotButtons.split(',').map { it.trim() }.toSet() }
            FloatingMascotBubble(
                visible = mascotVisible && pending == null,
                mood = mood,
                level = level,
                faceColor = ms.mascotFaceColor,
                accentColor = ms.mascotAccentColor,
                opacity = ms.mascotOpacity,
                scale = ms.mascotScale,
                customPath = ms.mascotImagePath.takeIf { ms.mascotStyle == com.velox.ai.service.MascotStyle.CUSTOM || ms.mascotStyle == com.velox.ai.service.MascotStyle.VIDEO },
                customIsVideo = ms.mascotStyle == com.velox.ai.service.MascotStyle.VIDEO,
                buttons = buttons,
                edgePeek = ms.mascotEdgePeek,
                onClose = mascotVm::stop,
                onMic = { nav.navigate(Route.VOICE) },
                onOpenApp = null,
            )
            AnimatedVisibility(
                visible = pending != null,
                enter = fadeIn(tween(200)),
                exit = fadeOut(tween(150)),
                modifier = Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = 108.dp),
            ) {
                pending?.let { p ->
                    ConfirmCard(p.title, p.question, p.stage, detail = p.detail, onYes = { mascotVm.answer(true) }, onNo = { mascotVm.answer(false) })
                }
            }
        }
    }
}

private fun NavHostController.navigateTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/* ───────────────────────── Liquid-glass bottom navigation ───────────────────────── */

/** Geometry of the pill so the items can align to the same values. */
private val NavBarHeight = 72.dp
private val NavBarCorner = 36.dp
private val NavItemSize = 52.dp

/**
 * Bottom navigation rendered as a floating liquid-glass pill: the page behind it is blurred
 * softly (haze backdrop) and lightly tinted, with one thin rim and a single specular line.
 * Icons only – no text labels, every icon is always visible; the selected one sits on a
 * gradient "blob" that pops in (the liquid feel). No heavy shadow, no 3D.
 */
@Composable
fun FloatingGlassNavBar(selected: String, onSelect: (String) -> Unit, hazeState: HazeState? = null) {
    val ext = VeloxTheme.extended
    val dark = ext.dark
    val glassTint = if (dark) ext.glass else Color.White
    val fill = Brush.verticalGradient(
        if (dark) listOf(ext.glass.copy(alpha = 0.40f), ext.glassAlt.copy(alpha = 0.36f))
        else listOf(Color.White.copy(alpha = 0.55f), ext.glassAlt.copy(alpha = 0.40f), Color.White.copy(alpha = 0.50f)),
    )
    val rim = if (dark) {
        Brush.horizontalGradient(listOf(ext.accent.copy(alpha = 0.45f), ext.accentAlt.copy(alpha = 0.3f), ext.accent.copy(alpha = 0.45f)))
    } else {
        Brush.horizontalGradient(listOf(Color.White.copy(alpha = 0.9f), ext.accentAlt.copy(alpha = 0.35f), Color.White.copy(alpha = 0.9f)))
    }

    Box(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 28.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(NavBarHeight)
                .shadow(6.dp, RoundedCornerShape(NavBarCorner), clip = false, ambientColor = ext.accent.copy(alpha = 0.10f), spotColor = ext.accent.copy(alpha = 0.10f))
                .clip(RoundedCornerShape(NavBarCorner))
                .then(
                    if (hazeState != null) Modifier.hazeChild(hazeState) {
                        blurRadius = 22.dp
                        tints = listOf(HazeTint(glassTint.copy(alpha = if (dark) 0.42f else 0.50f)))
                        fallbackTint = HazeTint(glassTint.copy(alpha = if (dark) 0.70f else 0.78f))
                        noiseFactor = 0.06f
                        inputScale = HazeInputScale.Auto
                    } else Modifier.background(fill),      // no haze state → plain frosted fill
                )
                .drawBehind {
                    val r = NavBarCorner.toPx()
                    // gradient rim
                    drawRoundRect(brush = rim, cornerRadius = CornerRadius(r), style = Stroke(width = 1.dp.toPx()))
                    // specular top highlight – the "liquid glass" cue
                    drawLine(
                        brush = Brush.horizontalGradient(
                            listOf(Color.Transparent, Color.White.copy(alpha = if (dark) 0.14f else 0.95f), Color.Transparent),
                            startX = r, endX = size.width - r,
                        ),
                        start = Offset(r, 0.75.dp.toPx()),
                        end = Offset(size.width - r, 0.75.dp.toPx()),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TABS.forEach { tab ->
                NavItem(
                    tab = tab,
                    selected = tab.route == selected,
                    modifier = Modifier.weight(1f),
                    onClick = { onSelect(tab.route) },
                )
            }
        }
    }
}

/**
 * One icon-only tab. The selected icon gets a gradient blob (slightly larger, bouncy) with a
 * white glyph and a faint outer glow; unselected icons are muted but keep a soft touch target.
 */
@Composable
private fun NavItem(tab: Tab, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val ext = VeloxTheme.extended
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // The blob keeps ONE size; selection animates its scale + alpha (pop in / fade out) instead of
    // resizing the container – so icons never jump or get clipped.
    val blob by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "navBlob",
    )
    val iconScale = remember { Animatable(1f) }
    LaunchedEffect(selected) {
        if (selected) { iconScale.snapTo(0.72f); iconScale.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessMediumLow)) }
        else iconScale.snapTo(1f)
    }
    val tint by animateColorAsState(
        targetValue = if (selected) Color.White else scheme.onSurfaceVariant.copy(alpha = 0.85f),
        animationSpec = tween(220),
        label = "navTint",
    )

    // The whole 52 dp cell is the touch target; the blob below is decoration only, so the icon
    // is never hidden by the blob's fade ( bug: unselected icons had alpha 0).
    Box(
        modifier = modifier.height(NavItemSize).clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(NavItemSize - 8.dp)
                .graphicsLayer {
                    // gentle "liquid" squash while pressing, pop-in while selecting
                    val p = if (pressed) 0.92f else 1f
                    scaleX = p * (0.7f + 0.3f * blob)
                    scaleY = p * (0.7f + 0.3f * blob)
                    alpha = blob
                }
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(ext.gradientButtonStart, ext.gradientButtonEnd))),
            contentAlignment = Alignment.Center,
        ) {
            // specular highlight on the selected blob
            if (selected) {
                Box(
                    Modifier
                        .fillMaxWidth(0.6f)
                        .height(6.dp)
                        .align(Alignment.TopCenter)
                        .padding(top = 3.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.55f), Color.Transparent))),
                )
            }
        }
        Icon(
            tab.icon,
            contentDescription = tab.label,
            tint = tint,
            modifier = Modifier.size(23.dp).graphicsLayer { scaleX = iconScale.value; scaleY = iconScale.value },
        )
    }
}
