package com.riolu.vpn.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riolu.vpn.ui.theme.LocalTokens
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.glass.GlassOptics
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.OpticalSizeValue
import dev.chrisbanes.haze.glass.hazeGlass
import kotlin.math.roundToInt

/** 底栏玻璃的全部可调参数，深浅主题各给一套；颜色只取中性灰阶 */
@Immutable
data class GlassBarTokens(
    /** 胶囊高度，不含导航栏 inset */
    val barHeight: Dp,
    /** 左右外边距，胶囊浮在内容之上 */
    val horizontalMargin: Dp,
    /** 胶囊与导航栏之间的间距 */
    val bottomMargin: Dp,
    /** 胶囊内左右内边距 */
    val contentPadding: Dp,
    val iconSize: Dp,
    val labelSize: TextUnit,
    val labelWeight: FontWeight,
    /** 选中指示器尺寸，与图标同心 */
    val indicatorWidth: Dp,
    val indicatorHeight: Dp,
    /** 垫在折射内容下的底色，纯透明玻璃取全透明 */
    val glassBackground: Color,
    /** 玻璃本体着色：把背罩内容混向这个颜色，纯透明玻璃取全透明 */
    val glassTint: Color,
    /** 选中指示器填充色 */
    val indicatorFill: Color,
    /** 深度模糊半径 */
    val blurRadius: Dp,
    /**
     * 扩散深度，0 到 1。低于 1 时材质会把未模糊的原内容按比例混回，
     * 文字仍可辨认；取 1 时内容完全扩散。
     */
    val blurDepth: Float,
    /** 折射强度，0 到 1 */
    val refractionStrength: Float,
    /** 边缘折射把背景向内的位移量，越大透镜感越强 */
    val refractionDisplacement: Dp,
    /** 折射作用的边缘高度占胶囊高度的比例 */
    val refractionHeightFraction: Float,
    /** 折射折叠强度，制造边缘被挤压的液态形态 */
    val refractionFoldStrength: Float,
    /** 顶部镜面高光强度 */
    val specularIntensity: Float,
    /** 轮廓内阴影颜色，alpha 控制强度 */
    val edgeShadow: Color,
    /** 轮廓内侧光带强度 */
    val rimHighlightIntensity: Float,
    /** 轮廓内侧光带宽度 */
    val rimHighlightWidth: Dp,
    /** 胶囊外侧描边颜色 */
    val edgeOutline: Color,
    /** 描边在上下两侧的强度，左右两侧固定为完整强度 */
    val edgeOutlineVertical: Float,
    /** 调色：对比度，-1 到 1 */
    val contrast: Float,
    /** 调色：白点，-1 到 1。深色取负值，避免暗部被整体抬亮 */
    val whitePoint: Float,
    /** 调色：色度倍率，0 到 2 */
    val chromaMultiplier: Float,
    /** 边缘环境光抬亮强度 */
    val ambientResponse: Float,
    /** 选中态图标与文字色 */
    val contentSelected: Color,
    /** 未选态图标与文字色 */
    val contentUnselected: Color,
    /** 外投影高度 */
    val shadowElevation: Dp,
    val shadowColor: Color,
    /** 指示器位移弹簧 */
    val indicatorDamping: Float,
    val indicatorStiffness: Float,
    /** 浮动操作条高度 */
    val actionHeight: Dp,
    /** 浮动操作条内左右内边距 */
    val actionPadding: Dp,
    /** 按压缩放弹簧 */
    val pressDamping: Float,
    val pressStiffness: Float,
    /** 按下瞬间图标缩到的比例 */
    val pressScale: Float,
)

/**
 * 深色主题底栏：纯透明折射。
 * 调色整体压暗并关掉环境光抬亮——底栏背后是卡片、白字和彩色标记时，
 * 不压暗就会在玻璃上浮出一层灰雾。
 */
