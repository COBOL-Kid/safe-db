package com.safedb.connection

import com.safedb.model.Dialect
import com.safedb.model.DriverProperty
import com.safedb.model.TransportSecurity
import com.safedb.model.TransportSecurityMode
import com.safedb.model.canonicalAllowedDriverPropertyName
import com.safedb.model.displayName
import com.safedb.model.isReservedDriverPropertyName
import com.safedb.model.isSensitiveDriverPropertyName
import com.safedb.model.mySqlSslMode
import com.safedb.model.postgresSslMode
import com.safedb.model.validateDriverProperties
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class ParsedConnection(
    val dialect: Dialect,
    val host: String,
    val port: Int,
    val database: String,
    val username: String,
    val password: String?,
    val transportSecurity: TransportSecurity,
    val driverProperties: List<DriverProperty>,
    val inferredLocation: DatabaseLocation,
    val warnings: List<String>,
    val sanitizedInput: String,
    val transportSecurityExplicit: Boolean = false,
)

class ConnectionStringParseError(message: String) : Exception(message)

private data class MutableTransport(
    var mode: TransportSecurityMode,
    var oracleWalletLocation: String? = null,
    var explicit: Boolean = false,
)

fun parseConnectionString(
    input: String,
    surface: ConnectionUiSurface = ConnectionUiSurface.Desktop,
): ParsedConnection {
    val raw = input.trim()
    if (raw.isEmpty()) throw ConnectionStringParseError("Paste a connection string to continue.")

    return when {
        matchesPrefix(raw, "^jdbc:postgresql://") -> parsePostgresJdbc(raw)
        matchesPrefix(raw, "^postgres(?:ql)?://") -> parsePostgresUri(raw)
        matchesPrefix(raw, "^jdbc:mysql://") -> parseMysqlJdbc(raw, surface)
        matchesPrefix(raw, "^mysql://") -> parseMysqlUri(raw, surface)
        matchesPrefix(raw, "^jdbc:sqlserver://") -> parseSqlServerJdbc(raw)
        matchesPrefix(raw, "^(?:sqlserver|mssql)://") -> parseSqlServerUri(raw)
        matchesPrefix(raw, "^jdbc:db2://") -> parseDb2Jdbc(raw)
        matchesPrefix(raw, "^jdbc:oracle:thin:") ||
            matchesPrefix(raw, "^@?tcps?:") ||
            raw.startsWith("@//") -> parseOracle(raw, surface)

        looksLikeSqlServerKeyValue(raw) -> parseSqlServerKeyValue(raw)
        else ->
            throw ConnectionStringParseError(
                when (surface) {
                    ConnectionUiSurface.Desktop ->
                        "This connection string format is not recognized. Enter connection details below, or paste a PostgreSQL, MySQL, SQL Server, Oracle, or Db2 URL."
                    ConnectionUiSurface.McpCli ->
                        "This connection string format is not recognized. Press Enter for guided setup, or paste a PostgreSQL, MySQL, SQL Server, Oracle, or Db2 URL."
                },
            )
    }
}

private fun matchesPrefix(raw: String, pattern: String): Boolean =
    Regex(pattern, RegexOption.IGNORE_CASE).find(raw)?.range?.first == 0

private fun baseResult(
    dialect: Dialect,
    host: String,
    port: Int? = null,
    database: String,
    username: String? = null,
    password: String? = null,
    transport: MutableTransport,
    driverProperties: List<DriverProperty> = emptyList(),
    warnings: List<String> = emptyList(),
    sanitizedInput: String,
): ParsedConnection {
    val cleanHost = stripBrackets(host.trim())
    if (cleanHost.isEmpty())
        throw ConnectionStringParseError("Connection string is missing a host.")
    if (database.trim().isEmpty()) {
        throw ConnectionStringParseError("Connection string is missing a database name.")
    }

    val resolvedPort = port ?: defaultPortFor(dialect)
    if (resolvedPort !in 1..65535) {
        throw ConnectionStringParseError("Connection string has an invalid port.")
    }

    return ParsedConnection(
        dialect = dialect,
        host = cleanHost,
        port = resolvedPort,
        database = database.trim(),
        username = username?.trim().orEmpty(),
        password = password,
        transportSecurity =
            TransportSecurity(
                mode = transport.mode,
                oracleWalletLocation = transport.oracleWalletLocation,
            ),
        driverProperties = driverProperties,
        inferredLocation = inferLocation(cleanHost),
        warnings = warnings,
        sanitizedInput = sanitizedInput,
        transportSecurityExplicit = transport.explicit,
    )
}

private fun parsePostgresUri(raw: String): ParsedConnection {
    val url = parseUrl(raw, "PostgreSQL")
    val sslmode = lowercaseParam(url, "sslmode")
    val extracted = extractDriverProperties(Dialect.Postgres, urlQueryPairs(url), setOf("sslmode"))
    return baseResult(
        dialect = Dialect.Postgres,
        host = url.host,
        port = parsePort(url, Dialect.Postgres),
        database = pathnameDatabase(url.rawPath),
        username = decodeComponent(url.rawUserInfo?.substringBefore(':')),
        password = passwordFromUrl(raw, url),
        transport = postgresTransport(sslmode, url.host),
        driverProperties = extracted.properties,
        warnings = extracted.warnings,
        sanitizedInput = sanitizeUrlPassword(url),
    )
}

