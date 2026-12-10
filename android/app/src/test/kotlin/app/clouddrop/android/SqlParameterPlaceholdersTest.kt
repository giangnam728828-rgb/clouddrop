package app.clouddrop.android

import app.clouddrop.android.data.SqlParameterPlaceholders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SqlParameterPlaceholdersTest {

    @Test
    fun fourPendingStatusesProduceFourSqlPlaceholders() {
        assertEquals("?,?,?,?", SqlParameterPlaceholders.inClause(4))
    }

    @Test
    fun oneStatusProducesOneSqlPlaceholder() {
        assertEquals("?", SqlParameterPlaceholders.inClause(1))
    }

    @Test
    fun emptyInClauseIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            SqlParameterPlaceholders.inClause(0)
        }
    }
}
