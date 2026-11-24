package com.xallor.server

import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.sql.Statement
import kotlin.test.*

class AccountConnectionTest {
    @Test fun `configuration failure closes the acquired connection at every setup stage`() {
        for (stage in 0..3) {
            val failure = SQLException("controlled configuration failure")
            val jdbc = ControlledJdbc(stage, failure)
            assertSame(failure, assertFailsWith<SQLException> { configureAccountConnection(jdbc.connection) })
            assertEquals(1, jdbc.connectionCloses, "stage $stage")
            assertEquals(if (stage == 0) 0 else 1, jdbc.statementCloses, "stage $stage")
            assertTrue(failure.suppressed.isEmpty())
        }
    }

    @Test fun `statement close failure also closes the acquired connection`() {
        val failure = SQLException("controlled statement close failure")
        val jdbc = ControlledJdbc(statementCloseFailure = failure)
        assertSame(failure, assertFailsWith<SQLException> { configureAccountConnection(jdbc.connection) })
        assertEquals(1, jdbc.statementCloses)
        assertEquals(1, jdbc.connectionCloses)
    }

    @Test fun `initialization exception stays primary when statement and connection cleanup also fail`() {
        val failure = SQLException("controlled configuration failure")
        val statementFailure = SQLException("controlled statement close failure")
        val connectionFailure = SQLException("controlled connection close failure")
        val jdbc = ControlledJdbc(2, failure, statementFailure, connectionFailure)
        assertSame(failure, assertFailsWith<SQLException> { configureAccountConnection(jdbc.connection) })
        assertEquals(listOf(statementFailure, connectionFailure), failure.suppressed.toList())
        assertEquals(1, jdbc.statementCloses)
        assertEquals(1, jdbc.connectionCloses)
    }

    @Test fun `initialization errors are rethrown after connection cleanup`() {
        val failure = AssertionError("controlled driver error")
        val jdbc = ControlledJdbc(1, failure)
        assertSame(failure, assertFailsWith<AssertionError> { configureAccountConnection(jdbc.connection) })
        assertEquals(1, jdbc.connectionCloses)
    }

    @Test fun `a driver rethrowing the primary error on close cannot mask it with self suppression`() {
        val failure = SQLException("controlled reused failure")
        val jdbc = ControlledJdbc(0, failure, connectionCloseFailure = failure)
        assertSame(failure, assertFailsWith<SQLException> { configureAccountConnection(jdbc.connection) })
        assertEquals(1, jdbc.connectionCloses)
        assertTrue(failure.suppressed.isEmpty())
    }

    @Test fun `successful SQLite configuration leaves the connection owned by its caller`() {
        Class.forName("org.sqlite.JDBC")
        val acquired = DriverManager.getConnection("jdbc:sqlite::memory:")
        try {
            configureAccountConnection(acquired).use { db ->
                assertSame(acquired, db)
                assertFalse(db.isClosed)
                assertEquals(1, db.one("PRAGMA foreign_keys") { it.getInt(1) })
                assertEquals(5000, db.one("PRAGMA busy_timeout") { it.getInt(1) })
                assertEquals(2, db.one("PRAGMA synchronous") { it.getInt(1) })
                db.update("CREATE TABLE parent(id INTEGER PRIMARY KEY)")
                db.update("CREATE TABLE child(parent_id INTEGER REFERENCES parent(id))")
                assertFailsWith<SQLException> { db.update("INSERT INTO child VALUES (1)") }
            }
            assertTrue(acquired.isClosed)
        } finally { acquired.close() }
    }

    /** Only the JDBC boundary is controlled; all setup and cleanup is production code. */
    private class ControlledJdbc(
        private val failingStage: Int = -1,
        private val setupFailure: Throwable = SQLException("controlled configuration failure"),
        private val statementCloseFailure: Throwable? = null,
        private val connectionCloseFailure: Throwable? = null,
    ) {
        var connectionCloses = 0
            private set
        var statementCloses = 0
            private set
        private var stage = 0
        private fun failAtStage() { if (stage++ == failingStage) throw setupFailure }
        private val statement = Proxy.newProxyInstance(Statement::class.java.classLoader, arrayOf(Statement::class.java)) { _, method, _ ->
            when (method.name) {
                "execute" -> { failAtStage(); false }
                "close" -> { statementCloses++; statementCloseFailure?.let { throw it }; null }
                else -> throw UnsupportedOperationException(method.name)
            }
        } as Statement
        val connection = Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java)) { _, method, _ ->
            when (method.name) {
                "createStatement" -> { failAtStage(); statement }
                "close" -> { connectionCloses++; connectionCloseFailure?.let { throw it }; null }
                else -> throw UnsupportedOperationException(method.name)
            }
        } as Connection
    }
}
