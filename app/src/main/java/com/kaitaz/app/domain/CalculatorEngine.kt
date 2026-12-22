package com.kaitaz.app.domain

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.*

object CalculatorEngine {
    private val MC = MathContext.DECIMAL128
    data class CalcResult(val value: String, val error: Boolean = false, val ms: Long = 0)

    fun evaluate(expression: String): CalcResult {
        val t0 = System.currentTimeMillis()
        return try {
            val cleaned = expression.trim().replace("×", "*").replace("÷", "/").replace("−", "-").replace("Rp", "", ignoreCase = true).replace("_", "")
            require(cleaned.isNotEmpty()) { "Ekspresi kosong" }
            val p = Parser(cleaned)
            val res = p.parseExpression()
            p.expectEnd()
            CalcResult(res.stripTrailingZeros().toPlainString(), false, System.currentTimeMillis() - t0)
        } catch (e: Exception) {
            CalcResult("Error kalkulator: ${e.message ?: "ekspresi tidak valid"}", true, System.currentTimeMillis() - t0)
        }
    }

    private class Parser(private val src: String) {
        private var pos = 0
        private fun skipWs() { while (pos < src.length && src[pos].isWhitespace()) pos++ }
        private fun peek(): Char = if (pos < src.length) src[pos] else '\u0000'
        private fun eat(ch: Char): Boolean { skipWs(); if (peek() == ch) { pos++; return true }; return false }
        fun expectEnd() { skipWs(); if (pos < src.length) throw IllegalArgumentException("Karakter tak terduga '${src[pos]}'") }

        fun parseExpression(): BigDecimal {
            var x = parseTerm()
            while (true) when {
                eat('+') -> x = x.add(parseTerm(), MC)
                eat('-') -> x = x.subtract(parseTerm(), MC)
                else -> return x
            }
        }
        private fun parseTerm(): BigDecimal {
            var x = parsePower()
            while (true) when {
                eat('*') -> x = x.multiply(parsePower(), MC)
                eat('/') -> { val d = parsePower(); if (d.compareTo(BigDecimal.ZERO) == 0) throw ArithmeticException("Pembagian nol"); x = x.divide(d, MC) }
                eat('%') -> { skipWs(); x = if (peek() == '\u0000' || peek() in "+-*/),") x.divide(BigDecimal(100), MC) else x.remainder(parsePower(), MC) }
                else -> return x
            }
        }
        private fun parsePower(): BigDecimal {
            val b = parseUnary()
            return if (eat('^')) {
                val e = parsePower()
                val ei = runCatching { e.intValueExact() }.getOrNull()
                if (ei != null && ei in -999..999) b.pow(ei, MC) else BigDecimal.valueOf(b.toDouble().pow(e.toDouble()))
            } else b
        }
        private fun parseUnary(): BigDecimal = when { eat('+') -> parseUnary(); eat('-') -> parseUnary().negate(); else -> parsePrimary() }
        private fun parsePrimary(): BigDecimal {
            skipWs()
            if (eat('(')) { val v = parseExpression(); if (!eat(')')) throw IllegalArgumentException("Kurung tutup hilang"); return v }
            val start = pos
            if (peek().isDigit() || peek() == '.') {
                while (pos < src.length && (src[pos].isDigit() || src[pos] == '.')) pos++
                if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                    pos++; if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                    while (pos < src.length && src[pos].isDigit()) pos++
                }
                val v = BigDecimal(src.substring(start, pos))
                return if (eat('%')) v.divide(BigDecimal(100), MC) else v
            }
            if (peek().isLetter()) {
                while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_')) pos++
                val name = src.substring(start, pos).lowercase()
                if (eat('(')) {
                    val args = ArrayList<BigDecimal>()
                    if (!eat(')')) { do { args.add(parseExpression()) } while (eat(',')); if (!eat(')')) throw IllegalArgumentException("Kurung tutup hilang") }
                    return evalFunc(name, args)
                }
                return when (name) { "pi" -> BigDecimal("3.14159265358979323846"); "e" -> BigDecimal("2.71828182845904523536"); else -> throw IllegalArgumentException("Variabel tidak dikenal: $name") }
            }
            throw IllegalArgumentException("Token tidak valid di posisi $pos")
        }
        private fun evalFunc(name: String, a: List<BigDecimal>): BigDecimal {
            fun need(n: Int) { require(a.size >= n) { "$name butuh $n argumen" } }
            return when (name) {
                "sqrt" -> { need(1); BigDecimal.valueOf(sqrt(a[0].toDouble())) }
                "abs" -> { need(1); a[0].abs() }
                "round" -> { need(1); a[0].setScale(if (a.size >= 2) a[1].toInt() else 0, RoundingMode.HALF_UP) }
                "floor" -> { need(1); BigDecimal.valueOf(floor(a[0].toDouble())) }
                "ceil" -> { need(1); BigDecimal.valueOf(ceil(a[0].toDouble())) }
                "sin" -> { need(1); BigDecimal.valueOf(sin(a[0].toDouble())) }
                "cos" -> { need(1); BigDecimal.valueOf(cos(a[0].toDouble())) }
                "tan" -> { need(1); BigDecimal.valueOf(tan(a[0].toDouble())) }
                "log", "log10" -> { need(1); BigDecimal.valueOf(log10(a[0].toDouble())) }
                "ln" -> { need(1); BigDecimal.valueOf(ln(a[0].toDouble())) }
                "pow" -> { need(2); BigDecimal.valueOf(a[0].toDouble().pow(a[1].toDouble())) }
                "min" -> { need(1); a.minOf { it } }
                "max" -> { need(1); a.maxOf { it } }
                "sum" -> a.fold(BigDecimal.ZERO) { acc, v -> acc.add(v, MC) }
                "avg", "mean" -> { need(1); a.fold(BigDecimal.ZERO) { acc, v -> acc.add(v, MC) }.divide(BigDecimal(a.size), MC) }
                "compound" -> { need(3); a[0].multiply(BigDecimal.ONE.add(a[1], MC).pow(a[2].toInt(), MC), MC) }
                "tax" -> { need(2); a[0].multiply(BigDecimal.ONE.add(a[1].divide(BigDecimal(100), MC), MC), MC) }
                "discount" -> { need(2); a[0].multiply(BigDecimal.ONE.subtract(a[1].divide(BigDecimal(100), MC), MC), MC) }
                else -> throw IllegalArgumentException("Fungsi tidak dikenal: $name")
            }
        }
    }
}
