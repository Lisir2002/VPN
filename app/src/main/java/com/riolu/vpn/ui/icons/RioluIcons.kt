package com.riolu.vpn.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.PathData
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 全站自绘图标。
 *
 * 统一规格：24 视口、1.5 描边、圆角端点与连接、不填色。
 * 颜色不写死在图标里，由使用处的 tint 决定。
 */
private const val StrokeWidth = 1.5f

private fun lineIcon(name: String, build: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        addPath(
            pathData = PathData(build),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = StrokeWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }.build()

private fun PathBuilder.heartShape() {
    moveTo(12f, 20f)
    curveTo(4f, 14.5f, 2.5f, 9.5f, 5.5f, 6.8f)
    curveTo(8f, 4.6f, 11f, 5.6f, 12f, 8f)
    curveTo(13f, 5.6f, 16f, 4.6f, 18.5f, 6.8f)
    curveTo(21.5f, 9.5f, 20f, 14.5f, 12f, 20f)
    close()
}

/** 圆角矩形，四角用四分之一圆弧连接 */
private fun PathBuilder.roundRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radius: Float,
) {
    moveTo(left + radius, top)
    lineTo(right - radius, top)
    arcTo(radius, radius, 0f, false, true, right, top + radius)
    lineTo(right, bottom - radius)
    arcTo(radius, radius, 0f, false, true, right - radius, bottom)
    lineTo(left + radius, bottom)
    arcTo(radius, radius, 0f, false, true, left, bottom - radius)
    lineTo(left, top + radius)
    arcTo(radius, radius, 0f, false, true, left + radius, top)
    close()
}

/** 圆：两段半圆弧拼成 */
private fun PathBuilder.circle(cx: Float, cy: Float, radius: Float) {
    moveTo(cx + radius, cy)
    arcTo(radius, radius, 0f, false, true, cx - radius, cy)
    arcTo(radius, radius, 0f, false, true, cx + radius, cy)
    close()
}

/**
 * 椭圆弧。角度按屏幕坐标计，起始角从 3 点钟方向起算，正方向为顺时针。
 * 端点由圆心与角度算出，交给弧线指令按半径与方向连接。
 */
private fun PathBuilder.ellipseArc(
    cx: Float,
    cy: Float,
    rx: Float,
    ry: Float,
    startDegrees: Float,
    sweepDegrees: Float,
) {
    val start = Math.toRadians(startDegrees.toDouble())
    val end = Math.toRadians((startDegrees + sweepDegrees).toDouble())
    moveTo(
        cx + rx * cos(start).toFloat(),
        cy + ry * sin(start).toFloat(),
    )
    arcTo(
        rx,
        ry,
        0f,
        abs(sweepDegrees) > 180f,
        sweepDegrees > 0f,
        cx + rx * cos(end).toFloat(),
        cy + ry * sin(end).toFloat(),
    )
}

object RioluIcons {

    val home = lineIcon("home") {
        moveTo(3f, 10.5f)
        lineTo(12f, 3.5f)
        lineTo(21f, 10.5f)
        moveTo(5.5f, 9.5f)
        lineTo(5.5f, 20f)
        lineTo(18.5f, 20f)
        lineTo(18.5f, 9.5f)
        moveTo(9.5f, 20f)
        lineTo(9.5f, 14f)
        lineTo(14.5f, 14f)
        lineTo(14.5f, 20f)
    }

    val nodes = lineIcon("nodes") {
        roundRect(3.5f, 4f, 20.5f, 10f, 2f)
        roundRect(3.5f, 14f, 20.5f, 20f, 2f)
        circle(7f, 7f, 0.8f)
        circle(7f, 17f, 0.8f)
        moveTo(11f, 7f)
        lineTo(17f, 7f)
        moveTo(11f, 17f)
        lineTo(17f, 17f)
    }

