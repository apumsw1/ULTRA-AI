package com.ultra.assistant.memory

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Deterministic on-device semantic + lexical memory indexer.
 * Computes 64-dimensional hashed token/trigram vectors, cosine similarity,
 * BM25-style term relevance, recency decay, and contradiction/duplicate detection
 * with zero network dependency.
 */
object MemorySemanticIndex {
    private const val DIMENSIONS = 64

    fun tokenize(text: String): List<String> {
        return text.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .split(Regex("\\s+"))
            .map { it.trim() }
            .filter { it.length >= 2 }
    }

    fun embed(text: String): FloatArray {
        val vec = FloatArray(DIMENSIONS)
        val tokens = tokenize(text)
        if (tokens.isEmpty()) return vec

        for (token in tokens) {
            val idx = positiveHash(token) % DIMENSIONS
            vec[idx] += 1.0f
            if (token.length >= 3) {
                for (i in 0..(token.length - 3)) {
                    val tri = token.substring(i, i + 3)
                    val tIdx = positiveHash(tri) % DIMENSIONS
                    vec[tIdx] += 0.45f
                }
            }
        }
        var normSq = 0.0
        for (v in vec) normSq += v * v
        val norm = sqrt(normSq).toFloat()
        if (norm > 0f) {
            for (i in vec.indices) {
                vec[i] /= norm
            }
        }
        return vec
    }

    fun serializeVector(vec: FloatArray): String =
        vec.joinToString(",") { "%.4f".format(java.util.Locale.US, it) }

    fun deserializeVector(raw: String): FloatArray {
        if (raw.isBlank()) return FloatArray(DIMENSIONS)
        val parts = raw.split(",")
        val vec = FloatArray(DIMENSIONS)
        val limit = minOf(parts.size, DIMENSIONS)
        for (i in 0 until limit) {
            vec[i] = parts[i].toFloatOrNull() ?: 0f
        }
        return vec
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
        }
        return dot.coerceIn(0f, 1f)
    }

    fun hybridScore(
        query: String,
        queryVec: FloatArray,
        record: MemoryRecordEntity,
        plainContent: String,
        nowMillis: Long,
        ftsMatched: Boolean
    ): Double {
        val docText = "${record.category} ${record.title} $plainContent"
        val docVec = if (record.embeddingVector.isNotBlank()) {
            deserializeVector(record.embeddingVector)
        } else {
            embed(docText)
        }
        val semantic = cosineSimilarity(queryVec, docVec).toDouble()
        val queryTokens = tokenize(query).toSet()
        val docTokens = tokenize(docText)
        val lexicalHits = if (queryTokens.isEmpty() || docTokens.isEmpty()) {
            0.0
        } else {
            val docSet = docTokens.toSet()
            val overlap = queryTokens.count { q -> docSet.any { d -> d == q || d.startsWith(q) || q.startsWith(d) } }
            (overlap.toDouble() / queryTokens.size.toDouble()) * (1.0 + ln(1.0 + overlap))
        }
        val ftsBoost = if (ftsMatched) 0.35 else 0.0
        val ageDays = ((nowMillis - record.updatedAtMillis).coerceAtLeast(0L) / 86_400_000.0)
        val recencyBoost = exp(-ageDays / 30.0) * 0.25
        val importanceBoost = (record.importance.coerceIn(1, 10) / 10.0) * 0.25
        val pinBoost = if (record.pinned) 0.30 else 0.0

        return (semantic * 0.45) + (lexicalHits * 0.40) + ftsBoost + recencyBoost + importanceBoost + pinBoost
    }

    /**
     * Finds an existing memory that matches the same preference key / subject or is a near-duplicate,
     * allowing clean update/overwrite instead of unbounded duplicate accumulation.
     */
    fun findDuplicateOrContradiction(
        existing: List<Pair<MemoryRecordEntity, String>>,
        newCategory: String,
        newTitle: String,
        newContent: String
    ): MemoryRecordEntity? {
        val newNormContent = newContent.trim().lowercase()
        val newNormTitle = newTitle.trim().lowercase()
        val newVec = embed("$newTitle $newContent")
        val newSubjectKey = extractSubjectKey(newContent)

        for ((record, plainContent) in existing) {
            val oldNorm = plainContent.trim().lowercase()
            if (oldNorm == newNormContent) return record
            if (record.category.equals(newCategory, ignoreCase = true) &&
                newNormTitle.isNotBlank() &&
                newNormTitle != "session note" &&
                newNormTitle != "saved memory" &&
                record.title.trim().lowercase() == newNormTitle
            ) {
                return record
            }
            if (newSubjectKey != null && extractSubjectKey(plainContent) == newSubjectKey) {
                return record
            }
            val oldVec = if (record.embeddingVector.isNotBlank()) {
                deserializeVector(record.embeddingVector)
            } else {
                embed("${record.title} $plainContent")
            }
            if (cosineSimilarity(newVec, oldVec) >= 0.90f) {
                return record
            }
        }
        return null
    }

    fun extractSubjectKey(text: String): String? {
        val lower = text.trim().lowercase()
        val patterns = listOf(
            Regex("^(my|user's|user)\\s+(favorite\\s+\\w+|preferred\\s+\\w+|city|hometown|language|job|profession|role|timezone|theme|goal)\\s+(?:is|are|=|:)"),
            Regex("^(i\\s+(?:live in|work as|prefer|use|like))\\b"),
            Regex("^(আমার\\s+(?:পছন্দের\\s+\\S+|শহর|কাজ|ভাষা))\\b"),
            Regex("^(मेरा\\s+(?:पसंदीदा\\s+\\S+|शहर|काम|भाषा))\\b")
        )
        for (p in patterns) {
            val m = p.find(lower)
            if (m != null) {
                return m.value.replace(Regex("\\s+"), "_")
            }
        }
        return null
    }

    fun buildSafeFtsQuery(query: String): String {
        val tokens = tokenize(query).take(6)
        return tokens.joinToString(" OR ") { token -> "\"${token.replace("\"", "")}\"*" }
    }

    private fun positiveHash(token: String): Int {
        var h = 0x811c9dc5.toInt()
        for (ch in token) {
            h = h xor ch.code
            h *= 0x01000193
        }
        return h and 0x7FFFFFFF
    }
}
