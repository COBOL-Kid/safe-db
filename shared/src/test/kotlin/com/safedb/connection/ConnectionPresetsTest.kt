package com.safedb.connection

import com.safedb.model.TransportSecurityMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConnectionPresetsTest {
    @Test
    fun isLocalHostRecognizesLoopbackForms() {
        assertTrue(isLocalHost("localhost"))
        assertTrue(isLocalHost("127.0.0.1"))
        assertTrue(isLocalHost("::1"))
        assertTrue(isLocalHost("[::1]"))
        assertTrue(isLocalHost("  LOCALHOST  "))
    }

    @Test
    fun isLocalHostRejectsRemoteHosts() {
        assertFalse(isLocalHost("db.example.com"))
        assertFalse(isLocalHost("10.0.0.5"))
    }

    @Test
    fun inferLocationUsesLocalForLoopback() {
        assertEquals(DatabaseLocation.Local, inferLocation("localhost"))
        assertEquals(DatabaseLocation.Cloud, inferLocation("db.example.com"))
    }

    @Test
    fun transportPresetForLocation() {
        assertEquals(
            TransportSecurityMode.Disabled,
            transportPresetForLocation(DatabaseLocation.Local).mode,
        )
        assertEquals(
            TransportSecurityMode.VerifyIdentity,
            transportPresetForLocation(DatabaseLocation.Cloud).mode,
        )
        assertEquals(
            TransportSecurityMode.VerifyIdentity,
            transportPresetForLocation(DatabaseLocation.Organization).mode,
        )
    }

    @Test
    fun formatHostPortBracketsBareIpv6AndAvoidsDoubleBracketing() {
        assertEquals("localhost:5432", formatHostPort("localhost", 5432))
        assertEquals("127.0.0.1:3306", formatHostPort("127.0.0.1", 3306))
        assertEquals("db.example.com:1433", formatHostPort("  db.example.com  ", 1433))
        assertEquals("[::1]:5432", formatHostPort("::1", 5432))
        assertEquals("[::1]:5432", formatHostPort("[::1]", 5432))
        assertEquals("[::1]:5432", formatHostPort("  ::1  ", 5432))
        assertEquals("[2001:db8::1]:1521", formatHostPort("2001:db8::1", 1521))
        assertEquals("[2001:db8::1]:1521", formatHostPort("[2001:db8::1]", 1521))
        assertEquals("[::ffff:192.0.2.1]:50000", formatHostPort("::ffff:192.0.2.1", 50000))
    }
}
