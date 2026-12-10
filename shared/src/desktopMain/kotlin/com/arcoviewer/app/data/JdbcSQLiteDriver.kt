package com.arcoviewer.app.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.throwSQLiteException
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Types

/**
 * Room KMP [SQLiteDriver] backed by Xerial `sqlite-jdbc`, which bundles native binaries for
 * both Windows x64 and Windows ARM64 (as well as macOS and Linux).
 * Unlike `androidx.sqlite:sqlite-bundled`, this runs natively on Windows ARM64 JVMs.
 */
class JdbcSQLiteDriver : SQLiteDriver {
    override fun open(fileName: String): SQLiteConnection {
        if (fileName != ":memory:") {
            File(fileName).parentFile?.mkdirs()
        }
        val url = "jdbc:sqlite:$fileName"
        val conn = wrapJdbc { DriverManager.getConnection(url) }
        try {
            wrapJdbc {
                conn.createStatement().use { st ->
                    st.execute("PRAGMA busy_timeout = 5000")
                }
            }
        } catch (t: Throwable) {
            try {
                conn.close()
            } catch (_: Throwable) {
            }
            throw t
        }
        return JdbcSQLiteConnection(conn)
    }
}

private enum class TxAction {
    NONE,
    BEGIN,
    SAVEPOINT,
    RELEASE,
    COMMIT,
    ROLLBACK_ALL,
}

private class JdbcSQLiteConnection(
    private val conn: Connection,
) : SQLiteConnection {
    private var inOuterTx = false
    private var savepointDepth = 0

    override fun prepare(sql: String): SQLiteStatement {
        val trimmed = sql.trim()
        val upper = trimmed.uppercase()
        val txAction = when {
            upper.startsWith("BEGIN") -> TxAction.BEGIN
            upper.startsWith("SAVEPOINT") -> TxAction.SAVEPOINT
            upper.startsWith("RELEASE") -> TxAction.RELEASE
            upper.startsWith("COMMIT") || upper.startsWith("END") -> TxAction.COMMIT
            upper.startsWith("ROLLBACK") && !isRollbackToSavepoint(upper) -> TxAction.ROLLBACK_ALL
            else -> TxAction.NONE
        }
        return JdbcSQLiteStatement(
            conn = conn,
            sql = trimmed,
            txAction = txAction,
            onTxAction = ::applyTxAction,
        )
    }

    private fun applyTxAction(action: TxAction) {
        when (action) {
            TxAction.NONE -> Unit
            TxAction.BEGIN -> {
                inOuterTx = true
            }
            TxAction.SAVEPOINT -> {
                savepointDepth++
            }
            TxAction.RELEASE -> {
                if (savepointDepth > 0) savepointDepth--
            }
            TxAction.COMMIT, TxAction.ROLLBACK_ALL -> {
                inOuterTx = false
                savepointDepth = 0
            }
        }
    }

    override fun inTransaction(): Boolean = inOuterTx || savepointDepth > 0

    override fun close() {
        wrapJdbc { conn.close() }
    }

    companion object {
        private val ROLLBACK_TO_REGEX = Regex("""^ROLLBACK(\s+TRANSACTION)?\s+TO\b""")

        private fun isRollbackToSavepoint(upperSql: String): Boolean =
            ROLLBACK_TO_REGEX.containsMatchIn(upperSql)
    }
}

