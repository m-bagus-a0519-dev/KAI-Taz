package com.kaitaz.app.domain

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.*

/**
 * Kalkulator BigDecimal. Angka boleh ditulis gaya program (1500000.5) maupun Indonesia (1.500.000,5),
 * termasuk satuan rb/ribu, jt/juta, m/miliar, dan triliun. Angka yang benar-benar ambigu ditolak dengan
 * pesan jelas, bukan ditebak diam-diam.
 */
object CalculatorEngine {
    private val MC = MathContext.DECIMAL128
    data class CalcResult(val value: String, val error: Boolean = false, val ms: Long = 0)

    fun evaluate(expression: String): CalcResult {
        val t0 = System.currentTimeMillis()
        return try {
            val cleaned = expression.trim().replace("×", "*").replace("÷", "/").replace("−", "-").replace("**", "^")
                .replace(Regex("(?i)\\brp\\.?\\s*"), "").replace(Regex("(?<=\\d)_(?=\\d)"), "")
            require(cleaned.isNotEmpty()) { "Ekspresi kosong" }
            val p = Parser(cleaned)
            val res = p.parseExpression()
            p.expectEnd()
            val plain = res.round(MathContext(30)).stripTrailingZeros().let { if (it.signum() == 0) BigDecimal.ZERO else it }.toPlainString()
            CalcResult(plain, false, System.currentTimeMillis() - t0)
        } catch (e: Exception) {
            CalcResult("Error kalkulator: ${e.message ?: "ekspresi tidak valid"}", true, System.currentTimeMillis() - t0)
        }
    }

    private val DOT_GROUPS = Regex("\\d{1,3}(\\.\\d{3})+")
    private val COMMA_GROUPS = Regex("\\d{1,3}(,\\d{3})+")

    /** Ubah token angka mentah jadi BigDecimal. `indo` = ekspresi ini terbukti memakai format Indonesia. */
    internal fun parseNumber(raw: String, indo: Boolean): BigDecimal {
        val dots = raw.count { it == '.' }; val commas = raw.count { it == ',' }
        val norm = when {
            dots > 0 && commas > 0 -> if (raw.lastIndexOf(',') > raw.lastIndexOf('.')) {
                require(commas == 1 && DOT_GROUPS.matches(raw.substringBefore(','))) { "Angka tidak valid: $raw" }
                raw.replace(".", "").replace(',', '.')
            } else {
                require(dots == 1 && COMMA_GROUPS.matches(raw.substringBefore('.'))) { "Angka tidak valid: $raw" }
                raw.replace(",", "")
            }
            commas > 1 -> { require(COMMA_GROUPS.matches(raw)) { "Angka tidak valid: $raw" }; raw.replace(",", "") }
            commas == 1 -> if (COMMA_GROUPS.matches(raw) && raw.endsWith(",000")) raw.replace(",", "") else raw.replace(',', '.')
            dots > 1 -> { require(DOT_GROUPS.matches(raw)) { "Angka tidak valid: $raw" }; raw.replace(".", "") }
            dots == 1 && DOT_GROUPS.matches(raw) && !raw.startsWith("0") -> when {
                raw.endsWith(".000") -> raw.replace(".", "")
                indo -> throw IllegalArgumentException("Angka \"$raw\" ambigu. Tulis ${raw.replace(".", "")} (ribuan) atau ${raw.replace('.', ',')} (desimal).")
                else -> raw
            }
            else -> raw
        }
        return BigDecimal(norm)
    }

    private class Parser(private val src: String) {
        private var pos = 0
        /** Di dalam kurung fungsi, koma = pemisah argumen (kecuali argumen dipisah titik koma). */
        private var funcDepth = 0
        private val semicolonArgs = src.contains(';')
        private val indo = Regex("\\d{1,3}(\\.\\d{3}){2,}|\\d\\.\\d{3},\\d|\\d{1,3}\\.000(?!\\d)").containsMatchIn(src) ||
            (Regex("\\d,\\d").containsMatchIn(src) && !Regex("[A-Za-z]\\w*\\s*\\(").containsMatchIn(src))

        private fun skipWs() { while (pos < src.length && src[pos].isWhitespace()) pos++ }
        private fun peek(): Char = if (pos < src.length) src[pos] else '\u0000'
        private fun eat(ch: Char): Boolean { skipWs(); if (peek() == ch) { pos++; return true }; return false }
        fun expectEnd() { skipWs(); if (pos < src.length) throw IllegalArgumentException("Karakter tak terduga '${src[pos]}'") }

