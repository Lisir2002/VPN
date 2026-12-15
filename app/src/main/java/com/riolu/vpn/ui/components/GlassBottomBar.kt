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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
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
    /** 胶囊高度，不含导航栏 inset。底栏与浮动操作条共用这一颗胶囊，只有这一个高度 */
    val actionHeight: Dp,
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
    /**
     * 玻璃本体着色：把背罩内容混向这个颜色。
     * 深色主题混一点黑，边缘折射出来的内容不会再亮过胶囊本身；
     * 取全透明时背后文字会保持原亮度，在圆角处看起来像"内容直接漏出来"。
     */
    val glassTint: Color,
    /** 选中指示器填充色 */
    val indicatorFill: Color,
    /**
     * 深度模糊半径。
     * 取 0 时折射内容保持原样清晰，底下的文字仍然可读，
     * 玻璃看起来只是"照抄"了背后的画面；给一点模糊才像一块真的玻璃。
     */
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
    /** 调色：对比度，-1 到 1。负值会把暗部抬向中灰，越压越灰，不能用来压暗 */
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
    /** 胶囊内左右内边距 */
    val actionPadding: Dp,
    /** 按压缩放弹簧 */
    val pressDamping: Float,
    val pressStiffness: Float,
    /** 按下瞬间图标缩到的比例 */
    val pressScale: Float,
)

/**
 * 深色主题底栏：纯透明折射。
 * 暗部压暗只靠白点（向黑混），对比度保持 0：负对比度会把暗部抬向中灰，
 * 深色背景会被抬成一片中性灰，就是胶囊上那层白雾。
 */