private fun parsePostgresJdbc(raw: String): ParsedConnection =
    parsePostgresUri(raw.replace(Regex("^jdbc:", RegexOption.IGNORE_CASE), ""))

private fun parseMysqlUri(raw: String, surface: ConnectionUiSurface): ParsedConnection {
    val url = parseUrl(raw, "MySQL")
    val sslMode =
        lowercaseParam(url, "ssl-mode")
            ?: lowercaseParam(url, "ssl_mode")
            ?: lowercaseParam(url, "sslMode")
    val extracted =
        extractDriverProperties(
            Dialect.MySql,
            urlQueryPairs(url),
            setOf("ssl-mode", "ssl_mode", "sslmode", "ssl-ca", "ssl_ca"),
        )
    val warnings = sslCaWarnings(url, surface) + extracted.warnings
    return baseResult(
        dialect = Dialect.MySql,
        host = url.host,
        port = parsePort(url, Dialect.MySql),
        database = pathnameDatabase(url.rawPath),
        username = decodeComponent(url.rawUserInfo?.substringBefore(':')),
        password = passwordFromUrl(raw, url),
        transport = mysqlTransport(sslMode, url.host),
        driverProperties = extracted.properties,
        warnings = warnings,
        sanitizedInput = sanitizeUrlPassword(url),
    )
}

private fun parseMysqlJdbc(raw: String, surface: ConnectionUiSurface): ParsedConnection =
    parseMysqlUri(raw.replace(Regex("^jdbc:", RegexOption.IGNORE_CASE), ""), surface)

private fun parseSqlServerUri(raw: String): ParsedConnection {
    val url = parseUrl(raw, "SQL Server")
    val encrypt = lowercaseParam(url, "encrypt")
    val trustServerCertificate = lowercaseParam(url, "trustservercertificate")
    val pathDatabase = pathnameDatabase(url.rawPath)
    val databaseValues = paramValues(url, "database").filter(String::isNotBlank)
    val databaseNameValues = paramValues(url, "databaseName").filter(String::isNotBlank)
    val (database, consumedDatabaseKey, hasDuplicateDatabase) =
        when {
            pathDatabase.isNotBlank() -> Triple(pathDatabase, null, false)
            databaseValues.isNotEmpty() ->
                Triple(databaseValues.first(), "database", databaseValues.size > 1)
            databaseNameValues.isNotEmpty() ->
                Triple(databaseNameValues.first(), "databasename", databaseNameValues.size > 1)
            else -> Triple("", null, false)
        }
    val consumedKeys = setOfNotNull("encrypt", "trustservercertificate", consumedDatabaseKey)
    val databaseWarnings =
        if (hasDuplicateDatabase && consumedDatabaseKey != null) {
            listOf(
                "Driver parameter '$consumedDatabaseKey' appeared more than once; the first value was imported.",
            )
        } else {
            emptyList()
        }
    val extracted = extractDriverProperties(Dialect.Mssql, urlQueryPairs(url), consumedKeys)
    return baseResult(
        dialect = Dialect.Mssql,
        host = url.host,
        port = parsePort(url, Dialect.Mssql),
        database = database,
        username = decodeComponent(url.rawUserInfo?.substringBefore(':')),
        password = passwordFromUrl(raw, url),
        transport = sqlServerTransport(encrypt, trustServerCertificate, url.host),
        driverProperties = extracted.properties,
        warnings = databaseWarnings + extracted.warnings,
        sanitizedInput = sanitizeUrlPassword(url),
    )
}

private fun parseSqlServerJdbc(raw: String): ParsedConnection {
    val rest = raw.replace(Regex("^jdbc:sqlserver://", RegexOption.IGNORE_CASE), "")
    val records = splitSemicolonRecords(rest)
    val serverPart = records.firstOrNull().orEmpty()
    val (host, port) = parseSqlServerHost(serverPart)
    return sqlServerResult(
        raw = raw,
        properties = records.drop(1).joinToString(";"),
        host = host,
        port = port,
        databaseKeys = listOf("databasename", "database", "initial catalog"),
        usernameKeys = listOf("user", "username", "user id", "uid"),
    )
}

private fun parseSqlServerKeyValue(raw: String): ParsedConnection {
    val server =
        findKey(
                parseSemicolonKeyValues(raw),
                listOf("server", "data source", "address", "addr", "network address"),
            )
            .orEmpty()
    val (host, port) = parseSqlServerHost(server)
    return sqlServerResult(
        raw = raw,
        properties = raw,
        host = host,
        port = port,
        databaseKeys = listOf("database", "initial catalog"),
        usernameKeys = listOf("user id", "uid", "user", "username"),
    )
}

