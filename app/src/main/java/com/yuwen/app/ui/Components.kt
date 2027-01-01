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
import androidx.compose.ui.platform.LocalDensity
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
        val dens = LocalDensity.current.density
        val blurPx = (s.glassBlur * (0.4f + 0.6f * strength)).coerceIn(0f, 40f) * dens
        val refH = (s.glassRefraction * 0.95f * (0.3f + 0.7f * strength)).coerceIn(0f, 75f) * dens
        val refA = (s.glassRefraction * 1.35f * (0.3f + 0.7f * strength)).coerceIn(0f, 100f) * dens
        val barAlpha = (tintAlphaOverride ?: if (p.isDark) (s.glassTintAlpha * 0.85f + 0.15f) else s.glassTintAlpha).coerceIn(0.03f, 0.95f)
        val edgeW = (0.6f + (s.glassRefraction / 60f).coerceIn(0f, 1f) * 1.4f * strength).dp
        val edgeColor = if (p.isDark) Color(0x4AFFFFFF) else Color(0xFFB8CCE4).copy(alpha = 0.75f)
        var m = this.drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                if (blurPx > 0.5f) blur(blurPx)
                if (refH > 0.5f || refA > 0.5f) {
                    lens(refractionHeight = refH, refractionAmount = refA, depthEffect = s.glassDepth, chromaticAberration = s.glassChromatic)
                }
            },
            highlight = { Highlight.Default.copy(alpha = 0f) },
            shadow = { Shadow(radius = 0.dp, offset = DpOffset(0.dp, 0.dp), color = Color.Transparent) },
            onDrawSurface = { drawRect(baseTint.copy(alpha = barAlpha)) }
        )
        if (edgeW > 0.dp) m = m.border(edgeW, edgeColor, shape)
        return m
    }

    // Local glass on solid canvas: zero Modifier.shadow (prevents shadow bleed through translucent fill),
    // uniform interior fill driven linearly by glassTintAlpha, prism rim width driven by glassRefraction.
    if (strength < 0.03f) {
        return this
            .background(p.surface.copy(alpha = 1f), shape)
            .border(0.8.dp, p.hairline, shape)
    }
    val bodyColor = tint ?: (if (p.isDark) p.glassTint else Color(0xFFD8E6F8))
    val fillAlpha = when {
        tintAlphaOverride != null -> tintAlphaOverride.coerceIn(0f, 1f)
        isBubble -> (0.78f + s.glassTintAlpha * 0.18f).coerceIn(0.7f, 0.96f)
        tint != null -> (s.glassTintAlpha * 0.9f).coerceIn(0.2f, 0.92f)
        else -> (s.glassTintAlpha * 0.64f).coerceIn(0.03f, 0.85f)
    }
    val rimW = (0.55f + (s.glassRefraction / 60f).coerceIn(0f, 1f) * 1.8f * strength).dp
    val rimBrush = if (p.isDark) {
        Brush.linearGradient(listOf(Color(0x38FFFFFF), Color(0x1AFFFFFF), Color(0x30FFFFFF)))
    } else {
        Brush.linearGradient(listOf(Color(0x8EB8CCE4), Color(0x74D6E2F2), Color(0x8EA8C2E0)))
    }
    return this
        .background(bodyColor.copy(alpha = fillAlpha), shape)
        .border(rimW, rimBrush, shape)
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
            modifier = Modifier
                .fillMaxWidth()
                .background(if (p.isDark) Color(0xFF242429) else Color(0xFFF3F6FB), RoundedCornerShape(14.dp))
                .border(0.8.dp, if (p.isDark) Color(0xFF34343C) else Color(0xFFE1E8F2), RoundedCornerShape(14.dp)),
            placeholder = { if (placeholder.isNotBlank()) Text(placeholder, color = p.faint, fontSize = 13.sp) },
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = keyboardOptions,
            shape = RoundedCornerShape(14.dp),
            textStyle = LocalTextStyle.current.copy(color = p.ink, fontSize = 14.sp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = if (p.isDark) Color(0xFF242429) else Color(0xFFF3F6FB),
                unfocusedContainerColor = if (p.isDark) Color(0xFF242429) else Color(0xFFF3F6FB),
                disabledContainerColor = if (p.isDark) Color(0xFF242429) else Color(0xFFF3F6FB),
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
                .yuwenGlass(headBg, RoundedCornerShape(24.dp), tint = p.surface, tintAlphaOverride = null, shadowRadius = 0.dp, refractBackdrop = true)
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
            .yuwenGlass(LocalBackdrop.current, RoundedCornerShape(12.dp), tint = if (p.isDark) p.surface else Color(0xFFE4ECF7), tintAlphaOverride = 0.55f, shadowRadius = 0.dp)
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
