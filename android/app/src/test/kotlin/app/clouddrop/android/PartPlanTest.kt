package app.clouddrop.android

import app.clouddrop.android.upload.PartPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分片规则必须与后端 backend/worker/src/parts.js 完全一致，
 * 后端有 parts.test.mjs 覆盖同一组用例，两边任何一侧改动都会被测试抓住。
 */
class PartPlanTest {

    private val mib = 1024L * 1024L

    @Test
    fun smallFileUsesOnePartOfDefaultSize() {
        val plan = PartPlan.compute(1024)
        assertEquals(PartPlan.DEFAULT_PART_SIZE, plan.partSize)
        assertEquals(1, plan.totalParts)
        assertEquals(1024L, plan.lastPartSize)
    }

    @Test
    fun exactMultipleDoesNotCreateEmptyPart() {
        val plan = PartPlan.compute(64 * mib)
        assertEquals(1, plan.totalParts)
        assertEquals(64 * mib, plan.lastPartSize)

        val plan2 = PartPlan.compute(64 * mib + 1)
        assertEquals(2, plan2.totalParts)
        assertEquals(1L, plan2.lastPartSize)
    }

    @Test
    fun typicalSizesStayAt64MiB() {
        for (size in listOf(500 * mib, 1024 * mib, 5 * 1024 * mib)) {
            val plan = PartPlan.compute(size)
            assertEquals(64 * mib, plan.partSize)
            assertTrue(plan.totalParts <= 10000)
        }
    }

    @Test
    fun hugeFileIncreasesPartSizeToStayUnderLimit() {
        val plan = PartPlan.compute(700 * 1024 * mib)
        assertTrue("parts=${plan.totalParts}", plan.totalParts <= 10000)
        assertTrue(plan.partSize > 64 * mib)
        assertEquals(0L, plan.partSize % (8 * mib))
        assertTrue(plan.partSize >= 5 * mib)
    }

    @Test
    fun maxFileSizeStillFits() {
        val plan = PartPlan.compute(5 * 1024 * 1024 * mib) // 5TiB
        assertTrue(plan.totalParts <= 10000)
        assertTrue(plan.partSize <= 5 * 1024 * mib)
    }

    @Test(expected = PartPlan.InvalidSizeException::class)
    fun zeroSizeRejected() {
        PartPlan.compute(0)
    }

    @Test
    fun partOffsetsAndLengths() {
        val size = 10 * mib
        val plan = PartPlan.compute(size, defaultPartSize = 4 * mib)
        assertEquals(3, plan.totalParts)
        assertEquals(0L, PartPlan.offsetOf(1, plan.partSize))
        assertEquals(4 * mib, PartPlan.lengthOf(1, plan.partSize, size))
        assertEquals(8 * mib, PartPlan.offsetOf(3, plan.partSize))
        assertEquals(2 * mib, PartPlan.lengthOf(3, plan.partSize, size))
    }
}