// The key lists stay caller-supplied: the two syntaxes prefer different aliases first, so merging
// them would change which value wins on input carrying both.
private fun sqlServerResult(
    raw: String,
    properties: String,
    host: String,
    port: Int?,
    databaseKeys: List<String>,
    usernameKeys: List<String>,
): ParsedConnection {
    val props = parseSemicolonKeyValues(properties)
    val encrypt = findKey(props, listOf("encrypt"))
    val trustServerCertificate =
        findKey(props, listOf("trustservercertificate", "trust server certificate"))
    val extracted =
        extractDriverProperties(
            Dialect.Mssql,
            parseSemicolonKeyValueList(properties),
            SQL_SERVER_MANAGED_KEYS,
        )

    return baseResult(
        dialect = Dialect.Mssql,
        host = host,
        port = port,
        database = findKey(props, databaseKeys).orEmpty(),
        username = findKey(props, usernameKeys).orEmpty(),
        password = findKey(props, listOf("password", "pwd")),
        transport = sqlServerTransport(encrypt, trustServerCertificate, host),
        driverProperties = extracted.properties,
        warnings = extracted.warnings,
        sanitizedInput = sanitizeSqlServerKeyValue(raw),
    )
}

// IBM JCC form: jdbc:db2://host[:port]/database[:property=value;...]. The database keeps the
// exact case typed in the string — LUW fixtures and docs use uppercase SAFEDB, and a z/OS
// location name is uppercase too — because the driver matches it literally, unlike unquoted
// SQL identifiers.
private fun parseDb2Jdbc(raw: String): ParsedConnection {
    val rest = raw.replace(Regex("^jdbc:db2://", RegexOption.IGNORE_CASE), "")
    val slashIndex = rest.indexOf('/')
    if (slashIndex < 0) {
        throw ConnectionStringParseError("Db2 connection string is missing a database name.")
    }
    val (host, port) = parseDb2Host(rest.substring(0, slashIndex))
    val afterSlash = rest.substring(slashIndex + 1)
    val dbEnd =
        afterSlash.indexOfFirst { it == ':' || it == ';' }.takeIf { it >= 0 } ?: afterSlash.length
    val database = afterSlash.substring(0, dbEnd)
    if (database.any { it == '?' || it == '#' || it == '@' }) {
        throw ConnectionStringParseError("Db2 connection string has an invalid database name.")
    }
    val remainder = afterSlash.substring(dbEnd)
    if (remainder.isNotEmpty() && !remainder.startsWith(':')) {
        throw ConnectionStringParseError("Db2 connection string has a malformed property list.")
    }
    val pairs =
        remainder.removePrefix(":").split(';').filter(String::isNotEmpty).map { segment ->
            val eqIndex = segment.indexOf('=')
            if (eqIndex < 0) {
                throw ConnectionStringParseError("Db2 connection string has a malformed property.")
            }
            segment.substring(0, eqIndex).trim() to segment.substring(eqIndex + 1)
        }
    val sslConnection =
        pairs.firstOrNull { (name, _) -> name.equals("sslConnection", ignoreCase = true) }?.second
    val user = pairs.firstOrNull { (name, _) -> name.equals("user", ignoreCase = true) }?.second
    val password =
        pairs.firstOrNull { (name, _) -> name.equals("password", ignoreCase = true) }?.second
    val extracted =
        extractDriverProperties(Dialect.Db2, pairs, setOf("sslconnection", "user", "password"))

    return baseResult(
        dialect = Dialect.Db2,
        host = host,
        port = port,
        database = database,
        username = user,
        password = password,
        transport = db2Transport(sslConnection, host),
        driverProperties = extracted.properties,
        warnings = extracted.warnings,
        sanitizedInput = sanitizeDb2Input(raw),
    )
}

private fun parseDb2Host(authority: String): Pair<String, Int?> {
    val server = authority.trim()
    if (server.isEmpty()) {
        throw ConnectionStringParseError("Db2 connection string is missing a host.")
    }
    if (server.startsWith('[')) {
        val close = server.indexOf(']')
        if (close < 0) {
            throw ConnectionStringParseError("Db2 connection string is not a valid URL.")
        }
        val tail = server.substring(close + 1)
        if (tail.isNotEmpty() && !tail.startsWith(':')) {
            throw ConnectionStringParseError("Db2 connection string is not a valid URL.")
        }
        val portText = tail.removePrefix(":")
        if (portText.isNotEmpty() && portText.toIntOrNull() == null) {
            throw ConnectionStringParseError("Db2 connection string has an invalid port.")
        }
        return server.substring(1, close) to portText.toIntOrNull()
    }
    val parts = server.split(':')
    if (parts.size > 2) {
        throw ConnectionStringParseError("Db2 connection string is not a valid URL.")
    }
    val portText = parts.getOrNull(1)
    if (portText != null && portText.toIntOrNull() == null) {
        throw ConnectionStringParseError("Db2 connection string has an invalid port.")
    }
    return parts[0] to portText?.toIntOrNull()
}

