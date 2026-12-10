package app.clouddrop.android.upload

/**
 * 分片计划：与后端 backend/worker/src/parts.js 使用完全相同的规则，
 * 两侧都有单元测试防止漂移。
 */
object PartPlan {

    const val MiB: Long = 1024L * 1024L
    const val DEFAULT_PART_SIZE: Long = 64L * MiB
    const val MIN_PART_SIZE: Long = 5L * MiB
    const val MAX_PART_SIZE: Long = 5L * 1024L * MiB
    const val DEFAULT_MAX_PARTS: Int = 10000

    data class Plan(val partSize: Long, val totalParts: Int, val lastPartSize: Long)

    class InvalidSizeException(message: String) : IllegalArgumentException(message)

    fun compute(
        sizeBytes: Long,
        maxParts: Int = DEFAULT_MAX_PARTS,
        defaultPartSize: Long = DEFAULT_PART_SIZE,
        minPartSize: Long = MIN_PART_SIZE,
        maxPartSize: Long = MAX_PART_SIZE,
        step: Long = 8L * MiB,
    ): Plan {
        if (sizeBytes <= 0L) throw InvalidSizeException("文件大小必须大于 0")
        if (maxParts < 1) throw InvalidSizeException("分片上限非法")

        var partSize = defaultPartSize
        var totalParts = ceilDiv(sizeBytes, partSize)

        if (totalParts > maxParts) {
            val raw = ceilDiv(sizeBytes, maxParts.toLong())
            partSize = ceilDiv(raw.toLong(), step) * step
            if (partSize < minPartSize) partSize = minPartSize
            if (partSize > maxPartSize) partSize = maxPartSize
            totalParts = ceilDiv(sizeBytes, partSize)
        }
        if (totalParts > maxParts) throw InvalidSizeException("分片数量超过上限 $maxParts")
        if (totalParts < 1) throw InvalidSizeException("文件太小")

        val lastPartSize = sizeBytes - partSize * (totalParts - 1)
        return Plan(partSize, totalParts, lastPartSize)
    }

    fun lengthOf(partNumber: Int, partSize: Long, sizeBytes: Long): Long {
        val start = (partNumber - 1).toLong() * partSize
        return (sizeBytes - start).coerceAtMost(partSize).coerceAtLeast(0L)
    }

    fun offsetOf(partNumber: Int, partSize: Long): Long = (partNumber - 1).toLong() * partSize

    private fun ceilDiv(a: Long, b: Long): Int = ((a + b - 1) / b).toInt()
}