    val subscription = lineIcon("subscription") {
        roundRect(3.5f, 6f, 20.5f, 18f, 2.5f)
        moveTo(9f, 6f)
        lineTo(9f, 18f)
        moveTo(12.5f, 10f)
        lineTo(17f, 10f)
        moveTo(12.5f, 14f)
        lineTo(17f, 14f)
    }

    val profile = lineIcon("profile") {
        circle(12f, 8.5f, 3.5f)
        moveTo(4.5f, 20f)
        curveTo(4.5f, 14.5f, 19.5f, 14.5f, 19.5f, 20f)
    }

    val refresh = lineIcon("refresh") {
        ellipseArc(
            cx = 12f,
            cy = 12f,
            rx = 7.5f,
            ry = 7.5f,
            startDegrees = -90f,
            sweepDegrees = 300f,
        )
        moveTo(12f, 4.5f)
        lineTo(15f, 2f)
        moveTo(12f, 4.5f)
        lineTo(15f, 7f)
    }

    // 表盘只画上半圈，图形自身的纵向中心落在 12 而不是 9，否则和旁边的收藏图标摆在一起会偏上
    val speed = lineIcon("speed") {
        ellipseArc(
            cx = 12f,
            cy = 16f,
            rx = 8f,
            ry = 8f,
            startDegrees = 180f,
            sweepDegrees = 180f,
        )
        moveTo(12f, 16f)
        lineTo(16f, 12f)
        moveTo(4f, 16f)
        lineTo(20f, 16f)
    }

    val power = lineIcon("power") {
        ellipseArc(
            cx = 12f,
            cy = 13f,
            rx = 7f,
            ry = 7f,
            startDegrees = -60f,
            sweepDegrees = 300f,
        )
        moveTo(12f, 3.5f)
        lineTo(12f, 11.5f)
    }

    val heart = lineIcon("heart") { heartShape() }

    /** 已收藏：同一形状的实心版本，颜色由使用处的 tint 决定 */
    val heartFilled = ImageVector.Builder(
        name = "heartFilled",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        addPath(
            pathData = PathData { heartShape() },
            fill = SolidColor(Color.Black),
        )
    }.build()

    val back = lineIcon("back") {
        moveTo(14.5f, 5.5f)
        lineTo(8f, 12f)
        lineTo(14.5f, 18.5f)
    }

    val chevronRight = lineIcon("chevronRight") {
        moveTo(9.5f, 5.5f)
        lineTo(16f, 12f)
        lineTo(9.5f, 18.5f)
    }

    val share = lineIcon("share") {
        moveTo(5f, 12f)
        lineTo(5f, 19f)
        lineTo(19f, 19f)
        lineTo(19f, 12f)
        moveTo(12f, 15f)
        lineTo(12f, 4.5f)
        moveTo(8f, 8f)
        lineTo(12f, 4.5f)
        lineTo(16f, 8f)
    }

    val copy = lineIcon("copy") {
        roundRect(8.5f, 8.5f, 20f, 20f, 2f)
        moveTo(5f, 15.5f)
        lineTo(5f, 6.5f)
        quadTo(5f, 5f, 6.5f, 5f)
        lineTo(15.5f, 5f)
    }

    val check = lineIcon("check") {
        moveTo(5f, 12.5f)
        lineTo(10f, 17.5f)
        lineTo(19f, 6.5f)
    }

    val close = lineIcon("close") {
        moveTo(6f, 6f)
        lineTo(18f, 18f)
        moveTo(18f, 6f)
        lineTo(6f, 18f)
    }

    val plus = lineIcon("plus") {
        moveTo(12f, 5f)
        lineTo(12f, 19f)
        moveTo(5f, 12f)
        lineTo(19f, 12f)
    }

    val minus = lineIcon("minus") {
        moveTo(5f, 12f)
        lineTo(19f, 12f)
    }