private fun db2Transport(sslConnection: String?, host: String): MutableTransport =
    when {
        sslConnection == null ->
            MutableTransport(
                mode =
                    if (isLocalHost(host)) TransportSecurityMode.Disabled
                    else TransportSecurityMode.VerifyIdentity,
                explicit = false,
            )
        sslConnection.equals("true", ignoreCase = true) ->
            MutableTransport(TransportSecurityMode.VerifyIdentity, explicit = true)
        sslConnection.equals("false", ignoreCase = true) ->
            MutableTransport(TransportSecurityMode.Disabled, explicit = true)
        else -> throw ConnectionStringParseError("Db2 sslConnection must be 'true' or 'false'.")
    }

private fun sanitizeDb2Input(raw: String): String {
    val slashIndex = raw.indexOf('/', raw.indexOf("://") + 3)
    if (slashIndex < 0) return raw
    val colonIndex = raw.indexOf(':', slashIndex)
    if (colonIndex < 0) return raw
    val head = raw.substring(0, colonIndex + 1)
    val safeTail =
        raw.substring(colonIndex + 1).split(';').filter(String::isNotEmpty).filterNot { segment ->
            isSensitiveDriverPropertyName(segment.substringBefore('='))
        }
    return head + safeTail.joinToString(";").takeIf(String::isNotEmpty)?.let { "$it;" }.orEmpty()
}

private fun parseOracle(raw: String, surface: ConnectionUiSurface): ParsedConnection {
    val hasOraclePrefix = matchesPrefix(raw, "^jdbc:oracle:thin:")
    var rest = raw.replace(Regex("^jdbc:oracle:thin:", RegexOption.IGNORE_CASE), "")
    var username = ""
    var password: String? = null

    if (!rest.startsWith("@")) {
        if (hasOraclePrefix) {
            val atIndex = findOracleAuthSeparator(rest, hasOraclePrefix = true)
            if (atIndex > -1) {
                val auth = rest.substring(0, atIndex)
                rest = rest.substring(atIndex)
                val slashIndex = auth.indexOf('/')
                if (slashIndex > -1) {
                    username = auth.substring(0, slashIndex)
                    password = auth.substring(slashIndex + 1)
                }
            } else {
                throw ConnectionStringParseError("Oracle connection string is not a valid URL.")
            }
        } else if (hasPrefixlessTcpsCredentials(rest)) {
            throw ConnectionStringParseError("Oracle connection string is not a valid URL.")
        }
    }

    rest = rest.removePrefix("@")
    if (matchesPrefix(rest, "^\\(\\s*description\\s*=")) {
        throw ConnectionStringParseError(
            when (surface) {
                ConnectionUiSurface.Desktop ->
                    "Oracle TNS DESCRIPTION blocks are not supported. Enter connection details below or paste an Easy Connect URL."
                ConnectionUiSurface.McpCli ->
                    "Oracle TNS DESCRIPTION blocks are not supported. Press Enter for guided setup or paste an Easy Connect URL."
            },
        )
    }

    val transportExplicit = matchesPrefix(rest, "^tcps?:")
    val protocol = if (matchesPrefix(rest, "^tcps:")) "tcps" else "tcp"
    rest = rest.replace(Regex("^tcps?:", RegexOption.IGNORE_CASE), "").replace(Regex("^//"), "")

    val pseudoUrl = parseUrl("$protocol://$rest", "Oracle")
    if (pseudoUrl.rawUserInfo != null) {
        throw ConnectionStringParseError("Oracle connection string is not a valid URL.")
    }
    val walletLocation =
        paramValue(pseudoUrl, "wallet_location") ?: paramValue(pseudoUrl, "walletLocation")
    val mode =
        if (protocol == "tcps") TransportSecurityMode.VerifyIdentity
        else TransportSecurityMode.Disabled
    val warnings =
        if (mode != TransportSecurityMode.Disabled && walletLocation == null) {
            listOf("Oracle TCPS requires a wallet location before testing or saving.")
        } else {
            emptyList()
        }
    val extracted =
        extractDriverProperties(
            Dialect.Oracle,
            urlQueryPairs(pseudoUrl),
            setOf("wallet_location", "walletlocation"),
        )

    return baseResult(
        dialect = Dialect.Oracle,
        host = pseudoUrl.host,
        port = parsePort(pseudoUrl, Dialect.Oracle),
        database = pathnameDatabase(pseudoUrl.rawPath),
        username = decodeComponent(username),
        password = password?.let { decodeComponent(it) },
        transport =
            MutableTransport(
                mode = mode,
                oracleWalletLocation = walletLocation,
                explicit = transportExplicit,
            ),
        driverProperties = extracted.properties,
        warnings = warnings + extracted.warnings,
        sanitizedInput = sanitizeOracleInput(raw),
    )
}

internal data class ParsedUrl(
    val scheme: String,
    val host: String,
    val port: Int,
    val rawPath: String,
    val rawUserInfo: String?,
    val rawQuery: String?,
    val rawFragment: String?,
    val raw: String,
)

