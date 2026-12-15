package com.riolu.vpn.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riolu.vpn.R
import com.riolu.vpn.core.model.NodeInfo
import com.riolu.vpn.ui.components.cardFill
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.ColorTokens
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.latencyColor
import com.riolu.vpn.ui.theme.successColor

internal fun nameStyle(t: ColorTokens) = TextStyle(
    fontSize = 15.sp,
    fontWeight = FontWeight.Medium,
    color = t.textPrimary,
)

internal fun tagStyle(t: ColorTokens) = TextStyle(
    fontSize = 11.sp,
    color = t.textSecondary,
)

internal fun delayStyle(t: ColorTokens) = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 15.sp,
    color = t.textPrimary,
)

/** 延迟档位：0 未测速，1 优，2 良，3 中，4 差 */
internal fun delayTier(delay: Int?): Int = when {
    delay == null -> 0
    delay < 50 -> 1
    delay < 150 -> 2
    delay < 300 -> 3
    else -> 4
}

/**
 * 节点卡片。
 *
 * 左侧旗帜与名称位置固定，名称再长只截断文字；右侧是延迟与两个操作，
 * 单击切换节点、长按进入详情，收藏与单点测速不触发切换。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NodeCard(
    node: NodeInfo,
    delay: Int?,
    active: Boolean,
    favorite: Boolean,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    onFavorite: () -> Unit,
    onMeasure: () -> Unit,
    modifier: Modifier = Modifier,
    timedOut: Boolean = false,
    measuring: Boolean = false,
    switching: Boolean = false,
    horizontalPadding: Dp = 0.dp,
) {
    val t = LocalTokens.current
    val haptic = LocalHapticFeedback.current

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding)
            .clip(RoundedCornerShape(16.dp))
            .background(if (active) SolidColor(t.status.successFill) else cardFill(t))
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onOpen,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongPress()
                },
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 3.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(44.dp)
                    .clip(RoundedCornerShape(topEnd = 3.dp, bottomEnd = 3.dp))
                    .background(if (active) t.successColor else Color.Transparent),
            )
            Spacer(modifier = Modifier.width(11.dp))
            NodeFlag(code = node.flagCode)
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = node.displayName,
                        style = TextStyle(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = t.textPrimary,
                        ),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (active) {
                        Spacer(modifier = Modifier.width(6.dp))
                        ActiveBadge()
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = "${node.protocolLabel} · ${node.region}",
                    style = TextStyle(fontSize = 12.sp, color = t.textTertiary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                LatencyBadge(
                    delay = delay,
                    timedOut = timedOut,
                    measuring = measuring,
                    switching = switching,
                )
                Spacer(modifier = Modifier.height(1.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                    NodeActionButton(
                        icon = if (favorite) RioluIcons.heartFilled else RioluIcons.heart,
                        description = if (favorite) "取消收藏" else "收藏",
                        tint = if (favorite) t.textPrimary else t.textTertiary,
                        onClick = onFavorite,
                    )
                    NodeActionButton(
                        icon = RioluIcons.speed,
                        description = "测速此节点",
                        tint = if (measuring) t.textDisabled else t.textTertiary,
                        onClick = onMeasure,
                    )
                }
            }
        }
    }
}

/** 已连接的浅色小徽标，只做标记，不抢名称的视觉重量 */
@Composable
private fun ActiveBadge() {
    val t = LocalTokens.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(t.status.successFill)
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        Text(
            text = "已连接",
            style = TextStyle(
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                color = t.successColor,
            ),
        )
    }
}

/**
 * 地区代码到旗帜图片的对应表。
 *
 * 写成静态引用而不是按名字查资源：正式包会压缩并改名资源，
 * 按名字查会全部落空，图片也可能在压缩阶段被当成没人用而删掉。
 */
