package com.kaitaz.app.domain

import com.kaitaz.app.data.db.ModelEntity
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToLong

object Tokens {
    fun estimate(text: String?): Int = if (text.isNullOrEmpty()) 0 else ((text.length + 3) / 4).coerceAtLeast(1)
}

data class CostBreakdown(
    val inputCost: Double,
    val cacheCost: Double,
    val outputCost: Double,
    val total: Double,
    val currency: String,
    val rupiah: Long
)

object Cost {
    private val idLocale = Locale.forLanguageTag("id-ID")

    private fun sanitizePricePer1M(v: Double, currency: String): Double {
        if (v <= 0.0) return 0.0
        // Self-heal tarif IDR yang sebelumnya terlanjur dikali 1.000.000 saat sinkronisasi
        return if (currency.equals("IDR", true) && v >= 50_000_000.0) v / 1_000_000.0 else v
    }

    fun calculate(
        promptTokens: Int,
        completionTokens: Int,
        cachedTokens: Int = 0,
        model: ModelEntity?,
        usdToIdr: Double = 16_200.0
    ): CostBreakdown {
        if (model == null) return CostBreakdown(0.0, 0.0, 0.0, 0.0, "IDR", 0L)
        if (model.id.endsWith(":free", ignoreCase = true)) {
            return CostBreakdown(0.0, 0.0, 0.0, 0.0, model.currency, 0L)
        }
        val cur = model.currency.uppercase()
        val inRate = sanitizePricePer1M(model.inputPricePer1M, cur)
        val outRate = sanitizePricePer1M(model.outputPricePer1M, cur)
        val rawCache = sanitizePricePer1M(model.cacheReadPricePer1M, cur)
        val cached = cachedTokens.coerceIn(0, promptTokens)
        val uncachedPrompt = (promptTokens - cached).coerceAtLeast(0)
        val inCost = (uncachedPrompt / 1_000_000.0) * inRate
        val cacheRate = if (rawCache > 0.0) rawCache else inRate
        val cCost = (cached / 1_000_000.0) * cacheRate
        val outCost = (completionTokens / 1_000_000.0) * outRate
        val total = inCost + cCost + outCost
        val rp = if (cur.equals("USD", true)) (total * usdToIdr).roundToLong() else total.roundToLong()
        return CostBreakdown(inCost, cCost, outCost, total, cur, rp)
    }

    fun rupiah(
        promptTokens: Int,
        completionTokens: Int,
        model: ModelEntity?,
        usdToIdr: Double = 16_200.0,
        cachedTokens: Int = 0
    ): Long? {
        if (model == null) return null
        return calculate(promptTokens, completionTokens, cachedTokens, model, usdToIdr).rupiah
    }

    fun format(rp: Long?): String = "Rp${NumberFormat.getNumberInstance(idLocale).format(rp ?: 0L)}"

    fun formatCurrency(amount: Double, currency: String): String {
        if (amount <= 0.0) return if (currency.equals("USD", true)) "$0" else "Rp0"
        return if (currency.equals("USD", true)) {
            when {
                amount < 0.01 -> "$%.4f".format(Locale.US, amount)
                amount < 1.0 -> "$%.3f".format(Locale.US, amount)
                else -> "$%.2f".format(Locale.US, amount)
            }
        } else {
            when {
                amount < 1.0 -> "Rp%.2f".format(idLocale, amount)
                else -> "Rp${NumberFormat.getNumberInstance(idLocale).format(amount.roundToLong())}"
            }
        }
    }

    fun formatRate(model: ModelEntity): String {
        if (model.id.endsWith(":free", true)) return "Gratis (:free)"
        val inRate = sanitizePricePer1M(model.inputPricePer1M, model.currency)
        val outRate = sanitizePricePer1M(model.outputPricePer1M, model.currency)
        if (inRate <= 0.0 && outRate <= 0.0) return "Tarif belum diisi"
        val inp = formatCurrency(inRate, model.currency)
        val out = formatCurrency(outRate, model.currency)
        return "$inp / $out per 1M"
    }

    fun formatTokens(n: Long): String = when {
        n >= 1_000_000 -> "%.1fM".format(n / 1_000_000.0)
        n >= 1_000 -> "%.1fk".format(n / 1_000.0)
        else -> n.toString()
    }
}