private fun parseUrl(raw: String, label: String): ParsedUrl {
    val uri =
        try {
            URI(raw)
        } catch (_: Exception) {
            throw ConnectionStringParseError("$label connection string is not a valid URL.")
        }
    var host = uri.host
    var port = uri.port
    var rawUserInfo = uri.rawUserInfo
    if (host.isNullOrBlank()) {
        val fallback = parseUnderscoreAuthority(uri.rawAuthority, label)
        host = fallback.host
        port = fallback.port
        rawUserInfo = fallback.rawUserInfo
    }
    return ParsedUrl(
        scheme = uri.scheme.orEmpty(),
        host = host,
        port = port,
        rawPath = uri.rawPath.orEmpty(),
        rawUserInfo = rawUserInfo,
        rawQuery = uri.rawQuery,
        rawFragment = uri.rawFragment,
        raw = raw,
    )
}

private data class ParsedAuthority(
    val host: String,
    val port: Int,
    val rawUserInfo: String?,
)

// java.net.URI treats authorities whose hostname contains '_' as registry-based (host == null).
// Recover host/port/userinfo here so valid Docker/service hostnames round-trip cleanly.
private fun parseUnderscoreAuthority(rawAuthority: String?, label: String): ParsedAuthority {
    val authority =
        rawAuthority?.takeIf { it.isNotBlank() }
            ?: throw ConnectionStringParseError("$label connection string is not a valid URL.")
    val atIndex = authority.lastIndexOf('@')
    val userInfo = if (atIndex >= 0) authority.substring(0, atIndex) else null
    val hostPort = if (atIndex >= 0) authority.substring(atIndex + 1) else authority
    if (hostPort.isEmpty() || hostPort.startsWith('[')) {
        throw ConnectionStringParseError("$label connection string is not a valid URL.")
    }
    val colonIndex = hostPort.indexOf(':')
    val (host, port) =
        if (colonIndex >= 0) {
            val portText = hostPort.substring(colonIndex + 1)
            val parsedPort =
                portText.toIntOrNull()?.takeIf { portText.all(Char::isDigit) && it in 1..65535 }
                    ?: throw ConnectionStringParseError(
                        "$label connection string is not a valid URL.",
                    )
            hostPort.substring(0, colonIndex) to parsedPort
        } else {
            hostPort to -1
        }
    if (
        '_' !in host ||
            host.isBlank() ||
            host.any { it.isWhitespace() || it.isISOControl() || it in ";/?#@=&,\\{}" }
    ) {
        throw ConnectionStringParseError("$label connection string is not a valid URL.")
    }
    return ParsedAuthority(host = host, port = port, rawUserInfo = userInfo)
}

private fun pathnameDatabase(pathname: String): String =
    decodeComponent(pathname.replace(Regex("^/+"), "").split('/').firstOrNull().orEmpty())

private fun parsePort(url: ParsedUrl, dialect: Dialect): Int =
    if (url.port != -1) url.port else defaultPortFor(dialect)

private fun postgresTransport(sslmode: String?, host: String): MutableTransport =
    when (sslmode) {
        "disable" -> MutableTransport(TransportSecurityMode.Disabled, explicit = true)
        "require" -> MutableTransport(TransportSecurityMode.EncryptOnly, explicit = true)
        "verify-ca" -> MutableTransport(TransportSecurityMode.VerifyCa, explicit = true)
        "verify-full" -> MutableTransport(TransportSecurityMode.VerifyIdentity, explicit = true)
        else ->
            MutableTransport(
                mode =
                    if (isLocalHost(host)) TransportSecurityMode.Disabled
                    else TransportSecurityMode.VerifyIdentity,
                explicit = false,
            )
    }

private fun mysqlTransport(sslMode: String?, host: String): MutableTransport =
    when (sslMode?.replace('-', '_')) {
        "disabled" -> MutableTransport(TransportSecurityMode.Disabled, explicit = true)
        "required" -> MutableTransport(TransportSecurityMode.EncryptOnly, explicit = true)
        "verify_ca" -> MutableTransport(TransportSecurityMode.VerifyCa, explicit = true)
        "verify_identity" -> MutableTransport(TransportSecurityMode.VerifyIdentity, explicit = true)
        else ->
            MutableTransport(
                mode =
                    if (isLocalHost(host)) TransportSecurityMode.Disabled
                    else TransportSecurityMode.VerifyIdentity,
                explicit = false,
            )
    }

private fun sqlServerTransport(
    encrypt: String?,
    trustServerCertificate: String?,
    host: String,
): MutableTransport {
    if (isFalse(encrypt)) {
        return MutableTransport(TransportSecurityMode.Disabled, explicit = true)
    }
    if (isTrue(trustServerCertificate)) {
        return MutableTransport(TransportSecurityMode.EncryptOnly, explicit = true)
    }
    if (isTrue(encrypt)) {
        return MutableTransport(TransportSecurityMode.VerifyIdentity, explicit = true)
    }
    if (isFalse(trustServerCertificate)) {
        return MutableTransport(TransportSecurityMode.VerifyIdentity, explicit = true)
    }
    return MutableTransport(
        mode =
            if (isLocalHost(host)) TransportSecurityMode.Disabled
            else TransportSecurityMode.VerifyIdentity,
        explicit = false,
    )
}