private val FlagDrawables: Map<String, Int> = mapOf(
    "ar" to R.drawable.flag_ar,
    "au" to R.drawable.flag_au,
    "br" to R.drawable.flag_br,
    "ca" to R.drawable.flag_ca,
    "ch" to R.drawable.flag_ch,
    "de" to R.drawable.flag_de,
    "eg" to R.drawable.flag_eg,
    "es" to R.drawable.flag_es,
    "fr" to R.drawable.flag_fr,
    "gb" to R.drawable.flag_gb,
    "hk" to R.drawable.flag_hk,
    "id" to R.drawable.flag_id,
    "in" to R.drawable.flag_in,
    "it" to R.drawable.flag_it,
    "jp" to R.drawable.flag_jp,
    "kr" to R.drawable.flag_kr,
    "mx" to R.drawable.flag_mx,
    "my" to R.drawable.flag_my,
    "nl" to R.drawable.flag_nl,
    "nz" to R.drawable.flag_nz,
    "ph" to R.drawable.flag_ph,
    "pl" to R.drawable.flag_pl,
    "ru" to R.drawable.flag_ru,
    "se" to R.drawable.flag_se,
    "sg" to R.drawable.flag_sg,
    "th" to R.drawable.flag_th,
    "tr" to R.drawable.flag_tr,
    "tw" to R.drawable.flag_tw,
    "us" to R.drawable.flag_us,
    "vn" to R.drawable.flag_vn,
    "za" to R.drawable.flag_za,
)

/**
 * 地区旗帜：优先用打包在本地 drawable 的图片，取不到时画中性地球。
 * 尺寸固定 40×28，带一圈细描边，白底旗在浅色卡片上也不会消失。
 */
@Composable
fun NodeFlag(code: String, modifier: Modifier = Modifier) {
    val t = LocalTokens.current
    val resId = FlagDrawables[code] ?: 0
    Box(
        modifier = modifier
            .width(40.dp)
            .height(28.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(t.bgFill)
            .border(1.dp, t.border, RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (resId != 0) {
            Image(
                painter = painterResource(resId),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = RioluIcons.globe,
                contentDescription = null,
                tint = t.textTertiary,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

/**
 * 延迟：圆点与数字同色，
 * 0–80 绿、81–200 橘黄、201–800 棕、更慢但能连通用最深色、超时红、未测灰。
 */
@Composable
fun LatencyBadge(
    delay: Int?,
    timedOut: Boolean,
    measuring: Boolean,
    switching: Boolean,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    if (switching || measuring) {
        Row(
            modifier = modifier.widthIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(11.dp),
                strokeWidth = 1.5.dp,
                color = t.textTertiary,
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = if (switching) "切换中" else "测速中",
                style = TextStyle(fontSize = 12.sp, color = t.textTertiary),
            )
        }
        return
    }
    val color = t.latencyColor(delay = delay, timeout = timedOut)
    Row(
        modifier = modifier.widthIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
    ) {
        if (delay != null || timedOut) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Spacer(modifier = Modifier.width(4.dp))
        }
        Text(
            text = when {
                timedOut -> "超时"
                delay == null -> "—"
                else -> "${delay}ms"
            },
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = color,
            ),
            maxLines = 1,
        )
    }
}

/** 卡片内的图标按钮，触控区 32dp，图标 17dp */
@Composable
private fun NodeActionButton(
    icon: ImageVector,
    description: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size(17.dp),
        )
    }
}

/** 延迟档位条：高度随档位递增，颜色取数据色阶，数字始终并排出现 */
@Composable
internal fun DelayTierBar(delay: Int?) {
    val t = LocalTokens.current
    val tier = delayTier(delay)
    val height = when (tier) {
        0 -> 4.dp
        1 -> 4.dp
        2 -> 6.dp
        3 -> 8.dp
        else -> 10.dp
    }
    val color = when (tier) {
        1 -> t.data.good
        2 -> t.data.fair
        3 -> t.data.poor
        4 -> t.data.bad
        else -> t.border
    }
    Box(
        modifier = Modifier
            .width(3.dp)
            .height(height)
            .clip(RoundedCornerShape(2.dp))
            .background(color),
    )
}

/** 纯图标按钮：颜色由调用处给，默认触控区域 44dp */
@Composable
internal fun DarkIconButton(
    icon: ImageVector,
    description: String,
    tint: Color,
    onClick: () -> Unit,
    size: Dp = 44.dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size(size * 0.5f),
        )
    }
}

@Composable
internal fun NodeTag(text: String, highlight: Boolean = false) {
    val t = LocalTokens.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (highlight) t.textPrimary else t.bgFill)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            style = if (highlight) tagStyle(t).copy(color = t.textInverse) else tagStyle(t),
        )
    }
}