    val trash = lineIcon("trash") {
        moveTo(4.5f, 6.5f)
        lineTo(19.5f, 6.5f)
        moveTo(9.5f, 6.5f)
        lineTo(9.5f, 4.5f)
        lineTo(14.5f, 4.5f)
        lineTo(14.5f, 6.5f)
        moveTo(6.5f, 6.5f)
        lineTo(7.2f, 19.5f)
        lineTo(16.8f, 19.5f)
        lineTo(17.5f, 6.5f)
        moveTo(10f, 10f)
        lineTo(10f, 16.5f)
        moveTo(14f, 10f)
        lineTo(14f, 16.5f)
    }

    val warning = lineIcon("warning") {
        moveTo(12f, 4f)
        lineTo(20.5f, 19f)
        lineTo(3.5f, 19f)
        close()
        moveTo(12f, 10f)
        lineTo(12f, 14f)
        moveTo(12f, 16.6f)
        lineTo(12f, 16.7f)
    }

    val settings = lineIcon("settings") {
        moveTo(4f, 8f)
        lineTo(20f, 8f)
        moveTo(4f, 16f)
        lineTo(20f, 16f)
        circle(9f, 8f, 2f)
        circle(15f, 16f, 2f)
    }

    val signal = lineIcon("signal") {
        moveTo(5f, 19f)
        lineTo(19f, 19f)
        moveTo(7f, 16f)
        lineTo(7f, 12f)
        moveTo(12f, 16f)
        lineTo(12f, 8f)
        moveTo(17f, 16f)
        lineTo(17f, 5f)
    }

    val globe = lineIcon("globe") {
        circle(12f, 12f, 8f)
        moveTo(4f, 12f)
        lineTo(20f, 12f)
        moveTo(12f, 4f)
        curveTo(8.5f, 8f, 8.5f, 16f, 12f, 20f)
        moveTo(12f, 4f)
        curveTo(15.5f, 8f, 15.5f, 16f, 12f, 20f)
    }

    val clock = lineIcon("clock") {
        circle(12f, 12f, 8f)
        moveTo(12f, 7.5f)
        lineTo(12f, 12f)
        lineTo(15f, 14f)
    }

    val logout = lineIcon("logout") {
        moveTo(10f, 4.5f)
        lineTo(5.5f, 4.5f)
        lineTo(5.5f, 19.5f)
        lineTo(10f, 19.5f)
        moveTo(10f, 12f)
        lineTo(19f, 12f)
        moveTo(15.5f, 8.5f)
        lineTo(19f, 12f)
        lineTo(15.5f, 15.5f)
    }

    val download = lineIcon("download") {
        moveTo(12f, 4.5f)
        lineTo(12f, 15f)
        moveTo(8f, 11f)
        lineTo(12f, 15f)
        lineTo(16f, 11f)
        moveTo(5f, 19f)
        lineTo(19f, 19f)
    }

    val upload = lineIcon("upload") {
        moveTo(12f, 15f)
        lineTo(12f, 4.5f)
        moveTo(8f, 8.5f)
        lineTo(12f, 4.5f)
        lineTo(16f, 8.5f)
        moveTo(5f, 19f)
        lineTo(19f, 19f)
    }

    val search = lineIcon("search") {
        circle(11f, 11f, 6.5f)
        moveTo(15.8f, 15.8f)
        lineTo(20f, 20f)
    }

    /** 筛选漏斗 */
    val filter = lineIcon("filter") {
        moveTo(4f, 6f)
        lineTo(20f, 6f)
        lineTo(14f, 13f)
        lineTo(14f, 19f)
        lineTo(10f, 17f)
        lineTo(10f, 13f)
        close()
    }

    /** 问号帮助：圆圈里一个问号，用于页面说明入口 */
    val help = lineIcon("help") {
        circle(12f, 12f, 8.5f)
        moveTo(9.6f, 9.4f)
        curveTo(9.6f, 7.9f, 10.7f, 7f, 12f, 7f)
        curveTo(13.4f, 7f, 14.4f, 7.9f, 14.4f, 9.2f)
        curveTo(14.4f, 10.5f, 13.5f, 11f, 12.4f, 11.7f)
        curveTo(12f, 12f, 12f, 12.4f, 12f, 13f)
        moveTo(12f, 16.4f)
        lineTo(12f, 16.6f)
    }