private fun isTrue(value: String?): Boolean =
    listOf("true", "yes", "mandatory", "strict").contains(value?.trim()?.lowercase())

private fun isFalse(value: String?): Boolean =
    listOf("false", "no", "optional").contains(value?.trim()?.lowercase())

private fun lowercaseParam(url: ParsedUrl, key: String): String? = paramValue(url, key)?.lowercase()

private fun paramValue(url: ParsedUrl, key: String): String? = paramValues(url, key).firstOrNull()

private fun paramValues(url: ParsedUrl, key: String): List<String> {
    val query = url.rawQuery ?: return emptyList()
    return query.split('&').mapNotNull { part ->
        val eqIndex = part.indexOf('=')
        if (eqIndex < 0) return@mapNotNull null
        val candidate = decodeComponent(part.substring(0, eqIndex))
        if (candidate.equals(key, ignoreCase = true)) {
            decodeComponent(part.substring(eqIndex + 1))
        } else {
            null
        }
    }
}

internal fun urlQueryPairs(url: ParsedUrl): List<Pair<String, String>> =
    url.rawQuery.orEmpty().split('&').filter(String::isNotEmpty).map { part ->
        val eqIndex = part.indexOf('=')
        if (eqIndex < 0) {
            decodeComponent(part) to ""
        } else {
            decodeComponent(part.substring(0, eqIndex)) to
                decodeComponent(part.substring(eqIndex + 1))
        }
    }

private data class ExtractedDriverProperties(
    val properties: List<DriverProperty>,
    val warnings: List<String>,
)

private fun extractDriverProperties(
    dialect: Dialect,
    pairs: List<Pair<String, String>>,
    consumedKeys: Set<String>,
): ExtractedDriverProperties {
    val consumed = consumedKeys.map { it.lowercase() }.toSet()
    val properties = linkedMapOf<String, DriverProperty>()
    val warnings = mutableListOf<String>()
    pairs.forEach { (rawName, value) ->
        val name = rawName.trim()
        val normalized = name.lowercase()
        if (normalized in consumed) return@forEach
        when {
            isSensitiveDriverPropertyName(name) ->
                warnings += "Driver parameter '$name' may contain a secret and was not imported."
            isReservedDriverPropertyName(dialect, name) ->
                warnings += "Driver parameter '$name' is managed by Safe-DB and was not imported."
            else -> {
                val canonical = canonicalAllowedDriverPropertyName(dialect, name)
                if (canonical == null) {
                    warnings +=
                        "Driver parameter '$name' is not supported for ${dialect.displayName()} and was not imported."
                } else {
                    val property = DriverProperty(name, value)
                    val error =
                        validateDriverProperties(dialect, listOf(property)).exceptionOrNull()
                    if (error != null) {
                        warnings += "Driver parameter '$name' was not imported: ${error.message}."
                    } else {
                        val canonicalKey = canonical.lowercase()
                        if (properties.remove(canonicalKey) != null) {
                            warnings +=
                                "Driver parameter '$name' appeared more than once; the last value was imported."
                        }
                        properties[canonicalKey] = property
                    }
                }
            }
        }
    }
    return ExtractedDriverProperties(properties.values.toList(), warnings.distinct())
}

private fun sslCaWarnings(url: ParsedUrl, surface: ConnectionUiSurface): List<String> =
    if (paramValue(url, "ssl-ca") != null || paramValue(url, "ssl_ca") != null) {
        listOf(
            when (surface) {
                ConnectionUiSurface.Desktop ->
                    "A CA path was included in the URL and was not imported. Configure custom trust through launch-profile JSON."
                ConnectionUiSurface.McpCli ->
                    "A CA path was included in the URL and was not imported. MCP does not load desktop launch profiles; MySQL uses the JVM trust store."
            },
        )
    } else {
        emptyList()
    }

private fun looksLikeSqlServerKeyValue(raw: String): Boolean =
    Regex(
            "(^|;)\\s*(server|data source|database|initial catalog|user id|uid)\\s*=",
            RegexOption.IGNORE_CASE,
        )
        .containsMatchIn(raw)

