package net.ryuya_dev.galleryonedrive

/** Small per-open-file read-ahead window; never persists original media. */
internal class RangeWindow(private val capacity: Int = 256 * 1024) {
    private var start = -1L
    private var length = 0
    private val bytes = ByteArray(capacity)

    init { require(capacity > 0) }

    @Synchronized
    fun read(offset: Long, output: ByteArray, count: Int, total: Long,
        fetch: (Long, ByteArray, Int) -> Int): Int {
        require(offset >= 0 && count in 0..output.size && total >= 0)
        if (count == 0 || offset >= total) return 0
        if (offset < start || offset - start >= length) {
            start = offset
            length = fetch(offset, bytes, minOf(capacity.toLong(), total - offset).toInt())
            if (length <= 0) {
                start = -1
                length = 0
                return 0
            }
        }
        val position = (offset - start).toInt()
        val copied = minOf(count, length - position)
        System.arraycopy(bytes, position, output, 0, copied)
        return copied
    }

    @Synchronized
    fun clear() {
        start = -1
        length = 0
    }
}