val DarkGlassBarTokens = GlassBarTokens(
    barHeight = 52.dp,
    horizontalMargin = 16.dp,
    bottomMargin = 12.dp,
    contentPadding = 24.dp,
    iconSize = 22.dp,
    labelSize = 11.sp,
    labelWeight = FontWeight.Medium,
    indicatorWidth = 44.dp,
    indicatorHeight = 28.dp,
    glassBackground = Color.Transparent,
    glassTint = Color.Transparent,
    indicatorFill = Color.White.copy(alpha = 0.10f),
    blurRadius = 0.dp,
    blurDepth = 1f,
    refractionStrength = 1f,
    refractionDisplacement = 34.dp,
    refractionHeightFraction = 0.55f,
    refractionFoldStrength = 0.30f,
    specularIntensity = 0.38f,
    edgeShadow = Color.Black.copy(alpha = 0.14f),
    rimHighlightIntensity = 0.25f,
    rimHighlightWidth = 1.dp,
    edgeOutline = Color.Black.copy(alpha = 0.60f),
    edgeOutlineVertical = 0.10f,
    contrast = -0.45f,
    whitePoint = -0.45f,
    chromaMultiplier = 0.9f,
    ambientResponse = 0f,
    contentSelected = Color.White,
    contentUnselected = Color.White.copy(alpha = 0.55f),
    shadowElevation = 20.dp,
    shadowColor = Color.Black.copy(alpha = 0.30f),
    actionHeight = 64.dp,
    actionPadding = 8.dp,
    indicatorDamping = 0.62f,
    indicatorStiffness = 380f,
    pressDamping = 0.62f,
    pressStiffness = 380f,
    pressScale = 0.92f,
)

/**
 * 浅色主题底栏：浅色保底底，轮廓光更亮，未选色按实测对比度上调到 58%。
 */
val LightGlassBarTokens = GlassBarTokens(
    barHeight = 52.dp,
    horizontalMargin = 16.dp,
    bottomMargin = 12.dp,
    contentPadding = 24.dp,
    iconSize = 22.dp,
    labelSize = 11.sp,
    labelWeight = FontWeight.Medium,
    indicatorWidth = 44.dp,
    indicatorHeight = 28.dp,
    glassBackground = Color.Transparent,
    glassTint = Color.Transparent,
    indicatorFill = Color.Black.copy(alpha = 0.06f),
    blurRadius = 0.dp,
    blurDepth = 1f,
    refractionStrength = 1f,
    refractionDisplacement = 34.dp,
    refractionHeightFraction = 0.55f,
    refractionFoldStrength = 0.30f,
    specularIntensity = 0.52f,
    edgeShadow = Color.Black.copy(alpha = 0.14f),
    rimHighlightIntensity = 0.70f,
    rimHighlightWidth = 1.dp,
    edgeOutline = Color.Black.copy(alpha = 0.58f),
    edgeOutlineVertical = 0.42f,
    contrast = 0f,
    whitePoint = 0.55f,
    chromaMultiplier = 1.5f,
    ambientResponse = 0.08f,
    contentSelected = Color.Black.copy(alpha = 0.90f),
    contentUnselected = Color.Black.copy(alpha = 0.58f),
    shadowElevation = 12.dp,
    shadowColor = Color.Black.copy(alpha = 0.08f),
    actionHeight = 64.dp,
    actionPadding = 8.dp,
    indicatorDamping = 0.62f,
    indicatorStiffness = 380f,
    pressDamping = 0.62f,
    pressStiffness = 380f,
    pressScale = 0.92f,
)

/** 按当前主题取底栏参数 */
@Composable
fun rememberGlassBarTokens(): GlassBarTokens =
    if (LocalTokens.current.isDark) DarkGlassBarTokens else LightGlassBarTokens

/** 底栏一栏的内容 */
@Immutable
data class GlassBarItem(
    val title: String,
    val icon: ImageVector,
)

/**
 * 内容区需要为底栏预留的高度。
 * 页面把内容铺到屏幕底部，再由滚动容器在末尾留出这段高度，
 * 这样底栏背后始终有可折射的内容。
 */
val LocalBarReserve = staticCompositionLocalOf { 0.dp }

/**
 * 折射玻璃底栏。
 *
 * 胶囊浮在内容之上，对正下方区域做实时背罩采样，按轮廓做折射、深度模糊、
 * 轮廓光与内阴影。平台降级时退化为中性保底底色，描边与外投影照常绘制。
 */
