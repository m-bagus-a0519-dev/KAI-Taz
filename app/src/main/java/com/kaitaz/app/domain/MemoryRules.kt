package com.kaitaz.app.domain

import com.kaitaz.app.data.db.MemoryEntity

object MemoryRules {
    private val CORE = Regex("nama|panggil|bahasa|gaya", RegexOption.IGNORE_CASE)
    fun coreByDefault(key: String) = CORE.containsMatchIn(key)
    /** "Laptop", "laptop_ku", dan "laptopnya" dianggap kunci yang sama; "laptop kerja" tidak. */
    fun sameKey(a: String, b: String): Boolean = norm(a) == norm(b)
    private fun norm(k: String) = LocalSearch.terms(k.replace('_', ' ')).filter { it != "ku" && it != "saya" }.sorted()
    fun pick(all: List<MemoryEntity>, query: String, limit: Int): List<MemoryEntity> {
        val core = all.filter { it.core }.take(20); val rest = all - core.toSet()
        if (rest.size <= 4) return core + rest // sedikit sekali: lebih murah dikirim daripada salah pilih
        val by = rest.associateBy { it.workspaceId + "/" + it.key }
        return core + LocalSearch.rank(query, by.map { (id, m) -> LocalSearch.Doc(id, m.key.replace('_', ' '), m.value) }, limit).mapNotNull { by[it.id] }
    }
}
