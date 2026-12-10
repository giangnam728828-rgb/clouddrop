package app.clouddrop.android.data

/**
 * Builds the placeholder list from the same count as the SQL bind arguments.
 * Keeping this in a pure Kotlin helper allows a JVM regression test without Android SQLite.
 */
internal object SqlParameterPlaceholders {
    fun inClause(count: Int): String {
        require(count > 0) { "An IN clause must contain at least one bind argument" }
        return List(count) { "?" }.joinToString(",")
    }
}
