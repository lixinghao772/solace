package com.yuwen.app.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.yuwen.app.data.SettingsRepo

private data class TabSpec(val route: String, val label: String, val icon: ImageVector)

private val BOTTOM_TABS = listOf(
    TabSpec("tab_roles", "角色", Icons.Rounded.Person),
    TabSpec("tab_import", "导入", Icons.Rounded.UploadFile),
    TabSpec("tab_music", "听歌", Icons.Rounded.MusicNote),
    TabSpec("tab_me", "我的", Icons.Rounded.Settings)
)

@Composable
fun AppRoot() {
    val s = SettingsRepo.settings.value
    val sysDark = isSystemInDarkTheme()
    val basePalette = if (s.followSystemTheme) {
        PALETTES[if (sysDark) 1 else 0]
    } else {
        PALETTES.getOrElse(s.themeIndex.coerceIn(0, PALETTES.lastIndex)) { PALETTES[0] }
    }
    val palette = animatedPalette(basePalette)

    val view = LocalView.current
    LaunchedEffect(palette.isDark) {
        if (!view.isInEditMode) {
            (view.context as? Activity)?.window?.let { w ->
                w.statusBarColor = android.graphics.Color.TRANSPARENT
                w.navigationBarColor = android.graphics.Color.TRANSPARENT
                val ctrl = WindowCompat.getInsetsController(w, view)
                ctrl.isAppearanceLightStatusBars = !palette.isDark
                ctrl.isAppearanceLightNavigationBars = !palette.isDark
            }
        }
    }

    val m3Scheme = androidx.compose.runtime.remember(palette) {
        val base = if (palette.isDark) androidx.compose.material3.darkColorScheme() else androidx.compose.material3.lightColorScheme()
        base.copy(
            primary = palette.ink, onPrimary = if (palette.isDark) Color(0xFF111114) else Color.White,
            primaryContainer = palette.accentSoft, onPrimaryContainer = palette.ink,
            secondary = palette.ink, onSecondary = if (palette.isDark) Color(0xFF111114) else Color.White,
            background = Color.Transparent, onBackground = palette.ink,
            surface = palette.surface, onSurface = palette.ink,
            surfaceVariant = palette.accentSoft, onSurfaceVariant = palette.sub,
            surfaceContainer = palette.surface, surfaceContainerHigh = palette.surface, surfaceContainerLow = palette.surface,
            surfaceContainerHighest = palette.accentSoft,
            surfaceTint = Color.Transparent,
            outline = palette.hairline, outlineVariant = palette.hairline,
            error = palette.warningInk
        )
    }
    androidx.compose.material3.MaterialTheme(colorScheme = m3Scheme) {
    CompositionLocalProvider(LocalPalette provides palette) {
        val bgBackdrop = rememberLayerBackdrop()
        val contentBackdrop = rememberLayerBackdrop()
        val dockBackdrop = rememberCombinedBackdrop(bgBackdrop, contentBackdrop)
        val current = Nav.current
        var showCreate by remember { mutableStateOf(false) }

        BackHandler(enabled = current.name != "tab_roles" || Nav.stack.size > 1) {
            if (!Nav.back()) Nav.tab("tab_roles")
        }

        // 冷启动纯文字开屏：solace.（句点蓝色），无动漫形象
        val ctx = LocalView.current.context
        val debugSplashP = remember {
            if (com.yuwen.app.BuildConfig.DEBUG) {
                val v = ctx.getSharedPreferences("solace_debug", 0).getFloat("splash_p", -1f)
                val intentVal = try { (ctx as? android.app.Activity)?.intent?.getFloatExtra("debug_splash_progress", -1f) ?: -1f } catch (_: Exception) { -1f }
                if (intentVal >= 0f) intentVal else v
            } else -1f
        }
        var showSplash by remember { mutableStateOf(true) }


        Box(modifier = Modifier.fillMaxSize().background(if (showSplash) Color.White else palette.canvas)) {
            run {
            // Layer A：全局壁纸/柔光底纹，供页面卡片折射采样
            Box(modifier = Modifier.fillMaxSize().layerBackdrop(bgBackdrop)) {
                AmbientBackground(settings = s, p = palette)
            }

            // Layer B：页面与悬浮玻璃组件
            Box(modifier = Modifier.fillMaxSize().imePadding()) {
                CompositionLocalProvider(LocalBackdrop provides bgBackdrop) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        // 内容流容器：统一录制进 contentBackdrop，底栏 Dock 与聊天顶底栏可折射正在滚过的文字和卡片
                        Box(modifier = Modifier.fillMaxSize().let { m -> if (s.onboardDone && current.name.startsWith("tab_")) m.layerBackdrop(contentBackdrop) else m }) {
                            if (!s.onboardDone) {
                                ApiSetupScreen(onBack = null)
                            } else {
                                AnimatedContent(
                                    targetState = current,
                                    transitionSpec = {
                                        val dir = Nav.direction
                                        when {
                                            dir == 0 -> {
                                                (fadeIn(tween(240, easing = LinearOutSlowInEasing)) + scaleIn(initialScale = 0.985f, animationSpec = tween(260, easing = FastOutSlowInEasing)))
                                                    .togetherWith(fadeOut(tween(170)) + scaleOut(targetScale = 1.012f, animationSpec = tween(190)))
                                            }
                                            dir > 0 -> {
                                                (slideInHorizontally(spring(dampingRatio = 0.92f, stiffness = 460f)) { (it * 0.28f).toInt() } + fadeIn(tween(240)))
                                                    .togetherWith(slideOutHorizontally(spring(dampingRatio = 0.94f, stiffness = 420f)) { (-it * 0.14f).toInt() } + fadeOut(tween(220)))
                                            }
                                            else -> {
                                                (slideInHorizontally(spring(dampingRatio = 0.92f, stiffness = 460f)) { (-it * 0.22f).toInt() } + fadeIn(tween(240)))
                                                    .togetherWith(slideOutHorizontally(spring(dampingRatio = 0.94f, stiffness = 420f)) { (it * 0.28f).toInt() } + fadeOut(tween(210)))
                                            }
                                        }
                                    },
                                    label = "routeTransition"
                                ) { route ->
                                    when (route.name) {
                                        "tab_roles" -> RolesTabContent(onOpenCreate = { showCreate = true })
                                        "tab_import" -> ImportTabContent(onOpenCreate = { showCreate = true })
                                        "tab_music" -> MusicTabContent(onOpenWatch = { Nav.go("watch") })
                                        "tab_me" -> MeTabContent()
                                        "chat" -> ChatScreen(charId = route.arg, onBack = { Nav.back() })
                                        "char_detail" -> CharacterDetailScreen(charId = route.arg, onBack = { Nav.back() })
                                        "memory" -> MemoryScreen(charId = route.arg, onBack = { Nav.back() })
                                        "voice" -> VoiceStudioScreen(charId = route.arg, onBack = { Nav.back() })
                                        "learn" -> LearnScreen(charId = route.arg)
                                        "api" -> ApiSetupScreen(onBack = { Nav.back() })
                                        "glass" -> GlassLabScreen(onBack = { Nav.back() })
                                        "autoreply" -> AutoReplyScreen(onBack = { Nav.back() })
                                        "watch" -> WatchScreen(onBack = { Nav.back() })
                                        "pcguide" -> PcGuideScreen(onBack = { Nav.back() })
                                        "splash_preview" -> SplashPreviewScreen(onBack = { Nav.back() })
                                        "stickers" -> StickerScreen(onBack = { Nav.back() })
                                        "world_book" -> WorldBookScreen(charId = route.arg, onBack = { Nav.back() })
                                        "diary" -> DiaryScreen(charId = route.arg, onBack = { Nav.back() })
                                        "card_edit" -> CardEditScreen(charId = route.arg, onBack = { Nav.back() })
                                        else -> RolesTabContent(onOpenCreate = { showCreate = true })
                                    }
                                }
                            }
                        }

                        if (s.onboardDone && current.name.startsWith("tab_")) {
                            BottomGlassBar(
                                currentRoute = current.name,
                                dockBackdrop = dockBackdrop,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .navigationBarsPadding()
                                    .padding(horizontal = 22.dp, vertical = 12.dp)
                            )
                        }

                        val toast by SettingsRepo.toastMessage
                        AnimatedVisibility(
                            visible = toast != null,
                            modifier = Modifier.align(if (current.name.startsWith("tab_")) Alignment.BottomCenter else Alignment.TopCenter),
                            enter = fadeIn(tween(180)) + slideInVertically(spring(0.85f, 420f)) { if (current.name.startsWith("tab_")) it / 3 else -it / 3 },
                            exit = fadeOut(tween(160))
                        ) {
                            LaunchedEffect(toast) {
                                kotlinx.coroutines.delay(3000)
                                SettingsRepo.toastMessage.value = null
                            }
                            GlassSurface(
                                modifier = Modifier
                                    .then(if (current.name.startsWith("tab_")) Modifier.navigationBarsPadding().padding(bottom = 96.dp) else Modifier.statusBarsPadding().padding(top = 14.dp))
                                    .padding(horizontal = 32.dp),
                                shape = RoundedCornerShape(22.dp),
                                tint = p_inkTint(palette),
                                tintAlphaOverride = 0.88f,
                                backdropOverride = dockBackdrop
                            ) {
                                Text(toast.orEmpty(), color = if (palette.isDark) Color.Black else Color.White, fontSize = 12.5.sp)
                            }
                        }

                        val shareText by SettingsRepo.pendingShareText
                        if (shareText != null) {
                            val chars = SettingsRepo.characters.value
                            AlertDialog(
                                onDismissRequest = { SettingsRepo.pendingShareText.value = null },
                                title = { Text("发送到 solace") },
                                text = {
                                    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            shareText.orEmpty().take(120),
                                            fontSize = 12.sp,
                                            color = palette.sub,
                                            maxLines = 3
                                        )
                                        Spacer(Modifier.height(8.dp))
                                        if (chars.isEmpty()) {
                                            Text("还没有角色，先创建一个再聊", fontSize = 13.sp, color = palette.sub)
                                        } else {
                                            chars.forEach { c ->
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(RoundedCornerShape(12.dp))
                                                        .clickable {
                                                            val txt = shareText.orEmpty()
                                                            SettingsRepo.pendingShareText.value = null
                                                            SettingsRepo.pendingDraft.value = c.id to txt
                                                            Nav.go("chat", c.id)
                                                        }
                                                        .padding(horizontal = 10.dp, vertical = 11.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(c.name, fontSize = 15.sp, color = palette.ink)
                                                }
                                            }
                                        }
                                    }
                                },
                                confirmButton = {
                                    TextButton(onClick = { showCreate = true; SettingsRepo.pendingShareText.value = null }) {
                                        Text("新建角色")
                                    }
                                },
                                dismissButton = {
                                    TextButton(onClick = { SettingsRepo.pendingShareText.value = null }) { Text("取消") }
                                }
                            )
                        }

                        if (showCreate) {
                            CreateCharacterDialog(
                                onDismiss = { showCreate = false },
                                onCreated = { c, goImport ->
                                    showCreate = false
                                    SettingsRepo.targetCharForImport.value = c.id
                                    if (goImport) Nav.tab("tab_import") else Nav.go("chat", c.id)
                                }
                            )
                        }
                    }
                }
            }

            }

            if (showSplash) {
                SolaceSplashOverlay(
                    fixedProgress = if (debugSplashP >= 0f) debugSplashP else null,
                    onFinished = { showSplash = false }
                )
            }
        }
    }
    }
}

