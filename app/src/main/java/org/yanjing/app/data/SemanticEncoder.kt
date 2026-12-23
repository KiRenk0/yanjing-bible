package org.yanjing.app.data

import java.io.Closeable

interface SemanticEncoder : Closeable {
    suspend fun encode(text: String): FloatArray
    suspend fun encodeEnglish(text: String): FloatArray = error("English pack unavailable")
    override fun close() {}
}
