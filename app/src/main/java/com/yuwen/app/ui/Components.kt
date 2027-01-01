package com.yuwen.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.yuwen.app.data.SettingsRepo

val LocalBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/** 大面纯色纸底 + 极淡纸纹颗粒，彻底避开蓝紫渐变“AI 味”。 */
@Composable
fun PaperBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val p = LocalPalette.current
    val grain = SettingsRepo.settings.value.paperGrain
    Box(modifier = modifier.fillMaxSize().background(p.canvas)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(p.canvas)
            if (grain) {
                var seed = 1234567L
                fun rnd(): Float { seed = (seed * 1103515245 + 12345) and 0x7fffffff; return seed.toFloat() / 0x7fffffff }
                val alpha = if (p.isDark) 0.045f else 0.032f
                val c = if (p.isDark) Color.White else Color(0xFF4B4235)
                for (i in 0 until 900) {
                    val x = rnd() * size.width; val y = rnd() * size.height
                    drawCircle(c.copy(alpha = alpha * (0.5f + rnd())), radius = 0.6f + rnd() * 0.9f, center = Offset(x, y))
                }
            }
        }
        content()
    }
}

@Composable
fun Modifier.yuwenGlass(
    backdrop: Backdrop?,
    shape: Shape,
    tint: Color? = null,
    tintAlphaOverride: Float? = null,
    shadowRadius: Dp = 16.dp,
    highlightBoost: Float = 1f,
    isBubble: Boolean = false,
    refractBackdrop: Boolean = false
): Modifier {
    val p = LocalPalette.current
    val s = SettingsRepo.settings.value
    val strength = s.glassStrength.coerceIn(0f, 1f)
    val baseTint = tint ?: p.glassTint

    if (refractBackdrop && backdrop != null && strength >= 0.03f) {
        val blurPx = (s.glassBlur * 0.5f * strength).coerceIn(0f, 8f).dp
        val refH = (s.glassRefraction * 0.28f * strength).coerceIn(4f, 18f).dp
        val refA = (s.glassRefraction * 0.38f * strength).coerceIn(6f, 28f).dp
        val barAlpha = tintAlphaOverride ?: if (p.isDark) 0.28f else 0.14f
        return this.drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                if (blurPx > 0.5.dp) blur(blurPx.toPx())
                lens(refractionHeight = refH.toPx(), refractionAmount = refA.toPx(), depthEffect = s.glassDepth, chromaticAberration = s.glassChromatic)
            },
            highlight = { Highlight.Default.copy(alpha = (0.88f * highlightBoost).coerceIn(0f, 1f)) },
            innerShadow = { InnerShadow(2.dp, DpOffset(0.dp, (-1).dp), Color.White, if (p.isDark) 0.12f else 0.22f) },
            shadow = { Shadow(radius = shadowRadius.coerceAtMost(14.dp), offset = DpOffset(0.dp, 1.5.dp), color = Color.Black.copy(alpha = if (p.isDark) 0.30f else 0.06f)) },
            onDrawSurface = { drawRect(baseTint.copy(alpha = barAlpha.coerceIn(0f, 0.92f))) }
        )
    }

    val topAlpha = when {
        tintAlphaOverride != null && tintAlphaOverride >= 0.6f -> tintAlphaOverride
        isBubble && tint != null -> lerp(0.54f, 0.78f, (1f - strength * 0.3f).coerceIn(0f, 1f))
        tintAlphaOverride != null -> (tintAlphaOverride + 0.28f).coerceIn(0.18f, 0.96f)
        else -> lerp(0.46f, 0.28f, strength).let { if (p.isDark) it + 0.08f else it }
    }
    val solidOverride = tintAlphaOverride != null && tintAlphaOverride >= 0.6f
    val midAlpha: Float = if (solidOverride) tintAlphaOverride!! else (topAlpha * 0.58f).coerceIn(0.10f, 0.9f)
    val botAlpha: Float = if (solidOverride) tintAlphaOverride!! else (topAlpha * 0.85f + s.glassTintAlpha * 0.5f).coerceIn(0.16f, 0.95f)
    val fillBrush = Brush.verticalGradient(listOf(baseTint.copy(alpha = topAlpha), baseTint.copy(alpha = midAlpha), baseTint.copy(alpha = botAlpha)))
    val rimBrush = if (p.isDark) Brush.linearGradient(
        listOf(Color.White.copy(alpha = 0.40f), Color(0xFF9CC0FF).copy(alpha = 0.22f), Color.White.copy(alpha = 0.28f))
    ) else Brush.linearGradient(
        listOf(Color.White.copy(alpha = 0.98f), Color(0xFF8EB6EC).copy(alpha = 0.76f), Color.White.copy(alpha = 0.95f), Color(0xFFE8C7D9).copy(alpha = 0.45f))
    )
    var m = this
    val sh = shadowRadius.coerceIn(0.dp, 7.dp)
    if (sh > 0.dp) m = m.shadow(sh, shape, clip = false, ambientColor = Color(0x1A0B1B34), spotColor = Color(0x240B1B34))
    return m.background(fillBrush, shape).border(if (isBubble) 0.7.dp else 0.9.dp, rimBrush, shape)
}

