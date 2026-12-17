package com.riolu.vpn.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riolu.vpn.core.model.MarkdownAlign
import com.riolu.vpn.core.model.MarkdownBlock
import com.riolu.vpn.ui.theme.LocalTokens

/**
 * 表格渲染：表头浅底加粗、隔行轻微底色、单元格按列宽换行。
 *
 * 列宽按内容长度估算，整张表宽度超出屏幕时横向滚动，避免手机竖屏把每列挤成一两个字。
 */
@Composable
internal fun MarkdownTableView(
    table: MarkdownBlock.Table,
    baseStyle: TextStyle,
    color: Color,
    compact: Boolean,
) {
    if (table.headers.isEmpty()) return
    val t = LocalTokens.current
    val columns = table.headers.size
    val cellSize = baseStyle.fontSize.value * if (compact) 0.92f else 0.95f
    val cellStyle = baseStyle.copy(
        fontSize = cellSize.sp,
        lineHeight = (cellSize * 1.45f).sp,
    )
    val headerStyle = cellStyle.copy(fontWeight = FontWeight.SemiBold)
    val widths = remember(table, compact) {
        (0 until columns).map { column ->
            val longest = buildList {
                add(table.headers.getOrElse(column) { "" })
                table.rows.forEach { row -> add(row.getOrElse(column) { "" }) }
            }.maxOfOrNull { displayUnits(it) } ?: 4f
            val estimated = longest * (cellSize * 0.62f) + 20f
            estimated.coerceIn(if (compact) 64f else 76f, if (compact) 200f else 240f).dp
        }
    }
    val totalWidth = widths.fold(0.dp) { acc, value -> acc + value }
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
    ) {
        Column(
            modifier = Modifier
                .width(totalWidth)
                .clip(shape)
                .border(1.dp, t.bgFill, shape),
        ) {
            Row(modifier = Modifier.background(t.bgFill.copy(alpha = 0.55f))) {
                table.headers.forEachIndexed { index, header ->
                    TableCell(
                        text = header,
                        style = headerStyle,
                        color = color,
                        width = widths[index],
                        align = table.alignments.getOrElse(index) { MarkdownAlign.Start },
                        paddingVertical = if (compact) 6.dp else 8.dp,
                    )
                }
            }
            table.rows.forEachIndexed { rowIndex, row ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(t.bgFill),
                )
                Row(
                    modifier = Modifier.background(
                        if (rowIndex % 2 == 1) t.bgFill.copy(alpha = 0.18f) else Color.Transparent,
                    ),
                ) {
                    for (index in 0 until columns) {
                        TableCell(
                            text = row.getOrElse(index) { "" },
                            style = cellStyle,
                            color = color,
                            width = widths[index],
                            align = table.alignments.getOrElse(index) { MarkdownAlign.Start },
                            paddingVertical = if (compact) 6.dp else 8.dp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TableCell(
    text: String,
    style: TextStyle,
    color: Color,
    width: Dp,
    align: MarkdownAlign,
    paddingVertical: Dp,
) {
    val t = LocalTokens.current
    Box(
        modifier = Modifier
            .width(width)
            .drawBehind {
                drawLine(
                    color = t.bgFill,
                    start = Offset(size.width, 0f),
                    end = Offset(size.width, size.height),
                    strokeWidth = 1.dp.toPx(),
                )
            }
            .padding(horizontal = 10.dp, vertical = paddingVertical),
    ) {
        InlineMarkdown(
            text = text,
            style = style,
            color = color,
            textAlign = when (align) {
                MarkdownAlign.Start -> TextAlign.Start
                MarkdownAlign.Center -> TextAlign.Center
                MarkdownAlign.End -> TextAlign.End
            },
        )
    }
}

/** 估算单元格视觉宽度：中文按 1.7 个英文字符计，代码与公式标记适度放宽 */
private fun displayUnits(raw: String): Float {
    var units = 0f
    for (c in raw) {
        units += when {
            c.isWhitespace() -> 0.5f
            c.code >= 0x2E80 && c.code <= 0x9FFF -> 1.7f
            c.code >= 0xF900 && c.code <= 0xFAFF -> 1.7f
            c.code >= 0xFF00 && c.code <= 0xFFEF -> 1.5f
            else -> 1f
        }
    }
    return units
}
