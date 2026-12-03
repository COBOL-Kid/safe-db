package com.safedb.adapter

import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.TransportSecurity
import com.safedb.model.TransportSecurityMode
import com.zaxxer.hikari.pool.HikariPool
import java.io.FileNotFoundException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.KeyStoreException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.sql.SQLException
import java.sql.SQLTimeoutException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConnectionErrorsTest {
    @Test
    fun passwordFailuresMapToAPlainAuthenticationMessage() {
        val cause =
            SQLException("FATAL: password authentication failed for user \"app\"", "28P01", 0)
        val hikari = HikariPool.PoolInitializationException(cause)

        assertEquals(
            "Authentication failed for user app",
            formatConnectionFailure(hikari, sampleConnection(username = "app")),
        )
        assertFalse(formatConnectionFailure(hikari, sampleConnection()).contains("initialize pool"))
    }

    @Test
    fun mysqlAccessDeniedMapsToAuthenticationFailed() {
        val error = SQLException("Access denied for user 'reports'@'localhost'", "28000", 1045)
        assertEquals(
            "Authentication failed for user reports",
            formatConnectionFailure(error, sampleConnection(username = "reports")),
        )
    }

    @Test
    fun unknownHostNamesTheHostAndPort() {
        val hikari =
            HikariPool.PoolInitializationException(UnknownHostException("db.internal.example"))

        assertEquals(
            "Could not connect to db.internal.example:3306",
            formatConnectionFailure(
                hikari,
                sampleConnection(host = "db.internal.example", port = 3306),
            ),
        )
    }

    @Test
    fun connectionRefusedNamesTheHostAndPort() {
        val hikari = HikariPool.PoolInitializationException(ConnectException("Connection refused"))

        assertEquals(
            "Could not connect to 10.0.0.8:5432",
            formatConnectionFailure(hikari, sampleConnection(host = "10.0.0.8", port = 5432)),
        )
    }

    @Test
    fun genericFailuresStillAvoidDriverPoolWording() {
        val hikari = HikariPool.PoolInitializationException(SQLException("Something exploded"))

        val message =
            formatConnectionFailure(hikari, sampleConnection(host = "db.example", port = 1521))
        assertEquals("Could not connect to db.example:1521", message)
        assertFalse(message.contains("initialize pool"))
    }

    @Test
    fun tlsHandshakeFailuresPointAtTheTransportSetting() {
        val handshake = SSLHandshakeException("Unsupported or unrecognized SSL message")
        val cause = SQLException("The connection attempt failed.", "08001", handshake)
        val hikari = HikariPool.PoolInitializationException(cause)

        assertEquals(
            "Could not connect to localhost:5433 " +
                "(TLS handshake failed; check the transport setting)",
            formatConnectionFailure(hikari, sampleConnection(host = "localhost", port = 5433)),
        )
    }

    @Test
    fun walksSqlNextExceptionAndHandlesCyclicThrowableChainsSafely() {
        val root = SQLException("Outer failure", "HY000", 0)
        val next = SQLException("SSL handshake failure", "08001", SSLHandshakeException("boom"))
        root.setNextException(next)

        assertEquals(
            "Could not connect to localhost:5433 (TLS handshake failed; check the transport setting)",
            formatConnectionFailure(root, sampleConnection(port = 5433)),
        )

        val cycleA = RuntimeException("cycle a")
        val cycleB = RuntimeException("cycle b", cycleA)
        cycleA.initCause(cycleB)
        assertEquals(
            "Could not connect to localhost:5432",
            formatConnectionFailure(cycleA, sampleConnection()),
        )

        val sqlCycleA = SQLException("sql cycle a", "HY000", 1)
        val sqlCycleB = SQLException("sql cycle b", "HY000", 2)
        sqlCycleA.setNextException(sqlCycleB)
        sqlCycleB.setNextException(sqlCycleA)
        assertEquals(
            "Could not connect to localhost:5432",
            formatConnectionFailure(sqlCycleA, sampleConnection()),
        )
        assertFalse(isQueryExecutionTimeout(sqlCycleA))
    }

    @Test
    fun sslAndCertificateExceptionsTriggerTlsHintWithout08SqlState() {
        val certError =
            SQLException("Wrapped cert error", "HY000", CertificateException("bad cert"))
        val pathError =
            SQLException(
                "Wrapped path error",
                "HY000",
                CertPathValidatorException("invalid path"),
            )
        val sslDirect = object : SSLException("direct ssl error") {}

        for (error in listOf(certError, pathError, sslDirect)) {
            assertTrue(
                "TLS handshake failed" in formatConnectionFailure(error, sampleConnection()),
                error::class.java.simpleName,
            )
        }
    }

    @Test
    fun dialectSpecificTlsCodesAndUnambiguousMessagesTriggerTlsHint() {
        val mysql3159 =
            HikariPool.PoolInitializationException(
                SQLException(
                    "Connections using insecure transport are prohibited while --require_secure_transport=ON.",
                    "HY000",
                    3159,
                ),
            )
        assertTrue(
            "TLS handshake failed" in
                formatConnectionFailure(mysql3159, sampleConnection(dialect = Dialect.MySql)),
        )

        val generic3159 = SQLException("Unknown vendor error", "HY000", 3159)
        assertFalse(
            "TLS handshake failed" in
                formatConnectionFailure(generic3159, sampleConnection(dialect = Dialect.Postgres)),
        )

        for (code in listOf(17957, 28759, 29024)) {
            val oracleErr =
                SQLException(
                    "ORA-$code: Unable to initialize the key store.",
                    "22023",
                    code,
                    KeyStoreException("SSO not found"),
                )
            assertTrue(
                "TLS handshake failed" in
                    formatConnectionFailure(oracleErr, sampleConnection(dialect = Dialect.Oracle)),
                "ORA-$code",
            )
        }
        val generic17957 = SQLException("Vendor specific 17957", "HY000", 17957)
        assertFalse(
            "TLS handshake failed" in
                formatConnectionFailure(generic17957, sampleConnection(dialect = Dialect.Postgres)),
        )
    }

    @Test
    fun sqlState08HandshakeFragmentsTriggerTlsHintOnlyWith08SqlState() {
        val pgMissingRootCert =
            HikariPool.PoolInitializationException(
                SQLException(
                    "Could not open SSL root certificate file /home/user/.postgresql/root.crt.",
                    "08006",
                    0,
                    FileNotFoundException("No such file"),
                ),
            )
        assertTrue(
            "TLS handshake failed" in
                formatConnectionFailure(pgMissingRootCert, sampleConnection()),
        )

        val non08MissingRoot = SQLException("Could not open SSL root certificate file", "42000", 0)
        assertFalse(
            "TLS handshake failed" in formatConnectionFailure(non08MissingRoot, sampleConnection()),
        )

        for (fragment in
            listOf(
                "Remote host terminated the handshake",
                "Closed connection during handshake",
                "Received fatal alert: handshake_failure",
                "PKIX path building failed",
                "unable to find valid certification path to requested target",
                "No subject alternative DNS name matching host found",
            )) {
            assertTrue(
                "TLS handshake failed" in
                    formatConnectionFailure(
                        SQLException(fragment, "08006", 0),
                        sampleConnection(),
                    ),
                fragment,
            )
            assertFalse(
                "TLS handshake failed" in
                    formatConnectionFailure(
                        SQLException(fragment, "42000", 0),
                        sampleConnection(),
                    ),
                "non-08 $fragment",
            )
        }
    }

    @Test
    fun db2Jcc12ReplyFillTimeoutTriggersTlsHintOnlyWhenTlsIsEnabled() {
        val socketTimeout = SocketTimeoutException("Read timed out")
        val jccDisconnect =
            SQLException(
                "[jcc][t4][2030][11211][4.38.7] A communication error occurred during operations on the connection's underlying socket, socket input stream, \nor socket output stream.  Error location: Reply.fill() - socketInputStream.read (-1).  Message: Read timed out. ERRORCODE=-4499, SQLSTATE=08001",
                "08001",
                -4499,
                socketTimeout,
            )
        val outerTimeout = SQLTimeoutException(jccDisconnect.message, "08001", -4499, jccDisconnect)
        val hikari = HikariPool.PoolInitializationException(outerTimeout)

        val db2Tls =
            sampleConnection(
                dialect = Dialect.Db2,
                port = 50000,
                transportMode = TransportSecurityMode.VerifyIdentity,
            )
        assertEquals(
            "Could not connect to localhost:50000 (TLS handshake failed; check the transport setting)",
            formatConnectionFailure(hikari, db2Tls),
        )

        val db2Plain =
            db2Tls.copy(transportSecurity = TransportSecurity(TransportSecurityMode.Disabled))
        assertEquals(
            "Could not connect to localhost:50000",
            formatConnectionFailure(hikari, db2Plain),
        )

        val pgConnection = sampleConnection(dialect = Dialect.Postgres, port = 5432)
        assertEquals(
            "Could not connect to localhost:5432",
            formatConnectionFailure(hikari, pgConnection),
        )
    }

    @Test
    fun bareSslTextAndAuthOrRefusedErrorsNeverTriggerTlsHint() {
        val bareSsl = SQLException("FATAL: database \"safedb_ssl\" does not exist", "3D000", 0)
        assertEquals(
            "Could not connect to localhost:5432",
            formatConnectionFailure(bareSsl, sampleConnection()),
        )

        val bareSsl08 = SQLException("failed connecting to ssl_lab", "08001", 0)
        assertEquals(
            "Could not connect to localhost:5432",
            formatConnectionFailure(bareSsl08, sampleConnection()),
        )

        val refused = HikariPool.PoolInitializationException(ConnectException("Connection refused"))
        assertEquals(
            "Could not connect to localhost:50000",
            formatConnectionFailure(
                refused,
                sampleConnection(
                    dialect = Dialect.Db2,
                    port = 50000,
                    transportMode = TransportSecurityMode.VerifyIdentity,
                ),
            ),
        )

        val authWithSslText =
            SQLException("SQL30082N Security processing failed during SSL auth", "08001", -30082)
        assertEquals(
            "Authentication failed for user app",
            formatConnectionFailure(authWithSslText, sampleConnection(dialect = Dialect.Db2)),
        )
    }

    @Test
    fun conciseErrorMessageKeepsTheFirstSentenceAndDropsDriverDumps() {
        val dump =
            "An I/O error occurred. Communications link failure\n\n" +
                "The last packet sent successfully to the server was 0 milliseconds ago. " +
                "Caused by: java.net.SocketException: Connection reset"
        assertEquals("An I/O error occurred.", conciseErrorMessage(dump))
        assertTrue(isTimeoutOrConnectionFailure(dump))
        assertEquals("Query failed", conciseErrorMessage("   \n  "))
        assertFalse(isTimeoutOrConnectionFailure("permission denied for table"))
    }

    private fun sampleConnection(
        dialect: Dialect = Dialect.Postgres,
        host: String = "localhost",
        port: Int = 5432,
        username: String = "app",
        transportMode: TransportSecurityMode = TransportSecurityMode.VerifyIdentity,
    ) =
        ConnectionDef(
            id = "c1",
            name = "Demo",
            dialect = dialect,
            host = host,
            port = port,
            database = "app",
            username = username,
            transportSecurity = TransportSecurity(transportMode),
        )
}