@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape? = null,
    tint: Color? = null,
    tintAlphaOverride: Float? = null,
    shadowRadius: Dp = 16.dp,
    onClick: (() -> Unit)? = null,
    backdropOverride: Backdrop? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    contentAlignment: Alignment = Alignment.TopStart,
    refractBackdrop: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    val s = SettingsRepo.settings.value
    val p = LocalPalette.current
    val realShape = shape ?: RoundedCornerShape(s.glassCorner.dp.coerceIn(8.dp, 40.dp))
    val backdrop = backdropOverride ?: LocalBackdrop.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && onClick != null) 0.965f else 1f, spring(dampingRatio = 0.62f, stiffness = 620f), label = "pressScale")
    var m = modifier.graphicsLayer { scaleX = scale; scaleY = scale }.yuwenGlass(backdrop, realShape, tint, tintAlphaOverride, shadowRadius, refractBackdrop = refractBackdrop)
    if (onClick != null) m = m.clickable(interactionSource = interaction, indication = null, onClick = onClick)
    Box(modifier = m.padding(contentPadding), contentAlignment = contentAlignment, content = content)
}

@Composable
fun SolidButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Boolean = true,
        shape: Shape = RoundedCornerShape(14.dp),
    small: Boolean = false
) {
    val p = LocalPalette.current
    val bg = when {
        !enabled -> p.faint.copy(alpha = 0.25f)
        accent -> p.ink
        else -> p.surface.copy(alpha = if (SettingsRepo.settings.value.glassStrength < 0.03f) 1f else 0.72f)
    }
    val fg = when {
        !enabled -> p.sub
        accent -> if (p.isDark) Color(0xFF111114) else Color.White
        else -> p.ink
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) 0.955f else 1f, spring(dampingRatio = 0.6f, stiffness = 650f), label = "btnScale")
    Box(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .then(if (accent) Modifier.clip(shape).background(bg) else Modifier.yuwenGlass(LocalBackdrop.current, shape, tint = p.surface, tintAlphaOverride = 0.14f, shadowRadius = 5.dp))
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = if (small) 13.dp else 18.dp, vertical = if (small) 9.dp else 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = fg, fontSize = if (small) 12.5.sp else 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun GlassIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    iconSize: Dp = 20.dp,
    tint: Color = LocalPalette.current.ink,
    shape: Shape = CircleShape
) {
    GlassSurface(
        modifier = modifier.size(size),
        shape = shape,
        onClick = onClick,
        contentPadding = PaddingValues(0.dp),
        contentAlignment = Alignment.Center,
        shadowRadius = 10.dp
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(iconSize))
    }
}

@Composable
fun SectionHeader(kicker: String = "", title: String, subtitle: String = "", trailing: (@Composable RowScope.() -> Unit)? = null) {
    val p = LocalPalette.current
    Column(modifier = Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(title, color = p.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp, modifier = Modifier.weight(1f))
            if (trailing != null) Row(verticalAlignment = Alignment.CenterVertically, content = trailing)
        }
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(subtitle, color = p.sub, fontSize = 12.sp, lineHeight = 18.sp)
        }
    }
}

@Composable
fun SealBadge(text: String = "余", modifier: Modifier = Modifier, size: Dp = 26.dp) {
    val p = LocalPalette.current
    Box(
        modifier = modifier.size(size).background(p.accentSoft, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = p.ink, fontSize = (size.value * 0.5f).sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun YuwenTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String = "",
    placeholder: String = "",
    modifier: Modifier = Modifier,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    isPassword: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default
) {
    val p = LocalPalette.current
    Column(modifier = modifier) {
        if (label.isNotBlank()) {
            Text(label, fontSize = 12.sp, color = p.sub, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 2.dp, bottom = 6.dp))
        }
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().then(if (SettingsRepo.settings.value.glassStrength > 0.03f) Modifier.yuwenGlass(LocalBackdrop.current, RoundedCornerShape(14.dp), tint = p.surface, tintAlphaOverride = 0.12f, shadowRadius = 3.dp) else Modifier),
            placeholder = { if (placeholder.isNotBlank()) Text(placeholder, color = p.faint, fontSize = 13.sp) },
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = keyboardOptions,
            shape = RoundedCornerShape(14.dp),
            textStyle = LocalTextStyle.current.copy(color = p.ink, fontSize = 14.sp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                disabledContainerColor = Color.Transparent,
                focusedTextColor = p.ink,
                unfocusedTextColor = p.ink,
                focusedBorderColor = Color.Transparent,
                unfocusedBorderColor = Color.Transparent,
                cursorColor = p.ink
            )
        )
    }
}