private fun p_inkTint(p: YuwenPalette) = if (p.isDark) Color(0xFFF5F5F7) else Color(0xFF111114)

@Composable
private fun BottomGlassBar(currentRoute: String, dockBackdrop: com.kyant.backdrop.Backdrop, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val selectedIndex = BOTTOM_TABS.indexOfFirst { it.route == currentRoute }.coerceAtLeast(0)
    val barShape = RoundedCornerShape(34.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(70.dp)
            .yuwenGlass(dockBackdrop, barShape, tint = p.surface, tintAlphaOverride = null, shadowRadius = 0.dp, refractBackdrop = true)
            .padding(horizontal = 6.dp, vertical = 6.dp)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val segW = (maxWidth) / BOTTOM_TABS.size
            val indX by animateDpAsState(
                targetValue = segW * selectedIndex,
                animationSpec = spring(dampingRatio = 0.76f, stiffness = 420f),
                label = "dockPillX"
            )
            // 液态玻璃滑块透镜
            Box(
                modifier = Modifier
                    .offset(x = indX)
                    .width(segW)
                    .fillMaxHeight()
                    .padding(horizontal = 6.dp, vertical = 3.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(if (p.isDark) Color(0x24FFFFFF) else Color(0x146E93C8))
            )
            Row(modifier = Modifier.fillMaxSize()) {
                BOTTOM_TABS.forEachIndexed { idx, tab ->
                    val selected = idx == selectedIndex
                    val tint by animateColorAsState(if (selected) p.ink else p.sub, tween(220), label = "tabTint")
                    val scale by animateFloatAsState(if (selected) 1.06f else 1f, spring(dampingRatio = 0.58f, stiffness = 520f), label = "tabScale")
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(28.dp))
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                                if (!selected) Nav.tab(tab.route)
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            tab.icon, contentDescription = tab.label,
                            tint = tint,
                            modifier = Modifier.size(21.dp).graphicsLayer { scaleX = scale; scaleY = scale }
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(tab.label, fontSize = 11.sp, color = tint, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
                    }
                }
            }
        }
    }
}
