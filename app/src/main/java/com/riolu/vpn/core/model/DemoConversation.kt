package com.riolu.vpn.core.model

/**
 * 内置的对话流演示对话：硬编码在包里，只读，不能删除或修改。
 *
 * 打开对话页就能看到完整的思考、中间回复、操作子折叠、公式、代码与列表渲染，
 * 不依赖 AI 供应商配置，用来演示这一套对话流交互。
 */
object DemoConversation {

    const val ID = "riolu-demo-timeline"

    val conversation = AgentConversation(
        id = ID,
        title = "对话流演示",
        preview = "思考、中间回复、操作子折叠、公式与代码的完整对话流",
        updatedAt = 0L,
        pinned = true,
        order = 0L,
        builtIn = true,
    )

    /** 演示文案里用 § 占位美元符号，避免和字符串模板冲突；两个 § 代表公式块的 $$ */
    private fun md(source: String) = source.replace("§§", "$$").replace('§', '$')

    val messages: List<ChatMessage> = listOf(
        ChatMessage(
            id = "demo-user-1",
            role = ChatRole.User,
            text = "解 x² − 5x + 6 = 0，并画一下曲线。",
        ),
        ChatMessage(
            id = "demo-assistant-1",
            role = ChatRole.Assistant,
            model = "演示模型",
            processMs = 22_000L,
            blocks = listOf(
                ChatBlock.Segment(
                    id = "demo-seg-1",
                    thinking = ChatThinking(
                        text = "题目是二次方程 x² − 5x + 6 = 0。先看能不能因式分解：需要两个数乘积为 6、和为 −5，取 −2 和 −3，于是 (x − 2)(x − 3) = 0，两个根是 2 和 3。\n为了答案更完整，我打算再用符号计算验证一遍，并画出抛物线确认开口方向与交点位置。",
                        durationMs = 5_000L,
                    ),
                    reply = ChatReply(
                        text = "我先用符号工具解方程，再确认极坐标变换的积分限。",
                        kind = ChatReplyKind.Intermediate,
                    ),
                ),
                ChatBlock.Operations(
                    id = "demo-ops-1",
                    durationMs = 6_000L,
                    items = listOf(
                        ChatOp(
                            id = "demo-op-1",
                            kind = ChatOpKind.Tool,
                            name = "符号计算 · solve()",
                            detail = "x² − 5x + 6 = 0",
                        ),
                        ChatOp(
                            id = "demo-op-2",
                            kind = ChatOpKind.Skill,
                            name = "数学推导",
                            detail = "因式分解与求根",
                        ),
                        ChatOp(
                            id = "demo-op-3",
                            kind = ChatOpKind.Tool,
                            name = "函数绘图 · plot()",
                            detail = "y = x² − 5x + 6",
                        ),
                    ),
                ),
                ChatBlock.Segment(
                    id = "demo-seg-2",
                    thinking = ChatThinking(
                        text = "符号计算的结果和手算一致，两个根是 2 和 3；判别式 Δ = 25 − 24 = 1 > 0，也确实有两个不同的实根。\n接下来把极坐标下的积分算出来，验证高斯积分，并准备曲线的代码。",
                        durationMs = 4_000L,
                    ),
                    reply = ChatReply(
                        text = "两个根已经确认，接下来把极坐标下的积分算出来。",
                        kind = ChatReplyKind.Intermediate,
                    ),
                ),
                ChatBlock.Operations(
                    id = "demo-ops-2",
                    durationMs = 8_000L,
                    items = listOf(
                        ChatOp(
                            id = "demo-op-4",
                            kind = ChatOpKind.Tool,
                            name = "极坐标积分校验",
                            detail = "∫ e^(−x²) dx",
                        ),
                        ChatOp(
                            id = "demo-op-5",
                            kind = ChatOpKind.Tool,
                            name = "函数绘图 · plot()",
                            detail = "标注根与顶点",
                        ),
                    ),
                ),
                ChatBlock.Segment(
                    id = "demo-seg-3",
                    thinking = ChatThinking(
                        text = "高斯积分用平方换元：记 I = ∫ e^(−x²) dx 从负无穷到正无穷，则 I² = ∬ e^(−(x²+y²)) dxdy；换成极坐标得 ∫₀^(2π) dθ ∫₀^∞ e^(−r²) r dr = 2π · 1/2 = π，所以 I = √π。\n画图部分：抛物线 y = x² − 5x + 6 = (x − 2.5)² − 0.25，开口向上，顶点是 (2.5, −0.25)，与 x 轴交于 (2, 0) 和 (3, 0)。用 numpy 画曲线并标出两个根。",
                        durationMs = 12_000L,
                    ),
                    reply = ChatReply(
                        text = md(
                            """
                            **求根**

                            用求根公式（等价于因式分解 (x − 2)(x − 3) = 0）：

                            §§
                            x = \frac{5 \pm \sqrt{25 - 24}}{2} = \frac{5 \pm 1}{2}
                            §§

                            所以两个根是 `x₁ = 2`、`x₂ = 3`；抛物线开口向上，顶点在 `(2.5, −0.25)`。

                            **高斯积分**

                            记 §I = \int_{-\infty}^{\infty} e^{-x^2}\,\mathrm{d}x§，平方后换成极坐标：

                            §§
                            \int_{-\infty}^{\infty} e^{-x^2}\,\mathrm{d}x = \sqrt{\pi}
                            §§

                            极坐标下 §I^2 = 2\pi \cdot \frac{1}{2} = \pi§，开方取正值即得 §I = \sqrt{\pi}§。

                            **画图**

                            ```python
                            import numpy as np
                            import matplotlib.pyplot as plt

                            x = np.linspace(0.5, 4.5, 400)
                            y = x**2 - 5*x + 6
                            plt.plot(x, y)
                            plt.scatter([2, 3], [0, 0])
                            plt.axhline(0, linewidth=0.8)
                            plt.show()
                            ```

                            - 根：`(2, 0)` 与 `(3, 0)`
                            - 顶点：`(2.5, −0.25)`
                            - 开口方向：向上
                            """.trimIndent(),
                        ),
                        kind = ChatReplyKind.Final,
                    ),
                ),
            ),
        ),
    )
}
