package com.kaitaz.app.domain

object TextDiff {
    /** Perbedaan per baris: ' ' sama, '-' hanya di lama, '+' hanya di baru. */
    fun lines(old: String, new: String, maxLines: Int = 1500): List<Pair<Char, String>> {
        val a = old.split('\n').take(maxLines); val b = new.split('\n').take(maxLines)
        var s = 0; while (s < a.size && s < b.size && a[s] == b[s]) s++
        var e = 0; while (e < a.size - s && e < b.size - s && a[a.size - 1 - e] == b[b.size - 1 - e]) e++
        val x = a.subList(s, a.size - e); val y = b.subList(s, b.size - e)
        val out = ArrayList<Pair<Char, String>>(); a.take(s).forEach { out.add(' ' to it) }
        val lcs = Array(x.size + 1) { IntArray(y.size + 1) }
        for (i in x.indices.reversed()) for (j in y.indices.reversed()) lcs[i][j] = if (x[i] == y[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        var i = 0; var j = 0
        while (i < x.size || j < y.size) when {
            i < x.size && j < y.size && x[i] == y[j] -> { out.add(' ' to x[i]); i++; j++ }
            i < x.size && (j == y.size || lcs[i + 1][j] >= lcs[i][j + 1]) -> { out.add('-' to x[i]); i++ }
            else -> { out.add('+' to y[j]); j++ }
        }
        a.takeLast(e).forEach { out.add(' ' to it) }
        return out
    }
}
