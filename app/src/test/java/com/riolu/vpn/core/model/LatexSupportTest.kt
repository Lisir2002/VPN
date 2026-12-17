package com.riolu.vpn.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LatexSupportTest {

    @Test
    fun 整理常见LaTeX别名与标签() {
        val normalized = LatexSupport.normalize(
            "$$\\dfrac{1}{2} + \\operatorname{sgn}(x) \\tag{1} \\label{eq:1}$$",
        )
        assertEquals("\\frac{1}{2} + \\mathrm{sgn}(x) \\quad (1)", normalized)
        assertEquals("\\frac{a}{b}", LatexSupport.normalize("\\tfrac{a}{b}"))
        assertFalse(LatexSupport.normalize("\$\$x^2\$\$").contains("$"))
    }
}