internal fun splitSemicolonRecords(raw: String): List<String> {
    val records = mutableListOf<String>()
    var current = StringBuilder()
    var quote: Char? = null
    var inBracedValue = false
    var atValueStart = false
    var seenEquals = false
    var index = 0

    while (index < raw.length) {
        val char = raw[index]
        if (quote != null) {
            current.append(char)
            if (char == quote) quote = null
            index += 1
            continue
        }

        if (inBracedValue) {
            current.append(char)
            if (char == '}') {
                if (index + 1 < raw.length && raw[index + 1] == '}') {
                    current.append('}')
                    index += 2
                    continue
                }
                inBracedValue = false
            }
            index += 1
            continue
        }

        if (atValueStart) {
            if (char.isWhitespace()) {
                current.append(char)
                index += 1
                continue
            }
            atValueStart = false
            if (char == '{') {
                inBracedValue = true
                current.append(char)
                index += 1
                continue
            }
        }

        if (char == '\'' || char == '"') {
            quote = char
            current.append(char)
            index += 1
            continue
        }

        if (char == '=' && !seenEquals) {
            seenEquals = true
            atValueStart = true
            current.append(char)
            index += 1
            continue
        }

        if (char == ';') {
            records.add(current.toString())
            current = StringBuilder()
            atValueStart = false
            seenEquals = false
            index += 1
            continue
        }

        current.append(char)
        index += 1
    }

    if (current.isNotEmpty()) records.add(current.toString())
    return records.filter { it.trim().isNotEmpty() }
}

private fun parseSemicolonKeyValues(raw: String): Map<String, String> {
    val props = linkedMapOf<String, String>()
    for (record in splitSemicolonRecords(raw)) {
        val eqIndex = record.indexOf('=')
        if (eqIndex < 0) continue
        val key = record.substring(0, eqIndex).trim().lowercase()
        val value = unwrapValue(record.substring(eqIndex + 1).trim())
        props[key] = value
    }
    return props
}

private fun parseSemicolonKeyValueList(raw: String): List<Pair<String, String>> =
    splitSemicolonRecords(raw).mapNotNull { record ->
        val eqIndex = record.indexOf('=')
        if (eqIndex < 0) return@mapNotNull null
        record.substring(0, eqIndex).trim() to unwrapValue(record.substring(eqIndex + 1).trim())
    }

private val SQL_SERVER_MANAGED_KEYS =
    setOf(
        "server",
        "data source",
        "address",
        "addr",
        "network address",
        "databasename",
        "database",
        "initial catalog",
        "user",
        "username",
        "user id",
        "uid",
        "password",
        "pwd",
        "encrypt",
        "trustservercertificate",
        "trust server certificate",
    )

private fun unwrapValue(value: String): String {
    if (value.startsWith('{') && value.endsWith('}')) {
        return value.substring(1, value.length - 1).replace("}}", "}")
    }
    if (
        (value.startsWith('"') && value.endsWith('"')) ||
            (value.startsWith('\'') && value.endsWith('\''))
    ) {
        return value.substring(1, value.length - 1)
    }
    return value
}

private fun findKey(props: Map<String, String>, keys: List<String>): String? {
    for (key in keys) {
        val value = props[key.lowercase()]
        if (value != null) return value
    }
    return null
}

private fun parseSqlServerHost(value: String): Pair<String, Int?> {
    var server = unwrapValue(value.trim())
    server = server.replace(Regex("^tcp:", RegexOption.IGNORE_CASE), "")
    if (server.isEmpty())
        throw ConnectionStringParseError("SQL Server connection string is missing a server.")

    if (server.startsWith('[')) {
        val close = server.indexOf(']')
        if (close < 0) {
            throw ConnectionStringParseError(
                "SQL Server connection string has an unclosed IPv6 host bracket.",
            )
        }
        val host = server.substring(1, close)
        val tail = server.substring(close + 1)
        if (tail.isNotEmpty() && !tail.startsWith(':') && !tail.startsWith(',')) {
            throw ConnectionStringParseError(
                "SQL Server connection string has an invalid server host.",
            )
        }
        val portText = tail.drop(1).trim()
        if (portText.isNotEmpty() && portText.toIntOrNull() == null) {
            throw ConnectionStringParseError("SQL Server connection string has an invalid port.")
        }
        return host to portText.toIntOrNull()
    }

    if (!server.contains(',') && server.count { it == ':' } > 1) {
        return server to null
    }
    val parts =
        if (server.contains(',')) server.split(',', limit = 2) else server.split(':', limit = 2)
    val host = parts[0].trim()
    val portText = parts.getOrNull(1)?.trim()
    if (portText != null && (portText.isEmpty() || portText.toIntOrNull() == null)) {
        throw ConnectionStringParseError("SQL Server connection string has an invalid port.")
    }
    return host to portText?.toIntOrNull()
}

private val AUTHORITY_END_CHARS = charArrayOf('/', '?', '#')

// Returns the `:password` span inside a URL's authority (`scheme://user:password@host`), or null
// when no userinfo password delimiter precedes `@`.
internal fun findUrlAuthorityAuth(raw: String): IntRange? {
    val schemeEnd = raw.indexOf("://")
    if (schemeEnd < 0) return null
    val authorityStart = schemeEnd + 3
    val authorityEnd =
        raw.indexOfAny(AUTHORITY_END_CHARS, authorityStart).let { if (it < 0) raw.length else it }
    val authority = raw.substring(authorityStart, authorityEnd)
    // Use the final @ because an unescaped password may contain @.
    val atIndex = authority.lastIndexOf('@')
    if (atIndex < 0) return null
    val colonIndex = authority.substring(0, atIndex).indexOf(':')
    if (colonIndex < 0) return null
    return (authorityStart + colonIndex) until (authorityStart + atIndex)
}

