package com.yuwen.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

@Immutable
data class YuwenPalette(
    val name: String,
    val canvas: Color,
    val surface: Color,
    val glassTint: Color,
    val ink: Color,
    val sub: Color,
    val faint: Color,
    val accent: Color,
    val accentSoft: Color,
    val hairline: Color,
    val userBubble: Color,
    val userInk: Color,
    val taBubble: Color,
    val warningBg: Color,
    val warningInk: Color,
    val isDark: Boolean
)

val PALETTES = listOf(
    YuwenPalette(
        name = "Ins 浅灰白",
        canvas = Color(0xFFF2F2F5), surface = Color(0xFFFFFFFF), glassTint = Color(0xFFFFFFFF),
        ink = Color(0xFF111114), sub = Color(0xFF73737B), faint = Color(0xFFA8A8B0),
        accent = Color(0xFF111114), accentSoft = Color(0xFFECECEF),
        hairline = Color(0xFFE5E5EA), userBubble = Color(0xFFE8E8EE), userInk = Color(0xFF111114),
        taBubble = Color(0xFFFFFFFF), warningBg = Color(0xFFFDEBEC), warningInk = Color(0xFFC93B3B), isDark = false
    ),
    YuwenPalette(
        name = "纯黑深色",
        canvas = Color(0xFF000000), surface = Color(0xFF1C1C1E), glassTint = Color(0xFF1C1C1E),
        ink = Color(0xFFF5F5F7), sub = Color(0xFF98989F), faint = Color(0xFF636366),
        accent = Color(0xFFF5F5F7), accentSoft = Color(0xFF262628),
        hairline = Color(0xFF2C2C2E), userBubble = Color(0xFFECECF1), userInk = Color(0xFF111114),
        taBubble = Color(0xFF1C1C1E), warningBg = Color(0xFF2D1B1D), warningInk = Color(0xFFFF9E96), isDark = true
    ),
    YuwenPalette(
        name = "纯白极简",
        canvas = Color(0xFFFFFFFF), surface = Color(0xFFF7F7F9), glassTint = Color(0xFFFFFFFF),
        ink = Color(0xFF111114), sub = Color(0xFF73737B), faint = Color(0xFFA8A8B0),
        accent = Color(0xFF111114), accentSoft = Color(0xFFEFEFF3),
        hairline = Color(0xFFEDEDF0), userBubble = Color(0xFFEFEFf2), userInk = Color(0xFF111114),
        taBubble = Color(0xFFF7F7F9), warningBg = Color(0xFFFDEBEC), warningInk = Color(0xFFC93B3B), isDark = false
    ),
    YuwenPalette(
        name = "石墨灰黑",
        canvas = Color(0xFF121214), surface = Color(0xFF1E1E22), glassTint = Color(0xFF2A2A30),
        ink = Color(0xFFF2F2F5), sub = Color(0xFF9A9AA2), faint = Color(0xFF66666E),
        accent = Color(0xFFF2F2F5), accentSoft = Color(0xFF2A2A2E),
        hairline = Color(0xFF2E2E34), userBubble = Color(0xFF2E2E34), userInk = Color(0xFFFFFFFF),
        taBubble = Color(0xFF1E1E22), warningBg = Color(0xFF2D1B1D), warningInk = Color(0xFFFF9E96), isDark = true
    )
)

val LocalPalette = staticCompositionLocalOf { PALETTES[0] }

@Composable
fun animatedPalette(target: YuwenPalette): YuwenPalette {
    val spec = tween<androidx.compose.ui.graphics.Color>(520, easing = FastOutSlowInEasing)
    return YuwenPalette(
        name = target.name,
        canvas = animateColorAsState(target.canvas, spec, label = "p_canvas").value,
        surface = animateColorAsState(target.surface, spec, label = "p_surface").value,
        glassTint = animateColorAsState(target.glassTint, spec, label = "p_gt").value,
        ink = animateColorAsState(target.ink, spec, label = "p_ink").value,
        sub = animateColorAsState(target.sub, spec, label = "p_sub").value,
        faint = animateColorAsState(target.faint, spec, label = "p_faint").value,
        accent = animateColorAsState(target.accent, spec, label = "p_accent").value,
        accentSoft = animateColorAsState(target.accentSoft, spec, label = "p_as").value,
        hairline = animateColorAsState(target.hairline, spec, label = "p_hl").value,
        userBubble = animateColorAsState(target.userBubble, spec, label = "p_ub").value,
        userInk = animateColorAsState(target.userInk, spec, label = "p_ui").value,
        taBubble = animateColorAsState(target.taBubble, spec, label = "p_tb").value,
        warningBg = animateColorAsState(target.warningBg, spec, label = "p_wb").value,
        warningInk = animateColorAsState(target.warningInk, spec, label = "p_wi").value,
        isDark = target.isDark
    )
}

object YuwenType {
    val Serif = FontFamily.SansSerif
    val Sans = FontFamily.SansSerif
    val Mono = FontFamily.Monospace
}

val AVATAR_COLORS = listOf(
    Color(0xFF3C4048), Color(0xFF7A828E), Color(0xFF5B6472), Color(0xFF949AA4),
    Color(0xFF464B55), Color(0xFF6C727E), Color(0xFF2F333A)
)