    /** 对话气泡：圆角气泡加左下尾巴，里面三个点 */
    val chat = lineIcon("chat") {
        moveTo(7f, 4.5f)
        lineTo(17f, 4.5f)
        arcTo(3f, 3f, 0f, false, true, 20f, 7.5f)
        lineTo(20f, 13f)
        arcTo(3f, 3f, 0f, false, true, 17f, 16f)
        lineTo(11.5f, 16f)
        lineTo(7f, 19.8f)
        lineTo(7f, 16f)
        arcTo(3f, 3f, 0f, false, true, 4f, 13f)
        lineTo(4f, 7.5f)
        arcTo(3f, 3f, 0f, false, true, 7f, 4.5f)
        circle(8.6f, 10.2f, 0.6f)
        circle(12f, 10.2f, 0.6f)
        circle(15.4f, 10.2f, 0.6f)
    }

    /** 置顶：图钉 */
    val pin = lineIcon("pin") {
        moveTo(9f, 4.2f)
        lineTo(15f, 4.2f)
        lineTo(14f, 9.6f)
        lineTo(17.2f, 12.4f)
        lineTo(6.8f, 12.4f)
        lineTo(10f, 9.6f)
        close()
        moveTo(12f, 12.4f)
        lineTo(12f, 19.8f)
    }

    /** 重命名：斜放的铅笔 */
    val edit = lineIcon("edit") {
        moveTo(4.8f, 16.8f)
        lineTo(4f, 20f)
        lineTo(7.2f, 19.2f)
        lineTo(18.6f, 7.8f)
        lineTo(16.2f, 5.4f)
        close()
        moveTo(13.2f, 8.4f)
        lineTo(15.6f, 10.8f)
    }

    /** 发送：向上的箭头 */
    val send = lineIcon("send") {
        moveTo(12f, 19f)
        lineTo(12f, 5f)
        moveTo(6.2f, 10.8f)
        lineTo(12f, 5f)
        lineTo(17.8f, 10.8f)
    }

    val chevronDown = lineIcon("chevronDown") {
        moveTo(5.5f, 9.5f)
        lineTo(12f, 16f)
        lineTo(18.5f, 9.5f)
    }

    /** 显示密钥：眼睛轮廓加瞳孔 */
    val eye = lineIcon("eye") {
        moveTo(2.8f, 12f)
        curveTo(5.6f, 7.4f, 8.6f, 6f, 12f, 6f)
        curveTo(15.4f, 6f, 18.4f, 7.4f, 21.2f, 12f)
        curveTo(18.4f, 16.6f, 15.4f, 18f, 12f, 18f)
        curveTo(8.6f, 18f, 5.6f, 16.6f, 2.8f, 12f)
        close()
        circle(12f, 12f, 2.8f)
    }

    /** 隐藏密钥：在眼睛上划一条斜线 */
    val eyeOff = lineIcon("eyeOff") {
        moveTo(2.8f, 12f)
        curveTo(5.6f, 7.4f, 8.6f, 6f, 12f, 6f)
        curveTo(15.4f, 6f, 18.4f, 7.4f, 21.2f, 12f)
        curveTo(18.4f, 16.6f, 15.4f, 18f, 12f, 18f)
        curveTo(8.6f, 18f, 5.6f, 16.6f, 2.8f, 12f)
        close()
        circle(12f, 12f, 2.8f)
        moveTo(4.5f, 4.5f)
        lineTo(19.5f, 19.5f)
    }

    /** 模型：立方体轮廓 */
    val cube = lineIcon("cube") {
        moveTo(12f, 3.2f)
        lineTo(20f, 7.6f)
        lineTo(12f, 12.2f)
        lineTo(4f, 7.6f)
        close()
        moveTo(4f, 7.6f)
        lineTo(4f, 16.4f)
        lineTo(12f, 20.8f)
        lineTo(20f, 16.4f)
        lineTo(20f, 7.6f)
        moveTo(12f, 12.2f)
        lineTo(12f, 20.8f)
    }