@Composable
fun GlassBottomBar(
    items: List<GlassBarItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    hazeState: HazeState,
    modifier: Modifier = Modifier,
    tokens: GlassBarTokens = rememberGlassBarTokens(),
) {
    val density = LocalDensity.current
    val pill = RoundedCornerShape(tokens.barHeight / 2)
    val indicatorPx = with(density) {
        Size(tokens.indicatorWidth.toPx(), tokens.indicatorHeight.toPx())
    }

    // 图标槽在胶囊内的位置，用来让指示器与图标同心
    var capsuleOrigin by remember { mutableStateOf(Offset.Zero) }
    var slots by remember { mutableStateOf(List(items.size) { Rect.Zero }) }
    val indicator = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    var indicatorPlaced by remember { mutableStateOf(false) }

    LaunchedEffect(selectedIndex, slots) {
        val slot = slots.getOrNull(selectedIndex) ?: return@LaunchedEffect
        if (slot == Rect.Zero) return@LaunchedEffect
        val target = Offset(
            x = slot.left + (slot.width - indicatorPx.width) / 2f,
            y = slot.top + (slot.height - indicatorPx.height) / 2f,
        )
        if (!indicatorPlaced) {
            indicatorPlaced = true
            indicator.snapTo(target)
        } else {
            indicator.animateTo(
                targetValue = target,
                animationSpec = spring(
                    dampingRatio = tokens.indicatorDamping,
                    stiffness = tokens.indicatorStiffness,
                ),
            )
        }
    }

    val glassStyle = remember(tokens, pill) { glassPillStyle(tokens, pill) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = tokens.horizontalMargin)
            .navigationBarsPadding()
            .padding(bottom = tokens.bottomMargin),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(tokens.barHeight)
                .onGloballyPositioned { capsuleOrigin = it.boundsInWindow().topLeft }
                .shadow(
                    elevation = tokens.shadowElevation,
                    shape = pill,
                    clip = false,
                    ambientColor = tokens.shadowColor,
                    spotColor = tokens.shadowColor,
                )
                .clip(pill)
                .hazeGlass(
                    input = HazeInput.Backdrop(hazeState),
                    style = glassStyle,
                    // 全分辨率采样，避免大半径模糊被降采样后发糊发块
                    performanceMode = HazePerformanceMode.Quality,
                ),
        ) {
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            indicator.value.x.roundToInt(),
                            indicator.value.y.roundToInt(),
                        )
                    }
                    .size(tokens.indicatorWidth, tokens.indicatorHeight)
                    .clip(RoundedCornerShape(tokens.indicatorHeight / 2))
                    .background(tokens.indicatorFill),
            )

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = tokens.contentPadding)
                    .selectableGroup(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEachIndexed { index, item ->
                    val selected = index == selectedIndex
                    val interactionSource = remember { MutableInteractionSource() }
                    val pressed by interactionSource.collectIsPressedAsState()
                    val scale by animateFloatAsState(
                        targetValue = if (pressed) tokens.pressScale else 1f,
                        animationSpec = spring(
                            dampingRatio = tokens.pressDamping,
                            stiffness = tokens.pressStiffness,
                        ),
                        label = "iconPressScale",
                    )
                    val tint by animateColorAsState(
                        targetValue = if (selected) tokens.contentSelected else tokens.contentUnselected,
                        animationSpec = spring(
                            dampingRatio = tokens.pressDamping,
                            stiffness = tokens.pressStiffness,
                        ),
                        label = "barItemTint",
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable(
                                interactionSource = interactionSource,
                                indication = null,
                                onClick = { onSelect(index) },
                            )
                            .semantics {
                                role = Role.Tab
                                this.selected = selected
                                contentDescription = item.title
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(tokens.indicatorWidth, tokens.indicatorHeight)
                                .onGloballyPositioned { coords ->
                                    val rect = coords.boundsInWindow().translate(
                                        -capsuleOrigin,
                                    )
                                    if (slots.getOrNull(index) != rect) {
                                        slots = slots.toMutableList()
                                            .also { it[index] = rect }
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier
                                    .size(tokens.iconSize)
                                    .graphicsScale(scale),
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = item.title,
                            style = TextStyle(
                                fontSize = tokens.labelSize,
                                fontWeight = tokens.labelWeight,
                                letterSpacing = 0.sp,
                            ),
                            color = tint,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** 图标缩放，缩放中心落在图标自身 */
private fun Modifier.graphicsScale(scale: Float): Modifier =
    this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }

/**
 * 折射玻璃胶囊的统一样式。
 *
 * 底栏与浮动操作条共用这一份参数，材质、轮廓光、折射强度才能保持一致。
 */
fun glassPillStyle(tokens: GlassBarTokens, shape: RoundedCornerShape): GlassStyle =
    GlassStyle.regular.then {
        shape(shape)
        backgroundColor(tokens.glassBackground)
        tint(tokens.glassTint)
        optics(
            GlassOptics.regular.copy(
                refractionStrength = tokens.refractionStrength,
                refractionDisplacement = tokens.refractionDisplacement,
                refractionHeightFraction = tokens.refractionHeightFraction,
                refractionFoldStrength = tokens.refractionFoldStrength,
                blurRadius = OpticalSizeValue.Fixed(tokens.blurRadius),
                depth = OpticalSizeValue.Fixed(tokens.blurDepth),
            ),
        )
        specularIntensity(tokens.specularIntensity)
        edgeShadow(tokens.edgeShadow)
        rimHighlight(tokens.rimHighlightIntensity, tokens.rimHighlightWidth, 0f)
        edgeOutline(
            tokens.edgeOutline,
            0.7.dp,
            topAndBottomStrength = tokens.edgeOutlineVertical,
        )
        ambientResponse(tokens.ambientResponse)
        contrast(tokens.contrast)
        whitePoint(tokens.whitePoint)
        chromaMultiplier(tokens.chromaMultiplier)
    }

/** 浮动操作条占掉的高度：胶囊 + 与底边间距 + 导航栏 + 一点呼吸，供滚动容器留白 */
fun glassActionBarReserve(tokens: GlassBarTokens, navigationBottom: Dp): Dp =
    tokens.actionHeight + tokens.bottomMargin + navigationBottom + 8.dp

/**
 * 浮动操作条。
 *
 * 和第二层底栏同一套材质：浮在内容之上、对背后内容做折射与轮廓光，
 * 左侧放一句结论，右侧放这页唯一的主动作。内容滚到它下面时会透出来。
 */
@Composable
fun GlassActionBar(
    hazeState: HazeState,
    modifier: Modifier = Modifier,
    tokens: GlassBarTokens = rememberGlassBarTokens(),
    content: @Composable RowScope.() -> Unit,
) {
    val pill = RoundedCornerShape(tokens.actionHeight / 2)
    val glassStyle = remember(tokens, pill) { glassPillStyle(tokens, pill) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = tokens.horizontalMargin)
            .navigationBarsPadding()
            .padding(bottom = tokens.bottomMargin),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(tokens.actionHeight)
                .shadow(
                    elevation = tokens.shadowElevation,
                    shape = pill,
                    clip = false,
                    ambientColor = tokens.shadowColor,
                    spotColor = tokens.shadowColor,
                )
                .clip(pill)
                .hazeGlass(
                    input = HazeInput.Backdrop(hazeState),
                    style = glassStyle,
                    performanceMode = HazePerformanceMode.Quality,
                )
                .padding(horizontal = tokens.actionPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

/**
 * 底栏背后的画布。
 *
 * 分两段：胶囊下沿到屏幕底部是纯设计色，玻璃最底部取色稳定不被内容染色；
 * 胶囊背后由全透明渐浓，上半仍然透出并折射内容，下半收干净。
 * 任何浮在内容上的玻璃条都要垫这层，否则条下面会露出未收拾的页面内容。
 */
@Composable
fun BoxScope.GlassBarCanvas(tokens: GlassBarTokens = rememberGlassBarTokens()) {
    val t = LocalTokens.current
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .height(tokens.bottomMargin + navBottom)
            .background(t.bgBase),
    )
    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .padding(bottom = tokens.bottomMargin + navBottom)
            .height(tokens.barHeight)
            .background(
                Brush.verticalGradient(
                    0f to t.bgBase.copy(alpha = 0f),
                    0.45f to t.bgBase.copy(alpha = 0.18f),
                    1f to t.bgBase,
                ),
            ),
    )
}
