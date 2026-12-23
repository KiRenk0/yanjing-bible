package org.yanjing.app.core.semantic

import org.yanjing.app.core.VerseKey
import java.io.InputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.PriorityQueue

data class SemanticCandidate(val key: VerseKey, val cosine: Float)
class SemanticIndex(input: InputStream) {
    val count: Int
    val dimensions: Int
    private val keys: IntArray
    private val inverseNorms: FloatArray
    private val vectors: ByteArray
    init {
        IndexRows(input).use { rows ->
            count = rows.count; dimensions = rows.dimensions
            keys = IntArray(count); inverseNorms = FloatArray(count); vectors = ByteArray(count * dimensions)
            rows.scan({}) { i, encoded, inverse, row ->
                keys[i] = encoded; inverseNorms[i] = inverse
                System.arraycopy(row, ROW_METADATA, vectors, i * dimensions, dimensions)
            }
        }
    }
    fun nearest(query: FloatArray, limit: Int = 60, accepts: (VerseKey) -> Boolean = { true }, checkpoint: () -> Unit = {}, include: Set<VerseKey> = emptySet()): List<SemanticCandidate> {
        require(query.size == dimensions && query.all { it.isFinite() })
        require(limit > 0)
        // Multiple passages may point to one long verse. Keep its best score, then rank unique verses.
        val best = HashMap<VerseKey, Float>()
        for (row in 0 until count) {
            if (row % 128 == 0) checkpoint()
            val encoded = keys[row]
            val key = decode(encoded)
            if (!accepts(key)) continue
            var dot = 0f
            val base = row * dimensions
            for (j in 0 until dimensions) dot += vectors[base + j].toInt() * query[j]
            val score = (dot * inverseNorms[row]).coerceIn(-1f, 1f)
            if (score > (best[key] ?: Float.NEGATIVE_INFINITY)) best[key] = score
        }
        val heap = PriorityQueue<SemanticCandidate>(compareBy { it.cosine })
        best.forEach { (key, score) ->
            if (heap.size < limit) heap.add(SemanticCandidate(key,score))
            else if (score > heap.element().cosine) { heap.poll(); heap.add(SemanticCandidate(key,score)) }
        }
        val recalled = include.mapNotNull { key -> best[key]?.let { SemanticCandidate(key,it) } }
        return (heap + recalled).distinctBy { it.key }.sortedByDescending { it.cosine }
    }

    companion object {
        /** The bundled Chinese model and the optional English model. */
        private val DIMENSIONS = setOf(512, 384)
        private const val ROW_METADATA = 8
        const val MIN_COSINE = 0.53f
        const val MAX_SCORE_GAP = 0.10f

        private fun decode(value: Int) = VerseKey(value / 1_000_000, (value / 1000) % 1000, value % 1000)

        // Return each dequantized unit block in file order. Matching uses the maximum
        // cosine over all source/target block pairs for a verse, without averaging.
        fun vectorsFor(input: InputStream, keys: Set<VerseKey>, checkpoint: () -> Unit = {}): List<FloatArray> =
            IndexRows(input).use { rows ->
                buildList {
                    rows.scan(checkpoint) { _, encoded, inverse, row ->
                        if (decode(encoded) in keys) add(FloatArray(rows.dimensions) { row[ROW_METADATA + it] * inverse })
                    }
                }
            }

        fun scan(
            input: InputStream,
            queries: List<FloatArray>,
            excluded: Set<VerseKey> = emptySet(),
            accepts: (VerseKey) -> Boolean = { true },
            limit: Int = 5,
            minimum: Float = MIN_COSINE,
            include: Set<VerseKey> = emptySet(),
            checkpoint: () -> Unit = {}
        ): List<SemanticCandidate> = IndexRows(input).use { rows ->
            require(queries.isNotEmpty() && queries.all { it.size == rows.dimensions && it.all(Float::isFinite) })
            require(limit > 0)
            val order = compareByDescending<SemanticCandidate> { it.cosine }
                .thenBy { it.key.book }.thenBy { it.key.chapter }.thenBy { it.key.verse }
            val best = mutableListOf<SemanticCandidate>()
            val recalled = LinkedHashMap<VerseKey, Float>()
            rows.scan(checkpoint) { _, encoded, inverse, row ->
                val key = decode(encoded)
                if (key !in excluded && accepts(key)) {
                    val score = queries.maxOf { query ->
                        var dot = 0f
                        for (i in query.indices) dot += row[ROW_METADATA + i] * query[i]
                        (dot * inverse).coerceIn(-1f, 1f)
                    }
                    if (key in include && score > (recalled[key] ?: Float.NEGATIVE_INFINITY)) recalled[key] = score
                    if (score >= minimum && (best.size < limit || score >= best.last().cosine)) {
                        val candidate = SemanticCandidate(key, score)
                        val prior = best.indexOfFirst { it.key == key }
                        if (prior >= 0 && best[prior].cosine >= score) return@scan
                        if (prior >= 0) best.removeAt(prior)
                        val position = best.binarySearch(candidate, order).let { if (it < 0) -it - 1 else it }
                        if (position < limit) {
                            best.add(position, candidate)
                            if (best.size > limit) best.removeAt(limit)
                        }
                    }
                }
            }
            val found = best.mapTo(HashSet()) { it.key }
            best + recalled.filterKeys { it !in found }.map { (key, cosine) -> SemanticCandidate(key, cosine) }
        }

        private class IndexRows(input: InputStream) : AutoCloseable {
            private val stream = DataInputStream(input.buffered())
            val dimensions: Int
            val count = try {
                val header = ByteArray(20).also(stream::readFully)
                require(String(header, 0, 8, Charsets.US_ASCII) == "YJSEM001") { "语义索引格式错误" }
                val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).apply { position(8) }
                val rows = buffer.int
                dimensions = buffer.int
                require(rows in 1..60000 && dimensions in DIMENSIONS && buffer.int == 256)
                rows
            } catch (failure: Exception) {
                stream.close()
                throw failure
            }

            fun scan(checkpoint: () -> Unit, visit: (Int, Int, Float, ByteArray) -> Unit) {
                val row = ByteArray(dimensions + ROW_METADATA)
                val buffer = ByteBuffer.wrap(row).order(ByteOrder.LITTLE_ENDIAN)
                repeat(count) { i ->
                    if (i % 128 == 0) checkpoint()
                    stream.readFully(row)
                    val encoded = buffer.getInt(0)
                    val inverse = buffer.getFloat(4)
                    require(inverse.isFinite() && inverse > 0)
                    visit(i, encoded, inverse, row)
                }
                require(stream.read() == -1) { "语义索引包含多余内容" }
                checkpoint()
            }

            override fun close() = stream.close()
        }
    }
}
