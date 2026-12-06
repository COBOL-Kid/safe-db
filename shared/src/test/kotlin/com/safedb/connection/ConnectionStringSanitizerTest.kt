package com.safedb.connection

import kotlin.test.Test
import kotlin.test.assertEquals

class ConnectionStringSanitizerTest {
    @Test
    fun scrubsUnrecognizedUriAndDb2BestEffortPasswords() {
        assertEquals("", sanitizeBestEffortConnectionString("   "))
        assertEquals(
            "custom://user@host:1234/db?password=&token=1",
            sanitizeBestEffortConnectionString(
                "custom://user:topsecret@host:1234/db?password=abc&token=1",
            ),
        )
        assertEquals(
            "jdbc:db2://127.0.0.1:50000/SAFEDB:password=;broken",
            sanitizeBestEffortConnectionString(
                "jdbc:db2://127.0.0.1:50000/SAFEDB:password=secret;broken",
            ),
        )
        assertEquals(
            "jdbc:db2://127.0.0.1:50000/SAFEDB:password=;broken",
            sanitizeBestEffortConnectionString(
                "jdbc:db2://127.0.0.1:50000/SAFEDB:password=p#1?a&b;broken",
            ),
        )
        assertEquals(
            "custom://host/db?x=a@b",
            sanitizeBestEffortConnectionString("custom://host/db?x=a@b"),
        )
    }

    @Test
    fun scrubsKeyValueAndQueryPasswordsWithDelimitersQuotesAndBraces() {
        assertEquals(
            "Server=host;Password=;Database=app",
            sanitizeBestEffortConnectionString("Server=host;Password={ab;cd};Database=app"),
        )
        // Unquoted KV passwords containing URI delimiters (#, ?, &).
        assertEquals(
            "Server=host;Password=;Database=app",
            sanitizeBestEffortConnectionString("Server=host;Password=p#1?a&b=2;Database=app"),
        )
        // jdbc:sqlserver:// KV password containing '@' must not be mangled by URI authority scrub.
        assertEquals(
            "jdbc:sqlserver://host:1433;user=sa;password=;encrypt=true",
            sanitizeBestEffortConnectionString(
                "jdbc:sqlserver://host:1433;user=sa;password=p@ss;encrypt=true",
            ),
        )
        // Doubled quotes and trailing text after closed delimiters must not leak password suffixes.
        assertEquals(
            "Server=host;Password=;Database=app",
            sanitizeBestEffortConnectionString(
                """Server=host;Password="my""secret";Database=app""",
            ),
        )
        assertEquals(
            "Server=host;Password=;Database=app",
            sanitizeBestEffortConnectionString("Server=host;Password='my''secret';Database=app"),
        )
        assertEquals(
            "Server=host;Password=;Database=app",
            sanitizeBestEffortConnectionString("Server=host;Password={ab}extra;Database=app"),
        )
        assertEquals(
            "custom://host:1234/db?password=&token=1",
            sanitizeBestEffortConnectionString(
                """custom://host:1234/db?password="a""b"&token=1""",
            ),
        )
        assertEquals(
            "custom://host:1234/db?password=&token=1",
            sanitizeBestEffortConnectionString("custom://host:1234/db?password= {a&b}&token=1"),
        )
        // Unclosed delimited KV passwords over-scrub through end-of-string.
        assertEquals(
            "Server=host;Password=",
            sanitizeBestEffortConnectionString("Server=host;Password={ab;cd;Database=app"),
        )
        assertEquals(
            "Server=host;Password=",
            sanitizeBestEffortConnectionString("""Server=host;Password="ab;cd;Database=app"""),
        )
        assertEquals(
            "Server=host;Password=",
            sanitizeBestEffortConnectionString("Server=host;Password='ab;cd;Database=app"),
        )
        // URI query password containing '?' stops at '#frag' or '&'.
        assertEquals(
            "custom://user@host:1234/db?password=#frag",
            sanitizeBestEffortConnectionString(
                "custom://user:topsecret@host:1234/db?password=a?b#frag",
            ),
        )
    }

