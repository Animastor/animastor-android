package com.example.animastor.util

/** Files in memory, each with the [V]ersion it has: the ones used longest ago go first when [maxBytes] is exceeded. */
class ByteCache<V>(private val maxBytes: Int) {
    private val files = LinkedHashMap<String, Pair<V, ByteArray>>(16, 0.75f, true)
    private var size = 0

    @Synchronized fun get(key: String): Pair<V, ByteArray>? = files[key]

    @Synchronized fun put(key: String, version: V, bytes: ByteArray) {
        files.remove(key)?.let { size -= it.second.size }
        files[key] = version to bytes
        size += bytes.size
        val oldest = files.entries.iterator()
        while (size > maxBytes && oldest.hasNext()) { size -= oldest.next().value.second.size; oldest.remove() }
    }
}
