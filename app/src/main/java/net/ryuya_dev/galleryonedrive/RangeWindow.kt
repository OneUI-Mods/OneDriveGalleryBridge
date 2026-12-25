package net.ryuya_dev.galleryonedrive

import java.io.EOFException

/** 開いたファイルごとに原本をメモリ内だけで先読みする。 */
internal class RangeWindow(private val capacity: Int = 256 * 1024) {
    init { require(capacity > 0) }

    private var start = -1L
    private var length = 0
    private val bytes = ByteArray(capacity)

    @Synchronized
    fun read(offset: Long, output: ByteArray, count: Int, total: Long,
        fetch: (Long, ByteArray, Int) -> Int): Int {
        require(offset >= 0 && count in 0..output.size && total >= 0)
        if (count == 0 || offset >= total) return 0
        val target = minOf(count.toLong(), total - offset).toInt()
        var copied = 0
        while (copied < target) {
            val current = offset + copied
            if (length == 0 || current < start || current - start >= length) {
                // 取得途中でバッファが上書きされても、旧位置・新位置のどちらにも再利用しない。
                length = 0
                start = -1L
                val requested = minOf(capacity.toLong(), total - current).toInt()
                val received = fetch(current, bytes, requested)
                if (received != requested) throw EOFException("Incomplete media range")
                start = current
                length = received
            }
            val position = (current - start).toInt()
            val chunk = minOf(target - copied, length - position)
            System.arraycopy(bytes, position, output, copied, chunk)
            copied += chunk
        }
        return copied
    }

    @Synchronized
    fun clear() {
        start = -1
        length = 0
    }
}
