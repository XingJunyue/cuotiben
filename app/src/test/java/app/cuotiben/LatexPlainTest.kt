package app.cuotiben

import app.cuotiben.data.LatexPlain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LatexPlainTest {
    @Test fun plainTextUnchanged() = assertEquals("求极限", LatexPlain.toPlain("求极限"))

    @Test fun integralFraction() {
        val out = LatexPlain.toPlain("不定积分 \$\\int \\frac{dx}{e^x-e^{-x}}\$")
        assertEquals("不定积分 ∫ dx/(eˣ-e⁻ˣ)", out)
    }

    @Test fun noBackslashOrDollarLeft() {
        val out = LatexPlain.toPlain("设 \\(f(x)=\\sqrt{x^2+1}\\)，求 \$\\lim_{x\\to\\infty} \\frac{\\sin x}{x}\$")
        assertFalse(out, out.contains('\\') || out.contains('$') || out.contains('{'))
    }

    @Test fun greekAndRelations() = assertEquals("α ≤ β", LatexPlain.toPlain("\$\\alpha \\le \\beta\$"))
}
