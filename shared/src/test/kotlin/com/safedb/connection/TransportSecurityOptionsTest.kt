package com.safedb.connection

import com.safedb.model.Dialect
import com.safedb.model.TransportSecurityMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TransportSecurityOptionsTest {
    @Test
    fun transportOptionsForMatchesDialectCapabilities() {
        val pg = transportOptionsFor(Dialect.Postgres)
        assertEquals(
            listOf(
                TransportSecurityMode.VerifyIdentity,
                TransportSecurityMode.VerifyCa,
                TransportSecurityMode.EncryptOnly,
                TransportSecurityMode.Disabled,
            ),
            pg.map { it.value },
        )
        assertTrue(pg.first().recommended)
        assertFalse(pg.drop(1).any { it.recommended })

        assertEquals(pg, transportOptionsFor(Dialect.MySql))

        val mssql = transportOptionsFor(Dialect.Mssql)
        assertEquals(
            listOf(
                TransportSecurityMode.VerifyIdentity,
                TransportSecurityMode.EncryptOnly,
                TransportSecurityMode.Disabled,
            ),
            mssql.map { it.value },
        )

        val oracle = transportOptionsFor(Dialect.Oracle)
        assertEquals(
            listOf(
                TransportSecurityMode.VerifyIdentity,
                TransportSecurityMode.VerifyCa,
                TransportSecurityMode.Disabled,
            ),
            oracle.map { it.value },
        )
        assertTrue(oracle.all { it.label.startsWith("TCPS") })

        val db2 = transportOptionsFor(Dialect.Db2)
        assertEquals(
            listOf(TransportSecurityMode.VerifyIdentity, TransportSecurityMode.Disabled),
            db2.map { it.value },
        )
        assertTrue(db2.first().description.contains("sslConnection"))
    }

    @Test
    fun displayedAndNormalizedTransportModesMapUnsupportedModes() {
        assertEquals(
            TransportSecurityMode.VerifyIdentity,
            displayedTransportMode(Dialect.Mssql, TransportSecurityMode.VerifyCa),
        )
        assertEquals(
            TransportSecurityMode.VerifyCa,
            normalizedTransportMode(Dialect.Oracle, TransportSecurityMode.EncryptOnly),
        )
        assertEquals(
            TransportSecurityMode.VerifyIdentity,
            displayedTransportMode(Dialect.Db2, TransportSecurityMode.VerifyCa),
        )
        assertEquals(
            TransportSecurityMode.VerifyIdentity,
            normalizedTransportMode(Dialect.Db2, TransportSecurityMode.EncryptOnly),
        )

        assertEquals(
            TransportSecurityMode.VerifyCa,
            displayedTransportMode(Dialect.Postgres, TransportSecurityMode.VerifyCa),
        )
        assertEquals(
            TransportSecurityMode.Disabled,
            normalizedTransportMode(Dialect.Db2, TransportSecurityMode.Disabled),
        )
        assertEquals(
            TransportSecurityMode.EncryptOnly,
            normalizedTransportMode(Dialect.MySql, TransportSecurityMode.EncryptOnly),
        )
    }

    @Test
    fun compatibilityWarningsOnlyAppearForMappedModes() {
        assertTrue(
            transportCompatibilityWarning(Dialect.Mssql, TransportSecurityMode.VerifyCa)!!.contains(
                "SQL Server",
            ),
        )
        assertTrue(
            transportCompatibilityWarning(Dialect.Oracle, TransportSecurityMode.EncryptOnly)!!
                .contains("Oracle"),
        )
        assertTrue(
            transportCompatibilityWarning(Dialect.Db2, TransportSecurityMode.VerifyCa)!!.contains(
                "Db2",
            ),
        )
        assertTrue(
            transportCompatibilityWarning(Dialect.Db2, TransportSecurityMode.EncryptOnly)!!
                .contains("Db2"),
        )

        assertNull(
            transportCompatibilityWarning(Dialect.Mssql, TransportSecurityMode.VerifyIdentity),
        )
        assertNull(transportCompatibilityWarning(Dialect.Oracle, TransportSecurityMode.VerifyCa))
        assertNull(transportCompatibilityWarning(Dialect.Db2, TransportSecurityMode.Disabled))
        assertNull(
            transportCompatibilityWarning(Dialect.Postgres, TransportSecurityMode.EncryptOnly),
        )
    }
}