    /** 操作组：三层叠放的菱形 */
    val layers = lineIcon("layers") {
        moveTo(12f, 3.5f)
        lineTo(20.5f, 8f)
        lineTo(12f, 12.5f)
        lineTo(3.5f, 8f)
        close()
        moveTo(3.5f, 12f)
        lineTo(12f, 16.5f)
        lineTo(20.5f, 12f)
        moveTo(3.5f, 16f)
        lineTo(12f, 20.5f)
        lineTo(20.5f, 16f)
    }

    /** 思考：灯泡轮廓与灯座 */
    val bulb = lineIcon("bulb") {
        moveTo(9f, 18f)
        lineTo(15f, 18f)
        moveTo(10f, 21f)
        lineTo(14f, 21f)
        moveTo(12f, 3f)
        curveTo(8.4f, 3f, 5.5f, 5.9f, 5.5f, 9.5f)
        curveTo(5.5f, 11.7f, 6.7f, 13.3f, 8.2f, 14.6f)
        curveTo(8.7f, 15.1f, 9f, 15.8f, 9f, 16.5f)
        lineTo(15f, 16.5f)
        curveTo(15f, 15.8f, 15.3f, 15.1f, 15.8f, 14.6f)
        curveTo(17.3f, 13.3f, 18.5f, 11.7f, 18.5f, 9.5f)
        curveTo(18.5f, 5.9f, 15.6f, 3f, 12f, 3f)
        close()
    }

    /** 工具：斜放的扳手 */
    val wrench = lineIcon("wrench") {
        moveTo(4.5f, 19.5f)
        lineTo(13.2f, 10.8f)
        moveTo(14.2f, 7.4f)
        curveTo(13.8f, 5.8f, 14.8f, 4.4f, 16.4f, 4.2f)
        lineTo(17.6f, 6.4f)
        lineTo(19.8f, 7.6f)
        curveTo(19.6f, 9.2f, 18.2f, 10.2f, 16.6f, 9.8f)
        lineTo(14.2f, 7.4f)
        close()
        moveTo(9f, 15.6f)
        lineTo(12.4f, 19f)
    }

    /** 技能：四角星 */
    val spark = lineIcon("spark") {
        moveTo(12f, 3.5f)
        lineTo(13.7f, 9.4f)
        lineTo(19.5f, 11.1f)
        lineTo(13.7f, 12.8f)
        lineTo(12f, 18.7f)
        lineTo(10.3f, 12.8f)
        lineTo(4.5f, 11.1f)
        lineTo(10.3f, 9.4f)
        close()
    }

    /** 插件：插头与线 */
    val plug = lineIcon("plug") {
        moveTo(9f, 3.5f)
        lineTo(9f, 7f)
        moveTo(15f, 3.5f)
        lineTo(15f, 7f)
        moveTo(6.5f, 7f)
        lineTo(17.5f, 7f)
        lineTo(17.5f, 10.5f)
        curveTo(17.5f, 13.6f, 15.2f, 16f, 12f, 16f)
        curveTo(8.8f, 16f, 6.5f, 13.6f, 6.5f, 10.5f)
        close()
        moveTo(12f, 16f)
        lineTo(12f, 20.5f)
    }

    /** 停止生成：圆角方块 */
    val stop = lineIcon("stop") {
        moveTo(8f, 7f)
        lineTo(16f, 7f)
        arcTo(2f, 2f, 0f, false, true, 18f, 9f)
        lineTo(18f, 15f)
        arcTo(2f, 2f, 0f, false, true, 16f, 17f)
        lineTo(8f, 17f)
        arcTo(2f, 2f, 0f, false, true, 6f, 15f)
        lineTo(6f, 9f)
        arcTo(2f, 2f, 0f, false, true, 8f, 7f)
        close()
    }
}