        /** Setelah '%': diikuti angka/huruf/kurung = modulo, selain itu = persen. */
        private fun percentIsModulo(): Boolean {
            var i = pos; while (i < src.length && src[i].isWhitespace()) i++
            if (i >= src.length || src[i] != '%') return false
            i++; while (i < src.length && src[i].isWhitespace()) i++
            return i < src.length && (src[i].isLetterOrDigit() || src[i] == '(' || src[i] == '.')
        }

        fun parseExpression(): BigDecimal {
            var x = parseTerm()
            while (true) when {
                eat('+') -> x = x.add(parseTerm(), MC)
                eat('-') -> x = x.subtract(parseTerm(), MC)
                else -> return x
            }
        }
        private fun parseTerm(): BigDecimal {
            var x = parseUnary()
            while (true) {
                skipWs()
                x = when {
                    peek() == '%' && percentIsModulo() -> { eat('%'); val d = parseUnary(); if (d.signum() == 0) throw ArithmeticException("Pembagian nol"); x.remainder(d, MC) }
                    eat('%') -> x.divide(BigDecimal(100), MC)
                    eat('*') -> x.multiply(parseUnary(), MC)
                    eat('/') -> { val d = parseUnary(); if (d.signum() == 0) throw ArithmeticException("Pembagian nol"); x.divide(d, MC) }
                    else -> return x
                }
            }
        }
        // Minus lebih lemah daripada pangkat: -2^2 = -(2^2)
        private fun parseUnary(): BigDecimal = when { eat('+') -> parseUnary(); eat('-') -> parseUnary().negate(); else -> parsePower() }
        private fun parsePower(): BigDecimal {
            val b = parsePostfix()
            return if (eat('^')) power(b, parseUnary()) else b
        }
        private fun power(b: BigDecimal, e: BigDecimal): BigDecimal {
            val ei = runCatching { e.intValueExact() }.getOrNull()
            if (ei != null && ei in -9999..9999) { if (b.signum() == 0 && ei < 0) throw ArithmeticException("Pembagian nol"); return b.pow(ei, MC) }
            return dbl(b.toDouble().pow(e.toDouble()))
        }
        private fun parsePostfix(): BigDecimal {
            var v = parsePrimary()
            while (true) { skipWs(); if (peek() == '%' && !percentIsModulo()) { pos++; v = v.divide(BigDecimal(100), MC) } else return v }
        }
        private fun parsePrimary(): BigDecimal {
            skipWs()
            if (eat('(')) {
                val saved = funcDepth; funcDepth = 0
                val v = parseExpression(); funcDepth = saved
                if (!eat(')')) throw IllegalArgumentException("Kurung tutup hilang"); return v
            }
            val start = pos
            if (peek().isDigit() || peek() == '.') {
                val commaOk = funcDepth == 0 || semicolonArgs
                while (pos < src.length && (src[pos].isDigit() || ((src[pos] == '.' || (commaOk && src[pos] == ',')) && pos + 1 < src.length && src[pos + 1].isDigit()))) pos++
                if (pos < src.length && src[pos] == '.') pos++ // "5."
                var numEnd = pos
                if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E') && Regex("[eE][+-]?\\d+").matchAt(src, pos) != null) {
                    pos += Regex("[eE][+-]?\\d+").matchAt(src, pos)!!.value.length; numEnd = pos
                    return BigDecimal(src.substring(start, numEnd))
                }
                val v = parseNumber(src.substring(start, numEnd).trimEnd('.'), indo)
                return v.multiply(unit(), MC)
            }
            if (peek().isLetter()) {
                while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_')) pos++
                val name = src.substring(start, pos).lowercase()
                if (eat('(')) {
                    funcDepth++
                    val args = ArrayList<BigDecimal>()
                    if (!eat(')')) { do { args.add(parseExpression()) } while (eat(if (semicolonArgs) ';' else ',')); if (!eat(')')) throw IllegalArgumentException("Kurung tutup hilang") }
                    funcDepth--
                    return evalFunc(name, args)
                }
                return when (name) { "pi" -> BigDecimal("3.14159265358979323846264338327950"); "e" -> BigDecimal("2.71828182845904523536028747135266"); else -> throw IllegalArgumentException("Variabel tidak dikenal: $name") }
            }
            throw IllegalArgumentException(if (pos >= src.length) "Ekspresi belum lengkap" else "Karakter tak terduga '${peek()}'")
        }
        /** Newton-Raphson: BigDecimal.sqrt() baru ada di Android 13. */
        private fun sqrtOf(v: BigDecimal): BigDecimal {
            require(v.signum() >= 0) { "Akar bilangan negatif" }
            if (v.signum() == 0) return BigDecimal.ZERO
            var x = dbl(sqrt(v.toDouble())); val two = BigDecimal(2)
            repeat(4) { x = x.add(v.divide(x, MC), MC).divide(two, MC) }
            return x
        }
        private fun unit(): BigDecimal {
            val m = Regex("\\s*(ribu|rb|juta|jt|miliar|milyar|triliun)\\b", RegexOption.IGNORE_CASE).matchAt(src, pos) ?: return BigDecimal.ONE
            pos += m.value.length
            return BigDecimal(when (m.groupValues[1].lowercase()) { "ribu", "rb" -> 1_000L; "juta", "jt" -> 1_000_000L; "miliar", "milyar" -> 1_000_000_000L; else -> 1_000_000_000_000L })
        }
        private fun dbl(d: Double): BigDecimal { require(d.isFinite()) { "Hasil bukan angka valid" }; return BigDecimal.valueOf(d) }
        private fun evalFunc(name: String, a: List<BigDecimal>): BigDecimal {
            fun need(n: Int) { require(a.size >= n) { "$name butuh $n argumen" } }
            return when (name) {
                "sqrt", "akar" -> { need(1); sqrtOf(a[0]) }
                "abs" -> { need(1); a[0].abs() }
                "round", "bulat" -> { need(1); a[0].setScale(if (a.size >= 2) a[1].toInt() else 0, RoundingMode.HALF_UP) }
                "floor" -> { need(1); a[0].setScale(0, RoundingMode.FLOOR) }
                "ceil" -> { need(1); a[0].setScale(0, RoundingMode.CEILING) }
                "sin" -> { need(1); dbl(sin(a[0].toDouble())) }
                "cos" -> { need(1); dbl(cos(a[0].toDouble())) }
                "tan" -> { need(1); dbl(tan(a[0].toDouble())) }
                "log", "log10" -> { need(1); dbl(log10(a[0].toDouble())) }
                "ln" -> { need(1); dbl(ln(a[0].toDouble())) }
                "exp" -> { need(1); dbl(exp(a[0].toDouble())) }
                "pow" -> { need(2); power(a[0], a[1]) }
                "min" -> { need(1); a.minOf { it } }
                "max" -> { need(1); a.maxOf { it } }
                "sum" -> a.fold(BigDecimal.ZERO) { acc, v -> acc.add(v, MC) }
                "avg", "mean" -> { need(1); a.fold(BigDecimal.ZERO) { acc, v -> acc.add(v, MC) }.divide(BigDecimal(a.size), MC) }
                "compound" -> { need(3); a[0].multiply(BigDecimal.ONE.add(a[1], MC).pow(a[2].toInt(), MC), MC) }
                "tax" -> { need(2); a[0].multiply(BigDecimal.ONE.add(a[1].divide(BigDecimal(100), MC), MC), MC) }
                "discount" -> { need(2); a[0].multiply(BigDecimal.ONE.subtract(a[1].divide(BigDecimal(100), MC), MC), MC) }
                // cicilan(pokok, bunga % per tahun, jumlah bulan) — anuitas; cicilan_flat = bunga flat
                "cicilan" -> {
                    need(3); val n = a[2].toInt(); require(n > 0) { "Jumlah bulan harus > 0" }
                    val r = a[1].divide(BigDecimal(1200), MC)
                    if (r.signum() == 0) a[0].divide(BigDecimal(n), MC)
                    else a[0].multiply(r, MC).divide(BigDecimal.ONE.subtract(BigDecimal.ONE.add(r, MC).pow(-n, MC), MC), MC)
                }
                "cicilan_flat" -> {
                    need(3); val n = a[2].toInt(); require(n > 0) { "Jumlah bulan harus > 0" }
                    a[0].divide(BigDecimal(n), MC).add(a[0].multiply(a[1], MC).divide(BigDecimal(1200), MC), MC)
                }
                else -> throw IllegalArgumentException("Fungsi tidak dikenal: $name")
            }
        }
    }
}