    @Test
    fun scrubsOracleBestEffortCredentialsWhilePreservingLeadingAtForms() {
        assertEquals(
            "jdbc:oracle:thin:scott@(DESCRIPTION=(ADDRESS=(HOST=h)))",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/tiger@(DESCRIPTION=(ADDRESS=(HOST=h)))",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@tcps://host:2484/svc",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/tiger@tcps://host:2484/svc",
            ),
        )
        // Passwords containing '=', ';', and whitespace are scrubbed, while leading-@ strings
        // without inline user/pass are preserved.
        assertEquals(
            "jdbc:oracle:thin:scott@//host:1521/svc",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/p=a;s s@//host:1521/svc",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@tcps://host:2484/svc",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/p=a;s s@tcps://host:2484/svc",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:@(DESCRIPTION=(USER=a/b@c))",
            sanitizeBestEffortConnectionString("jdbc:oracle:thin:@(DESCRIPTION=(USER=a/b@c))"),
        )
        // Passwords containing '?', '#', or '@' before the connect target.
        assertEquals(
            "jdbc:oracle:thin:scott@//host:1521/svc",
            sanitizeBestEffortConnectionString("jdbc:oracle:thin:scott/p?ss@//host:1521/svc"),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@tcps://host:2484/svc",
            sanitizeBestEffortConnectionString("jdbc:oracle:thin:scott/p#ss@tcps://host:2484/svc"),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@(DESCRIPTION=(ADDRESS=(HOST=h)))",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/p?ss@(DESCRIPTION=(ADDRESS=(HOST=h)))",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@//host:1521/svc?wallet_location=/w&x=a@b",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/p@?s@//host:1521/svc?wallet_location=/w&x=a@b",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@host:1521/svc?wallet_location=/w",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/p?ss@host:1521/svc?wallet_location=/w",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@localhost:1521/FREEPDB1",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/p@1/x?2@localhost:1521/FREEPDB1",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@localhost:1521/FREEPDB1?wallet_location=/wallets/team@example/subdir",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/p@1/x?2@localhost:1521/FREEPDB1?wallet_location=/wallets/team@example/subdir",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@bad host",
            sanitizeBestEffortConnectionString("jdbc:oracle:thin:scott/p@1?2@bad host"),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@//localhost:1521/FREEPDB1?param=x@(y)",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/pw@//localhost:1521/FREEPDB1?param=x@(y)",
            ),
        )
    }

    @Test
    fun scrubsOraclePasswordsWithParamQueryTnsPrefixesFragmentsAndSidTargets() {
        // Tier 1: Explicit markers with balanced TNS, Easy Connect, IPv6, and SID targets.
        assertEquals(
            "jdbc:oracle:thin:scott@(DESCRIPTION=(ADDRESS=(HOST=h)))",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/p@(description=(a=1))@(DESCRIPTION=(ADDRESS=(HOST=h)))",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@(DESCRIPTION=(ADDRESS=(HOST=h))(CONNECT_DATA=(USER=a/b@c)))",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/tiger@(DESCRIPTION=(ADDRESS=(HOST=h))(CONNECT_DATA=(USER=a/b@c)))",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@( description = (address = (host = h)) )",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/tiger@( description = (address = (host = h)) )",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@//localhost:1521/FREEPDB1?wallet_location=/w@x",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/p?a=1@//localhost:1521/FREEPDB1?wallet_location=/w@x",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@tcps://[2001:db8::1]:2484/FREEPDB1?wallet_location=/w@x",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/p?a=1@tcps://[2001:db8::1]:2484/FREEPDB1?wallet_location=/w@x",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@//host:1521:ORCL",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/MySecret?a=1@//host:1521:ORCL",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:proxy[target]@//localhost:1521/FREEPDB1",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:proxy[target]/MySecret?a=1@//localhost:1521/FREEPDB1",
            ),
        )

        // Tier 2: Markerless strict Easy Connect (including multi-segment path & empty user/pass)
        // and SID targets; in-password @(description=...) must not hijack the split.
        assertEquals(
            "jdbc:oracle:thin:scott@host:1521:ORCL",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/MySecret?a=1@host:1521:ORCL",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@host:1521:ORCL?wallet_location=/w@x",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/p@1?a=1@host:1521:ORCL?wallet_location=/w@x",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@localhost:1521/FREEPDB1",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/p@(description=x)@localhost:1521/FREEPDB1",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@localhost:1521/FREEPDB1",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/p@(description=(unclosed@localhost:1521/FREEPDB1",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@localhost:1521/FREEPDB1/extra",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/MySecret?a=1@localhost:1521/FREEPDB1/extra",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:@localhost:1521/FREEPDB1",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:/MySecret?a=1@localhost:1521/FREEPDB1",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@localhost:1521/FREEPDB1",
            sanitizeBestEffortConnectionString("jdbc:oracle:thin:scott/@localhost:1521/FREEPDB1"),
        )

        // Tier 3: Relaxed Easy Connect and SID targets with '@' inside #fragment.
        assertEquals(
            "jdbc:oracle:thin:scott@//localhost:1521/FREEPDB1#frag@1",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/MySecret?a=1@//localhost:1521/FREEPDB1#frag@1",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@localhost:1521/FREEPDB1#frag@1",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/MySecret?a=1@localhost:1521/FREEPDB1#frag@1",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@host:1521:ORCL#frag@1",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/MySecret?a=1@host:1521:ORCL#frag@1",
            ),
        )

        // Tier 4: Malformed/incomplete targets fall back to the final '@' with zero secret leak.
        assertEquals(
            "jdbc:oracle:thin:scott@bad host",
            sanitizeBestEffortConnectionString("jdbc:oracle:thin:scott/p?a=1@bad host"),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@bad host:1521/svc?wallet_location=/w",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/p?a=1@bad host:1521/svc?wallet_location=/w",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@bad host",
            sanitizeBestEffortConnectionString("jdbc:oracle:thin:scott/p@1?a=1@bad host"),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@bad host",
            sanitizeBestEffortConnectionString("jdbc:oracle:thin:scott/p@(description=x)@bad host"),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@(DESCRIPTION=(ADDRESS=(HOST=h",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/p?a=1@(DESCRIPTION=(ADDRESS=(HOST=h",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:scott@",
            sanitizeBestEffortConnectionString("jdbc:oracle:thin:scott/pw?a=1@"),
        )

        // Truncated Oracle string with no '@' returns -1 from separator lookup and scrubs after
        // '/'.
        assertEquals(-1, findOracleAuthSeparator("scott/MySecret", hasOraclePrefix = true))
        assertEquals(
            "jdbc:oracle:thin:scott",
            sanitizeBestEffortConnectionString("jdbc:oracle:thin:scott/MySecret"),
        )
        assertEquals(
            "jdbc:oracle:thin:scott",
            sanitizeBestEffortConnectionString("jdbc:oracle:thin:scott/MySecret?a=1"),
        )
        assertEquals(
            "jdbc:oracle:thin:",
            sanitizeBestEffortConnectionString("jdbc:oracle:thin:/MySecret"),
        )
        assertEquals(
            "jdbc:oracle:thin:scott",
            sanitizeBestEffortConnectionString("jdbc:oracle:thin:scott"),
        )
        assertEquals(
            "jdbc:oracle:thin:@localhost:1521/FREEPDB1",
            sanitizeBestEffortConnectionString("jdbc:oracle:thin:@localhost:1521/FREEPDB1"),
        )
        assertEquals(
            "custom://user@host:1234/db?x=a@b",
            sanitizeBestEffortConnectionString("custom://user:pw@host:1234/db?x=a@b"),
        )
    }

    @Test
    fun scrubsAdversarialOraclePasswordBypassesAndPrefixlessTcpsWithoutLeaking() {
        val cases =
            listOf(
                "jdbc:oracle:thin:scott/MySecret@a/b?k=1@realhost:1521/FREEPDB1" to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1",
                "jdbc:oracle:thin:scott/part1@fake/svc?k=MySecret@realhost:1521/FREEPDB1" to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1",
                "jdbc:oracle:thin:scott/part1@//fake/svc?k=MySecret@//realhost:1521/FREEPDB1" to
                    "jdbc:oracle:thin:scott@//realhost:1521/FREEPDB1",
                "jdbc:oracle:thin:scott/MySecret@//a/b?k=1@realhost:1521/FREEPDB1" to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1",
                "jdbc:oracle:thin:scott/MySecret@tcps://fake/s?k=1@tcps://realhost:2484/FREEPDB1?wallet_location=/w" to
                    "jdbc:oracle:thin:scott@tcps://realhost:2484/FREEPDB1?wallet_location=/w",
                "jdbc:oracle:thin:scott/MySecret@tcps://fake/s?k=1@tcps://realhost:2484/FREEPDB1?wallet_location=/w@x" to
                    "jdbc:oracle:thin:scott@tcps://realhost:2484/FREEPDB1?wallet_location=/w@x",
                "jdbc:oracle:thin:scott/part1@fake/svc?k=MySecret@realhost:1521:ORCL" to
                    "jdbc:oracle:thin:scott@realhost:1521:ORCL",
                "jdbc:oracle:thin:scott/MySecret@a/b?k=1@bad host" to
                    "jdbc:oracle:thin:scott@bad host",
                "jdbc:oracle:thin:scott/MySecret@a:1:b?k=1@realhost:1521:ORCL" to
                    "jdbc:oracle:thin:scott@realhost:1521:ORCL",
                "jdbc:oracle:thin:scott/MySecret@//a/b#frag@realhost:1521/FREEPDB1#realfrag@2" to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1#realfrag@2",
                "jdbc:oracle:thin:scott/part1@fake/svc#MySecret@realhost:1521/FREEPDB1#frag@1" to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1#frag@1",
                "jdbc:oracle:thin:scott/part1@//fake/svc?k=MySecret@realhost:1521/FREEPDB1#frag@1" to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1#frag@1",
                "jdbc:oracle:thin:scott/S3CR3T_AAA@realhost:1521/FREEPDB1#frag@foo/bar" to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1#frag@foo/bar",
                "jdbc:oracle:thin:scott/part1@fake/svc?k=MySecret@realhost/FREEPDB1" to
                    "jdbc:oracle:thin:scott@realhost/FREEPDB1",
                "jdbc:oracle:thin:scott/part1@tcps:a/b?k=MySecret@bad host:1521/svc?wallet_location=/w@x" to
                    "jdbc:oracle:thin:scott@x",
                // Tier 2 / 3 / 4 edge targets: explicit SID with @-query, relaxed fragment with
                // @-query, and portless targets with @-query or relaxed fragment.
                "jdbc:oracle:thin:scott/MySecret@//host:1521:ORCL?k=a@b" to
                    "jdbc:oracle:thin:scott@//host:1521:ORCL?k=a@b",
                "jdbc:oracle:thin:scott/MySecret@localhost:1521/FREEPDB1?wallet_location=/w@x#frag@1" to
                    "jdbc:oracle:thin:scott@localhost:1521/FREEPDB1?wallet_location=/w@x#frag@1",
                "jdbc:oracle:thin:scott/MySecret@realhost/FREEPDB1?wallet_location=/w@x" to
                    "jdbc:oracle:thin:scott@realhost/FREEPDB1?wallet_location=/w@x",
                "jdbc:oracle:thin:scott/MySecret@realhost/FREEPDB1#frag@1" to
                    "jdbc:oracle:thin:scott@realhost/FREEPDB1#frag@1",
                // Prefixless tcps: credentialed forms scrub cleanly while valid tcps: stays intact.
                "tcps:scott/MySecret?a=1@realhost:2484/FREEPDB1" to
                    "tcps:scott@realhost:2484/FREEPDB1",
                "tcps:scott/MySecret@realhost:2484/FREEPDB1" to "tcps:scott@realhost:2484/FREEPDB1",
                "tcps://scott:MySecret@realhost:2484/FREEPDB1" to
                    "tcps://scott@realhost:2484/FREEPDB1",
                "tcps:host:2484/svc?wallet_location=/w" to "tcps:host:2484/svc?wallet_location=/w",
            )
        for ((raw, expected) in cases) {
            val actual = sanitizeBestEffortConnectionString(raw)
            assertEquals(expected, actual, "Unexpected sanitization for $raw")
            kotlin.test.assertFalse("MySecret" in actual, "Leaked MySecret in $actual")
            kotlin.test.assertFalse("S3CR3T_AAA" in actual, "Leaked S3CR3T_AAA in $actual")
        }
    }

    @Test
    fun handlesLargeDelimitedPasswordsAndPathologicalOracleInputsWithoutOverflowOrQuadraticSlowdown() {
        // Long delimited KV and URI query passwords must never trigger StackOverflowError.
        val longPlain = "a".repeat(5_000)
        assertEquals(
            "Server=host;Password=;Database=app",
            sanitizeBestEffortConnectionString("Server=host;Password={$longPlain};Database=app"),
        )
        assertEquals(
            "Server=host;Password=;Database=app",
            sanitizeBestEffortConnectionString(
                """Server=host;Password="$longPlain";Database=app""",
            ),
        )
        assertEquals(
            "Server=host;Password=;Database=app",
            sanitizeBestEffortConnectionString("Server=host;Password='$longPlain';Database=app"),
        )
        assertEquals(
            "custom://host:1234/db?password=&token=1",
            sanitizeBestEffortConnectionString(
                """custom://host:1234/db?password="$longPlain"&token=1""",
            ),
        )
        // Alternating escaped closing delimiters must also stay O(1) stack.
        assertEquals(
            "Server=host;Password=;Database=app",
            sanitizeBestEffortConnectionString(
                "Server=host;Password={${"a}}".repeat(3_000)}};Database=app",
            ),
        )
        assertEquals(
            "Server=host;Password=;Database=app",
            sanitizeBestEffortConnectionString(
                """Server=host;Password="${"a\"\"".repeat(3_000)}";Database=app""",
            ),
        )
        assertEquals(
            "Server=host;Password=;Database=app",
            sanitizeBestEffortConnectionString(
                "Server=host;Password='${"a''".repeat(3_000)}';Database=app",
            ),
        )
        assertEquals(
            "Server=host;Password=;pwd=;Database=app",
            sanitizeBestEffortConnectionString(
                """Server=host;Password="";pwd=""" + "\"\"\"\"" + ";Database=app",
            ),
        )

        // Deeply segmented Easy Connect path must not StackOverflowError (untrimmed or internal
        // whitespace).
        val deepPathUntrimmed = "u/p@h" + "/a".repeat(3_000) + " "
        assertEquals(3, findOracleAuthSeparator(deepPathUntrimmed, hasOraclePrefix = true))
        val deepPathWithSpace = "jdbc:oracle:thin:u/p@h" + "/a".repeat(3_000) + " x"
        assertEquals(
            "jdbc:oracle:thin:u@h" + "/a".repeat(3_000) + " x",
            sanitizeBestEffortConnectionString(deepPathWithSpace),
        )

        // 20K-char pathological Oracle strings must complete quickly without O(N^2) slowdown.
        val stressInputs =
            listOf(
                "jdbc:oracle:thin:u/" + "@".repeat(20_000),
                "jdbc:oracle:thin:u/" + "@//".repeat(6_666),
                "jdbc:oracle:thin:u/" + "@tcps:".repeat(3_333),
                "jdbc:oracle:thin:u/" + "@(description=".repeat(1_400),
                "jdbc:oracle:thin:u/" + "@(description=".repeat(1_400) + ")",
                "jdbc:oracle:thin:u/" + "@a/b?k=1".repeat(2_500) + " x",
                "jdbc:oracle:thin:u/" + "@//a:1/b?k=1".repeat(1_600) + "@x#f@1",
                "jdbc:oracle:thin:u/" + "@//a:1/b?x".repeat(2_000) + "@z",
                deepPathWithSpace,
            )
        // Warm up JIT once, then time all 9 pathological 20K inputs together.
        stressInputs.forEach { sanitizeBestEffortConnectionString(it) }
        val startNanos = System.nanoTime()
        stressInputs.forEach { input ->
            val sanitized = sanitizeBestEffortConnectionString(input)
            kotlin.test.assertTrue(sanitized.startsWith("jdbc:oracle:thin:u@"))
        }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000
        kotlin.test.assertTrue(
            elapsedMs < 500,
            "Expected pathological 20K Oracle inputs to complete well under 500 ms, took ${elapsedMs}ms",
        )
    }

    @Test
    fun scrubsCandidateOuterPrecedenceTnsCrossingPrefixlessTcpsAuthorityAndWhitespaceEdgeCases() {
        // Item 1: Candidate-outer precedence in Tier 2 & split Tier 3 rules ensures rightmost
        // `:port` / SID target beats earlier in-password explicit markers when query/fragment has
        // `@`.
        val item1Cases =
            listOf(
                "jdbc:oracle:thin:scott/part1@//fake/svc?k=MySecret@realhost:1521/FREEPDB1?wallet_location=/w@x" to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1?wallet_location=/w@x",
                "jdbc:oracle:thin:scott/part1@tcps://fake/s?k=MySecret@realhost:1521/FREEPDB1?wallet_location=/w@x" to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1?wallet_location=/w@x",
                "jdbc:oracle:thin:scott/part1@tcp:fake/svc?k=MySecret@realhost:1521/FREEPDB1?wallet_location=/w@x" to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1?wallet_location=/w@x",
                "jdbc:oracle:thin:scott/part1@fake:1521/svc?k=MySecret@realhost:1521:ORCL?wallet_location=/w@x" to
                    "jdbc:oracle:thin:scott@realhost:1521:ORCL?wallet_location=/w@x",
                "jdbc:oracle:thin:scott/part1@//fake/svc?k=MySecret@realhost:1521/FREEPDB1?wallet_location=/w@x#frag@1" to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1?wallet_location=/w@x#frag@1",
                "jdbc:oracle:thin:scott/p1@//fake:1521:ORCL?k=MY_S3CR3T_TOK@realhost:1521/FREEPDB1?wallet_location=/w@x" to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1?wallet_location=/w@x",
            )
        for ((raw, expected) in item1Cases) {
            val actual = sanitizeBestEffortConnectionString(raw)
            assertEquals(expected, actual, "Unexpected sanitization for $raw")
            kotlin.test.assertFalse("MySecret" in actual, "Leaked MySecret in $actual")
            kotlin.test.assertFalse("MY_S3CR3T_TOK" in actual, "Leaked MY_S3CR3T_TOK in $actual")
        }

        // Item 2: Balanced TNS guard does not cross `@` into valid Easy Connect / SID URLs ending
        // in `)` while still preserving genuine TNS blocks containing `@`.
        val item2Cases =
            listOf(
                "jdbc:oracle:thin:scott/p1@(description=MY_S3CR3T_TOK@realhost:1521/FREEPDB1?note=1)" to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1?note=1)",
                "jdbc:oracle:thin:scott/p1@(description=MY_S3CR3T_TOK@realhost:1521/FREEPDB1#done)" to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1#done)",
                "jdbc:oracle:thin:scott/p1@(description=MY_S3CR3T_TOK@realhost:1521/FREEPDB1/sub)" to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1/sub)",
                "jdbc:oracle:thin:scott/p1@(description=(MY_S3CR3T_TOK)@realhost:1521/FREEPDB1?x=1)" to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1?x=1)",
                "jdbc:oracle:thin:scott/p1@(description=(MY_S3CR3T_TOK)@realhost:1521:ORCL?note=1)" to
                    "jdbc:oracle:thin:scott@realhost:1521:ORCL?note=1)",
                "jdbc:oracle:thin:scott/p1@(description=MY_S3CR3T_TOK@realhost:1521/FREEPDB1?note=1)   " to
                    "jdbc:oracle:thin:scott@realhost:1521/FREEPDB1?note=1)",
                "jdbc:oracle:thin:scott/p1@(description=MY_S3CR3T_TOK@realhost/FREEPDB1?note=1)" to
                    "jdbc:oracle:thin:scott@realhost/FREEPDB1?note=1)",
                "jdbc:oracle:thin:scott/p1@(description=(MY_S3CR3T_TOK)@bad host)" to
                    "jdbc:oracle:thin:scott@bad host)",
                "jdbc:oracle:thin:scott/tiger@(DESCRIPTION=(ADDRESS=(HOST=h))(CONNECT_DATA=(USER=a/b@c)))" to
                    "jdbc:oracle:thin:scott@(DESCRIPTION=(ADDRESS=(HOST=h))(CONNECT_DATA=(USER=a/b@c)))",
                "jdbc:oracle:thin:scott/p@(description=(a=1))@(DESCRIPTION=(ADDRESS=(HOST=h)))" to
                    "jdbc:oracle:thin:scott@(DESCRIPTION=(ADDRESS=(HOST=h)))",
            )
        for ((raw, expected) in item2Cases) {
            val actual = sanitizeBestEffortConnectionString(raw)
            assertEquals(expected, actual, "Unexpected TNS-guard sanitization for $raw")
            kotlin.test.assertFalse("MY_S3CR3T_TOK" in actual, "Leaked MY_S3CR3T_TOK in $actual")
        }
        // Direct separator lookup with trailing whitespace also avoids TNS crossing.
        val trailingWs = "scott/p1@(description=(MY_S3CR3T_TOK)@realhost:1521/FREEPDB1?note=1)   "
        assertEquals(trailingWs.lastIndexOf('@'), findOracleAuthSeparator(trailingWs, true))

        // Item 3: Valid prefixless tcps:/tcp: URLs with `@` in query or fragment stay unmangled,
        // while credentialed prefixless tcps: strings are detected and scrubbed.
        val validPrefixlessTcps =
            listOf(
                "tcps:host:2484/svc?wallet_location=/wallets/team@example",
                "tcps:host:2484/svc?wallet_location=/wallets/team@example/subdir",
                "tcp:host:1521/svc?param=a@b",
                "tcps:host:2484/svc#frag@1",
            )
        for (raw in validPrefixlessTcps) {
            kotlin.test.assertFalse(hasPrefixlessTcpsCredentials(raw), "False positive for $raw")
            assertEquals(raw, sanitizeBestEffortConnectionString(raw))
        }
        val credentialedPrefixlessTcps =
            listOf(
                "tcps:scott/MySecret?a=1@realhost:2484/FREEPDB1" to
                    "tcps:scott@realhost:2484/FREEPDB1",
                "tcps:scott/MySecret@realhost:2484/FREEPDB1" to "tcps:scott@realhost:2484/FREEPDB1",
                "tcps:scott:MySecret@realhost:2484/FREEPDB1" to "tcps:scott@realhost:2484/FREEPDB1",
                "tcps:scott:MySecret/p@realhost:2484/FREEPDB1" to
                    "tcps:scott@realhost:2484/FREEPDB1",
                "tcps:scott/MySecret?a=1@bad host" to "tcps:scott@bad host",
            )
        for ((raw, expected) in credentialedPrefixlessTcps) {
            kotlin.test.assertTrue(
                hasPrefixlessTcpsCredentials(raw),
                "Expected credentials in $raw",
            )
            assertEquals(expected, sanitizeBestEffortConnectionString(raw))
        }

        // Item 4A: Leading `@//user:pass@host` authority passwords are scrubbed without touching
        // uncredentialed `@//host:port/svc?wallet_location=/w@x`.
        assertEquals(
            "jdbc:oracle:thin:@//scott@realhost:1521/FREEPDB1",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:@//scott:MY_S3CR3T_TOK@realhost:1521/FREEPDB1",
            ),
        )
        assertEquals(
            "@//scott@realhost:1521/FREEPDB1",
            sanitizeBestEffortConnectionString("@//scott:MY_S3CR3T_TOK@realhost:1521/FREEPDB1"),
        )
        assertEquals(
            "@//scott@realhost",
            sanitizeBestEffortConnectionString("@//scott:p@ss:1@realhost"),
        )
        assertEquals(
            "jdbc:oracle:thin:@//localhost:1521/FREEPDB1?wallet_location=/w@x",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:@//localhost:1521/FREEPDB1?wallet_location=/w@x",
            ),
        )
        assertEquals(
            "jdbc:oracle:thin:@//scott@realhost:1521/FREEPDB1",
            sanitizeBestEffortConnectionString("jdbc:oracle:thin:@//scott@realhost:1521/FREEPDB1"),
        )

        // Item 4B: Newline / CR whitespace before delimited passwords is skipped completely.
        assertEquals(
            "Server=h;Database=db;User Id=u;Password=;Encrypt=true",
            sanitizeBestEffortConnectionString(
                "Server=h;Database=db;User Id=u;Password=\n{MY_S3CR3T_TOK;leak};Encrypt=true",
            ),
        )
        assertEquals(
            "Server=h;Database=db;User Id=u;Password=;Encrypt=true",
            sanitizeBestEffortConnectionString(
                "Server=h;Database=db;User Id=u;Password=\r\n{MY_S3CR3T_TOK;leak};Encrypt=true",
            ),
        )
        assertEquals(
            "Server=h;Database=db;User Id=u;Password=;Encrypt=true",
            sanitizeBestEffortConnectionString(
                "Server=h;Database=db;User Id=u;Password=\n\"MY_S3CR3T_TOK;leak\";Encrypt=true",
            ),
        )
        assertEquals(
            "postgresql://u@h:5432/db?password=&sslmode=disable",
            sanitizeBestEffortConnectionString(
                "postgresql://u@h:5432/db?password=\n{MY_S3CR3T_TOK&leak}&sslmode=disable",
            ),
        )

        // Item 6: RFC 6874 IPv6 zone IDs in Oracle Easy Connect host literals scrub cleanly.
        assertEquals(
            "jdbc:oracle:thin:scott@[fe80::1%25eth0]:1521/FREEPDB1?wallet_location=/w@x",
            sanitizeBestEffortConnectionString(
                "jdbc:oracle:thin:scott/MY_S3CR3T_TOK@[fe80::1%25eth0]:1521/FREEPDB1?wallet_location=/w@x",
            ),
        )
    }
}