@Composable
fun InfoBanner(text: String, warning: Boolean = false, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    GlassSurface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        tint = if (warning) p.warningBg else p.glassTint,
        tintAlphaOverride = if (warning) 0.72f else 0.30f,
        contentPadding = PaddingValues(12.dp)
    ) {
        Text(text, color = if (warning) p.warningInk else p.ink, fontSize = 12.5.sp, lineHeight = 19.sp)
    }
}

@Composable
fun ToggleRow(title: String, subtitle: String = "", checked: Boolean, onChange: (Boolean) -> Unit) {
    val p = LocalPalette.current
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, color = p.ink, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, fontSize = 11.5.sp, color = p.sub, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(14.dp))
        Switch(
            modifier = Modifier.size(width = 50.dp, height = 30.dp),
            checked = checked, onCheckedChange = onChange,
            colors = ywSwitchColors()
        )
    }
}

fun lerp(start: Float, stop: Float, fraction: Float): Float = start + (stop - start) * fraction

@Composable
fun ScreenScaffold(
    title: String,
    kicker: String = "",
    onBack: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val p = LocalPalette.current
    val contentBg = com.kyant.backdrop.backdrops.rememberLayerBackdrop()
    val outerBg = LocalBackdrop.current
    val baseBg = outerBg ?: contentBg
    val headBg = rememberCombinedBackdrop(baseBg, contentBg)
    Box(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Box(modifier = Modifier.fillMaxSize().layerBackdrop(contentBg)) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Spacer(Modifier.height(68.dp))
                content()
                Spacer(Modifier.height(110.dp))
            }
        }
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .yuwenGlass(headBg, RoundedCornerShape(24.dp), tint = p.surface, tintAlphaOverride = if (p.isDark) 0.34f else 0.18f, shadowRadius = 10.dp, refractBackdrop = true)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onBack != null) {
                GlassIconButton(icon = androidx.compose.material.icons.Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回", onClick = onBack, size = 36.dp)
                Spacer(Modifier.width(10.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = p.ink, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (trailing != null) Row(content = trailing)
        }
    }
}

@Composable
fun YuwenSegmented(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val p = LocalPalette.current
    val n = options.size.coerceAtLeast(1)
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(40.dp)
            .yuwenGlass(LocalBackdrop.current, RoundedCornerShape(12.dp), tint = p.surface, tintAlphaOverride = 0.12f, shadowRadius = 4.dp)
            .padding(3.dp)
    ) {
        val segW = (maxWidth - 6.dp) / n
        val animOffset by animateDpAsState(
            targetValue = segW * selected.coerceIn(0, n - 1),
            animationSpec = spring(dampingRatio = 0.84f, stiffness = 420f),
            label = "ywSegOffset"
        )
        Box(
            modifier = Modifier
                .offset(x = animOffset)
                .width(segW)
                .fillMaxHeight()
                .clip(RoundedCornerShape(9.dp))
                .background(p.surface)
                .border(0.6.dp, p.hairline, RoundedCornerShape(9.dp))
        )
        Row(modifier = Modifier.fillMaxSize()) {
            options.forEachIndexed { i, label ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(9.dp))
                        .clickable { onSelect(i) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label,
                        color = p.ink,
                        fontSize = 13.sp,
                        fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1
                    )
                }
            }
        }
    }
}


@Composable
fun ywSwitchColors() = SwitchDefaults.colors(
    checkedTrackColor = LocalPalette.current.ink,
    checkedThumbColor = if (LocalPalette.current.isDark) Color(0xFF111114) else Color.White,
    checkedBorderColor = LocalPalette.current.ink,
    uncheckedTrackColor = if (LocalPalette.current.isDark) Color(0xFF3A3A3E) else Color(0xFFD8D8DF),
    uncheckedThumbColor = Color.White,
    uncheckedBorderColor = Color.Transparent
)
