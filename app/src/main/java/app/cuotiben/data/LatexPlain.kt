package app.cuotiben.data

/**
 * 把一行里的 LaTeX 变成可读的纯文字（标题、列表、小组件、通知用；正文仍用 KaTeX 渲染）。
 * 例：「不定积分 $\int \frac{dx}{e^x-e^{-x}}$」→「不定积分 ∫ dx/(eˣ−e⁻ˣ)」
 */
object LatexPlain {
    private val symbols = linkedMapOf(
        "\\int" to "∫", "\\iint" to "∬", "\\oint" to "∮", "\\sum" to "∑", "\\prod" to "∏",
        "\\infty" to "∞", "\\partial" to "∂", "\\nabla" to "∇",
        "\\alpha" to "α", "\\beta" to "β", "\\gamma" to "γ", "\\delta" to "δ", "\\Delta" to "Δ",
        "\\epsilon" to "ε", "\\varepsilon" to "ε", "\\theta" to "θ", "\\lambda" to "λ", "\\mu" to "μ",
        "\\pi" to "π", "\\rho" to "ρ", "\\sigma" to "σ", "\\Sigma" to "Σ", "\\tau" to "τ", "\\phi" to "φ",
        "\\varphi" to "φ", "\\omega" to "ω", "\\Omega" to "Ω", "\\xi" to "ξ", "\\eta" to "η", "\\zeta" to "ζ",
        "\\leq" to "≤", "\\le" to "≤", "\\geq" to "≥", "\\ge" to "≥", "\\neq" to "≠", "\\ne" to "≠",
        "\\approx" to "≈", "\\equiv" to "≡", "\\sim" to "~", "\\cdot" to "·", "\\times" to "×", "\\div" to "÷",
        "\\pm" to "±", "\\mp" to "∓", "\\to" to "→", "\\rightarrow" to "→", "\\Rightarrow" to "⇒",
        "\\leftarrow" to "←", "\\Leftrightarrow" to "⇔", "\\in" to "∈", "\\notin" to "∉", "\\subset" to "⊂",
        "\\cup" to "∪", "\\cap" to "∩", "\\forall" to "∀", "\\exists" to "∃", "\\emptyset" to "∅",
        "\\angle" to "∠", "\\perp" to "⊥", "\\parallel" to "∥", "\\circ" to "°", "\\cdots" to "⋯",
        "\\ldots" to "…", "\\dots" to "…", "\\quad" to " ", "\\qquad" to " ",
    )
    private val sup = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴', '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '−' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾', 'n' to 'ⁿ', 'i' to 'ⁱ', 'x' to 'ˣ', 'y' to 'ʸ',
        'a' to 'ᵃ', 'b' to 'ᵇ', 'c' to 'ᶜ', 'd' to 'ᵈ', 'e' to 'ᵉ', 'k' to 'ᵏ', 'm' to 'ᵐ', 't' to 'ᵗ', 'T' to 'ᵀ',
    )
    private val sub = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄', '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎', 'n' to 'ₙ', 'i' to 'ᵢ', 'k' to 'ₖ', 'x' to 'ₓ', 'a' to 'ₐ', 'e' to 'ₑ', 'm' to 'ₘ', 't' to 'ₜ',
    )

    fun hasMath(s: String) = s.contains('$') || s.contains("\\(") || s.contains("\\[") || Regex("\\\\[a-zA-Z]+").containsMatchIn(s)

    fun toPlain(input: String): String {
        if (!hasMath(input)) return input
        var s = input.replace("$$", "").replace("$", "").replace("\\(", "").replace("\\)", "").replace("\\[", "").replace("\\]", "")
        s = s.replace("\\left", "").replace("\\right", "").replace("\\displaystyle", "").replace("\\limits", "")
        s = s.replace(Regex("\\\\[,;:! ]"), " ")
        s = s.replace(Regex("\\\\(mathrm|text|mathbf|mathit|operatorname|boldsymbol)\\s*"), "")
        s = s.replace(Regex("\\\\(sin|cos|tan|cot|sec|csc|arcsin|arccos|arctan|ln|log|lim|exp|max|min|det)\\b")) { it.groupValues[1] }
        // 由内向外反复替换 \frac、\sqrt
        repeat(6) {
            s = s.replace(Regex("\\\\[dt]?frac\\s*\\{([^{}]*)\\}\\s*\\{([^{}]*)\\}")) { m -> "${wrap(m.groupValues[1])}/${wrap(m.groupValues[2])}" }
            s = s.replace(Regex("\\\\sqrt\\s*\\[([^{}\\]]*)\\]\\s*\\{([^{}]*)\\}")) { m -> "${supStr(m.groupValues[1])}√${wrap(m.groupValues[2])}" }
            s = s.replace(Regex("\\\\sqrt\\s*\\{([^{}]*)\\}")) { m -> "√${wrap(m.groupValues[1])}" }
            s = s.replace(Regex("\\^\\{([^{}]*)\\}")) { m -> supStr(m.groupValues[1]) }
            s = s.replace(Regex("_\\{([^{}]*)\\}")) { m -> subStr(m.groupValues[1]) }
        }
        s = s.replace(Regex("\\^([A-Za-z0-9+\\-])")) { m -> supStr(m.groupValues[1]) }
        s = s.replace(Regex("_([A-Za-z0-9])")) { m -> subStr(m.groupValues[1]) }
        for ((k, v) in symbols.entries.sortedByDescending { it.key.length }) s = s.replace(Regex(Regex.escape(k) + "(?![a-zA-Z])"), v)
        s = s.replace("{", "").replace("}", "").replace(Regex("\\\\([a-zA-Z]+)"), "$1").replace("\\", "")
        return s.replace(Regex("[ \\t]{2,}"), " ").trim()
    }

    private fun wrap(x: String): String {
        val t = x.trim()
        return if (t.length <= 1 || t.matches(Regex("[A-Za-z0-9.√∫πθα-ω]+")) || (t.startsWith("(") && t.endsWith(")"))) t else "($t)"
    }
    private fun supStr(x: String): String = if (x.all { it in sup || it == ' ' }) x.filter { it != ' ' }.map { sup[it]!! }.joinToString("") else "^(${x})"
    private fun subStr(x: String): String = if (x.all { it in sub || it == ' ' }) x.filter { it != ' ' }.map { sub[it]!! }.joinToString("") else "_(${x})"
}