val DarkGlassBarTokens = GlassBarTokens(
    horizontalMargin = 16.dp,
    bottomMargin = 12.dp,
    contentPadding = 24.dp,
    iconSize = 24.dp,
    labelSize = 11.sp,
    labelWeight = FontWeight.Medium,
    indicatorWidth = 44.dp,
    indicatorHeight = 32.dp,
    glassBackground = Color.Transparent,
    glassTint = Color.Transparent,
    indicatorFill = Color.White.copy(alpha = 0.10f),
    blurRadius = 0.dp,
    blurDepth = 1f,
    refractionStrength = 1f,
    refractionDisplacement = 28.dp,
    refractionHeightFraction = 0.55f,
    refractionFoldStrength = 0.30f,
    specularIntensity = 0.16f,
    edgeShadow = Color.Black.copy(alpha = 0.14f),
    rimHighlightIntensity = 0.32f,
    rimHighlightWidth = 1.dp,
    edgeOutline = Color.Black.copy(alpha = 0.60f),
    edgeOutlineVertical = 0.10f,
    contrast = 0f,
    whitePoint = -0.35f,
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
    horizontalMargin = 16.dp,
    bottomMargin = 12.dp,
    contentPadding = 24.dp,
    iconSize = 24.dp,
    labelSize = 11.sp,
    labelWeight = FontWeight.Medium,
    indicatorWidth = 44.dp,
    indicatorHeight = 32.dp,
    glassBackground = Color.Transparent,
    glassTint = Color.Transparent,
    indicatorFill = Color.Black.copy(alpha = 0.06f),
    blurRadius = 0.dp,
    blurDepth = 1f,
    refractionStrength = 1f,
    refractionDisplacement = 28.dp,
    refractionHeightFraction = 0.55f,
    refractionFoldStrength = 0.30f,
    specularIntensity = 0.28f,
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

    GlassCapsule(
        hazeState = hazeState,
        tokens = tokens,
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { capsuleOrigin = it.boundsInWindow().topLeft },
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
        // 镜面高光收窄：指数越大越像一条贴着上缘的细亮线。
        // 指数偏小时高光会铺满整条胶囊，压在深色卡片上就成了一层灰白雾。
        specularIntensity(tokens.specularIntensity)
        specularExponent(SpecularExponent)
        fresnelExponent(FresnelExponent)
        lightPosition(Alignment.TopCenter)
        // 不把背景内容的法线混进材质：混进去等于给整片胶囊加一层磨砂灰，
        // 大面积纯色卡片上尤其明显，折射细节反而被吃掉
        contentNormalBlend(0f)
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

/** 镜面高光收拢程度，越大高光越窄、越贴着上缘 */
private const val SpecularExponent = 64f

/** 边缘反射收拢程度，越大边缘光越薄 */
private const val FresnelExponent = 4f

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
    GlassCapsule(hazeState = hazeState, tokens = tokens, modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = tokens.actionPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

/**
 * 液态玻璃胶囊本体：底栏与浮动操作条只调它，不各自拼一遍材质。
 *
 * 高度只取 tokens.actionHeight，边距、圆角、折射、轮廓光、外投影都在这里定死，
 * 所以主界面底栏和子页面底部那条是同一颗胶囊，换一处两边一起变。
 */
@Composable
fun GlassCapsule(
    hazeState: HazeState,
    modifier: Modifier = Modifier,
    tokens: GlassBarTokens = rememberGlassBarTokens(),
    content: @Composable BoxScope.() -> Unit,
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
        Box(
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
                    // 全分辨率采样，避免大半径模糊被降采样后发糊发块
                    performanceMode = HazePerformanceMode.Quality,
                ),
            content = content,
        )
    }
}

/**
 * 底栏画布。
 *
 * 只负责胶囊下方那段：从胶囊下沿到屏幕最底部收成纯设计色，
 * 页面内容不会从胶囊底下漏出一条亮线。胶囊所在的区域交给 [GlassBarScrim]，
 * 画在这里没有用——玻璃只采样内容层，画在外面的东西它看不到。
 *
 * 画布还给胶囊垫了一层比投影更宽、更柔的过渡影：胶囊自带的投影外缘很淡，
 * 直接落在平涂的画布上会显出一圈孤立的大弧；垫层用同一色系、多圈低透明度
 * 叠加出连续衰减，把那段外缘包进渐变里，观感上不再有一条突兀的线。
 * 胶囊本体与其投影参数都不动，垫层只画在胶囊之下。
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
    // 胶囊下沿往下 14dp 由透明收到实色，避免内容被硬切一条线
    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .padding(bottom = tokens.bottomMargin + navBottom)
            .height(14.dp)
            .background(
                Brush.verticalGradient(
                    0f to t.bgBase.copy(alpha = 0f),
                    1f to t.bgBase,
                ),
            ),
    )
    // 胶囊外缘的柔和垫层：圈数越多、单圈越淡，叠加出来的衰减越连续。
    // 必须画在 14dp 渐变之后：垫层要盖在渐变和底部实色上面，否则下半截会被它们盖掉。
    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .height(tokens.actionHeight + tokens.bottomMargin + navBottom + CanvasHaloSpread)
            .drawBehind {
                val margin = tokens.horizontalMargin.toPx()
                val capsuleBottom = size.height - (tokens.bottomMargin + navBottom).toPx()
                val capsuleTop = capsuleBottom - tokens.actionHeight.toPx()
                val radius = tokens.actionHeight.toPx() / 2f
                val spread = CanvasHaloSpread.toPx()
                val layerColor = tokens.shadowColor.copy(alpha = tokens.shadowColor.alpha * CanvasHaloAlphaFactor)
                for (i in CanvasHaloLayers - 1 downTo 0) {
                    val inset = spread * i / (CanvasHaloLayers - 1)
                    drawRoundRect(
                        color = layerColor,
                        topLeft = Offset(margin - inset, capsuleTop - inset),
                        size = Size(size.width - margin * 2f + inset * 2f, capsuleBottom - capsuleTop + inset * 2f),
                        cornerRadius = CornerRadius(radius + inset, radius + inset),
                    )
                }
            },
    )
}

/** 画布垫层向外扩出的范围：比胶囊本体多出这一圈，投影外缘落在这段渐变里 */
private val CanvasHaloSpread = 22.dp

/** 垫层叠圈数量：层数越多，衰减越接近连续渐变 */
private const val CanvasHaloLayers = 10

/** 单圈透明度取投影颜色的这一比例，十圈叠加后总强度约为投影本身的三成 */
private const val CanvasHaloAlphaFactor = 0.04f

/**
 * 胶囊背后的一层压暗，必须画在采样层内部（页面内容之上、胶囊之下）。
 *
 * 玻璃只采样内容层：胶囊两侧看到的是原始内容，胶囊里看到的却是玻璃采样出来的内容。
 * 如果只压暗外侧，胶囊就成了画面里唯一发亮的一块，压在浅色卡片上就是"白蒙蒙"。
 * 把压暗放进采样层，胶囊内外取到的亮度一致，玻璃才像一块真的摆在内容上的玻璃。
 */
@Composable
fun BoxScope.GlassBarScrim(tokens: GlassBarTokens = rememberGlassBarTokens()) {
    val t = LocalTokens.current
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // 整幅宽、上沿再往上多留一截：内容在贴到胶囊之前就已经淡下去，
    // 卡片的描边不会顶在圆角上被硬切成一条悬空的竖线。
    // 因为压在采样层里，胶囊内外的取色仍然来自同一层，不会一边亮一边暗。
    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .padding(bottom = tokens.bottomMargin + navBottom)
            .height(tokens.actionHeight + ScrimOverhang)
            .background(
                Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.30f to t.bgBase.copy(alpha = 0.26f),
                    0.62f to t.bgBase.copy(alpha = 0.52f),
                    1f to t.bgBase.copy(alpha = 0.86f),
                ),
            ),
    )
}

/** 压暗层比胶囊高出的一截，给内容留出淡出的距离 */
private val ScrimOverhang = 26.dp