private class JdbcSQLiteStatement(
    private val conn: Connection,
    private val sql: String,
    private val txAction: TxAction,
    private val onTxAction: (TxAction) -> Unit,
) : SQLiteStatement {

    private var stmt: PreparedStatement = wrapJdbc { conn.prepareStatement(sql) }
    private var resultSet: ResultSet? = null
    private var executed = false
    private val bindings = mutableMapOf<Int, Any?>()
    private var cachedColumnNames: List<String>? = null

    override fun bindBlob(index: Int, value: ByteArray) = wrapJdbc {
        bindings[index] = value
        stmt.setBytes(index, value)
    }

    override fun bindDouble(index: Int, value: Double) = wrapJdbc {
        bindings[index] = value
        stmt.setDouble(index, value)
    }

    override fun bindLong(index: Int, value: Long) = wrapJdbc {
        bindings[index] = value
        stmt.setLong(index, value)
    }

    override fun bindText(index: Int, value: String) = wrapJdbc {
        bindings[index] = value
        stmt.setString(index, value)
    }

    override fun bindNull(index: Int) = wrapJdbc {
        bindings[index] = null
        stmt.setNull(index, Types.NULL)
    }

    override fun clearBindings() = wrapJdbc {
        bindings.clear()
        stmt.clearParameters()
    }

    override fun step(): Boolean = wrapJdbc {
        if (!executed) {
            val hasRs = stmt.execute()
            executed = true
            onTxAction(txAction)
            if (!hasRs) return@wrapJdbc false
            resultSet = stmt.resultSet
            if (cachedColumnNames == null && resultSet != null) {
                cachedColumnNames = readColumnNames(resultSet!!.metaData)
            }
        }
        val rs = resultSet ?: return@wrapJdbc false
        rs.next()
    }

    override fun reset() = wrapJdbc {
        resultSet?.close()
        resultSet = null
        executed = false
        // Xerial sqlite-jdbc invalidates PreparedStatement metadata after closing a ResultSet,
        // so recreate the statement cleanly when Room reuses a CachedStatement.
        stmt.close()
        stmt = conn.prepareStatement(sql)
        for ((idx, value) in bindings) {
            when (value) {
                null -> stmt.setNull(idx, Types.NULL)
                is ByteArray -> stmt.setBytes(idx, value)
                is Double -> stmt.setDouble(idx, value)
                is Long -> stmt.setLong(idx, value)
                is String -> stmt.setString(idx, value)
            }
        }
    }

    override fun getBlob(index: Int): ByteArray = wrapJdbc { requireRs().getBytes(index + 1) ?: ByteArray(0) }

    override fun getDouble(index: Int): Double = wrapJdbc { requireRs().getDouble(index + 1) }

    override fun getLong(index: Int): Long = wrapJdbc { requireRs().getLong(index + 1) }

    override fun getText(index: Int): String = wrapJdbc { requireRs().getString(index + 1) ?: "" }

    override fun isNull(index: Int): Boolean = wrapJdbc { requireRs().getObject(index + 1) == null }

    override fun getColumnCount(): Int = wrapJdbc {
        ensureColumnNames().size
    }

    override fun getColumnName(index: Int): String = wrapJdbc {
        ensureColumnNames().getOrElse(index) { "" }
    }

    private fun ensureColumnNames(): List<String> {
        cachedColumnNames?.let { return it }
        val md = resultSet?.metaData ?: stmt.metaData
        val names = if (md != null) readColumnNames(md) else emptyList()
        if (names.isNotEmpty()) {
            cachedColumnNames = names
        }
        return names
    }

    private fun readColumnNames(md: java.sql.ResultSetMetaData): List<String> {
        val count = md.columnCount
        if (count <= 0) return emptyList()
        return List(count) { i -> md.getColumnLabel(i + 1) ?: "" }
    }

    override fun getColumnType(index: Int): Int = wrapJdbc {
        val rs = resultSet ?: return@wrapJdbc SQLITE_DATA_NULL
        val obj = rs.getObject(index + 1) ?: return@wrapJdbc SQLITE_DATA_NULL
        when (obj) {
            is Long, is Int, is Short, is Byte -> SQLITE_DATA_INTEGER
            is Double, is Float -> SQLITE_DATA_FLOAT
            is String -> SQLITE_DATA_TEXT
            is ByteArray -> SQLITE_DATA_BLOB
            else -> SQLITE_DATA_TEXT
        }
    }

    override fun close() {
        wrapJdbc {
            try {
                resultSet?.close()
            } finally {
                resultSet = null
                stmt.close()
            }
        }
    }

    private fun requireRs(): ResultSet =
        resultSet ?: throwSQLiteException(1, "Statement has no active ResultSet: $sql")

    companion object {
        private const val SQLITE_DATA_INTEGER = 1
        private const val SQLITE_DATA_FLOAT = 2
        private const val SQLITE_DATA_TEXT = 3
        private const val SQLITE_DATA_BLOB = 4
        private const val SQLITE_DATA_NULL = 5
    }
}

private inline fun <T> wrapJdbc(block: () -> T): T {
    return try {
        block()
    } catch (e: SQLException) {
        val code = if (e.errorCode != 0) e.errorCode else 1
        throwSQLiteException(code, e.message ?: "SQLite JDBC error")
    }
}