private fun passwordFromUrl(raw: String, url: ParsedUrl): String? {
    if (findUrlAuthorityAuth(raw) == null) return null
    val password = url.rawUserInfo?.substringAfter(':').orEmpty()
    return decodeComponent(password)
}

private fun stripBrackets(host: String): String =
    if (host.startsWith('[') && host.endsWith(']')) host.substring(1, host.length - 1) else host

internal fun decodeComponent(value: String?): String {
    if (value.isNullOrEmpty()) return value.orEmpty()
    val out = StringBuilder(value.length)
    var bytes: ByteArrayOutputStream? = null
    var index = 0
    while (index < value.length) {
        val ch = value[index]
        if (ch == '%' && index + 2 < value.length) {
            val hi = asciiHexDigit(value[index + 1])
            val lo = asciiHexDigit(value[index + 2])
            if (hi >= 0 && lo >= 0) {
                val buf = bytes ?: ByteArrayOutputStream().also { bytes = it }
                buf.write((hi shl 4) or lo)
                index += 3
                continue
            }
        }
        if (bytes != null && bytes.size() > 0) {
            out.append(bytes.toString(StandardCharsets.UTF_8))
            bytes.reset()
        }
        out.append(ch)
        index += 1
    }
    if (bytes != null && bytes.size() > 0) {
        out.append(bytes.toString(StandardCharsets.UTF_8))
    }
    return out.toString()
}

private fun asciiHexDigit(ch: Char): Int =
    when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

internal fun encodeComponent(value: String): String =
    URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")

private fun encodeSqlServerPropertyValue(value: String): String = "{${value.replace("}", "}}")}}"

fun formatConnectionString(def: com.safedb.model.ConnectionDef): String {
    val properties =
        def.driverProperties.joinToString("&") {
            "${encodeComponent(it.name)}=${encodeComponent(it.value)}"
        }
    val authority = formatHostPort(def.host, def.port)
    return when (def.dialect) {
        Dialect.Postgres -> {
            val sslMode = def.transportSecurity.mode.postgresSslMode()
            val query =
                listOf("sslmode=$sslMode", properties).filter(String::isNotEmpty).joinToString("&")
            "postgresql://${encodeComponent(def.username)}@$authority/${encodeComponent(def.database)}?$query"
        }
        Dialect.MySql -> {
            val sslMode = def.transportSecurity.mode.mySqlSslMode()
            val query =
                listOf("ssl-mode=$sslMode", properties).filter(String::isNotEmpty).joinToString("&")
            "mysql://${encodeComponent(def.username)}@$authority/${encodeComponent(def.database)}?$query"
        }
        Dialect.Mssql -> {
            // Deliberately not shared with applyMssqlSsl: an exported string carries only
            // the properties a driver needs to reproduce the mode, while connecting also
            // pins hostNameInCertificate.
            val security =
                when (def.transportSecurity.mode) {
                    TransportSecurityMode.VerifyIdentity,
                    TransportSecurityMode.VerifyCa ->
                        listOf("encrypt=true", "trustServerCertificate=false")
                    TransportSecurityMode.EncryptOnly ->
                        listOf("encrypt=true", "trustServerCertificate=true")
                    TransportSecurityMode.Disabled ->
                        listOf("encrypt=false", "trustServerCertificate=true")
                }
            buildList {
                    add("jdbc:sqlserver://$authority")
                    add("databaseName=${encodeSqlServerPropertyValue(def.database)}")
                    add("user=${encodeSqlServerPropertyValue(def.username)}")
                    addAll(security)
                    for ((name, value) in def.driverProperties) {
                        add("$name=${encodeSqlServerPropertyValue(value)}")
                    }
                }
                .joinToString(";")
        }
        Dialect.Oracle -> {
            val protocol =
                if (def.transportSecurity.mode == TransportSecurityMode.Disabled) "@//"
                else "@tcps://"
            val wallet =
                def.transportSecurity.oracleWalletLocation
                    ?.let { "wallet_location=${encodeComponent(it)}" }
                    .orEmpty()
            val query = listOf(wallet, properties).filter(String::isNotEmpty).joinToString("&")
            val suffix = query.takeIf(String::isNotEmpty)?.let { "?$it" }.orEmpty()
            "jdbc:oracle:thin:$protocol$authority/${encodeComponent(def.database)}$suffix"
        }
        Dialect.Db2 -> {
            // Credentials ride outside the URL, so like Oracle nothing secret is written into
            // the string. sslConnection stays here so a pasted URL round-trips the transport
            // mode. The connect URL omits it; JCC 12 rejects the property in both places.
            val sslConnection =
                if (def.transportSecurity.mode == TransportSecurityMode.Disabled) "false"
                else "true"
            val extra = def.driverProperties.joinToString("") { ";${it.name}=${it.value}" }
            "jdbc:db2://$authority/${def.database}:sslConnection=$sslConnection$extra;"
        }
    }
}
