package com.safedb.model

import java.security.MessageDigest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val CURRENT_CONNECTION_VERSION = 1
const val MAX_DRIVER_PROPERTIES = 50
const val MAX_DRIVER_PROPERTY_NAME_LENGTH = 128
const val MAX_DRIVER_PROPERTY_VALUE_LENGTH = 4_096

@Serializable
enum class TransportSecurityMode {
    @SerialName("VerifyIdentity") VerifyIdentity,
    @SerialName("VerifyCa") VerifyCa,
    @SerialName("EncryptOnly") EncryptOnly,
    @SerialName("Disabled") Disabled,
}

// Connecting and formatting a connection string must agree on these driver spellings, so both the
// JDBC URL builder and the connection-string formatter read them here.
fun TransportSecurityMode.postgresSslMode(): String =
    when (this) {
        TransportSecurityMode.VerifyIdentity -> "verify-full"
        TransportSecurityMode.VerifyCa -> "verify-ca"
        TransportSecurityMode.EncryptOnly -> "require"
        TransportSecurityMode.Disabled -> "disable"
    }

fun TransportSecurityMode.mySqlSslMode(): String =
    when (this) {
        TransportSecurityMode.VerifyIdentity -> "VERIFY_IDENTITY"
        TransportSecurityMode.VerifyCa -> "VERIFY_CA"
        TransportSecurityMode.EncryptOnly -> "REQUIRED"
        TransportSecurityMode.Disabled -> "DISABLED"
    }

@Serializable
data class TransportSecurity(
    val mode: TransportSecurityMode = TransportSecurityMode.VerifyIdentity,
    @SerialName("oracle_wallet_location") val oracleWalletLocation: String? = null,
)

@Serializable
enum class Dialect {
    @SerialName("Postgres") Postgres,
    @SerialName("MySql") MySql,
    @SerialName("Mssql") Mssql,
    @SerialName("Oracle") Oracle,
    @SerialName("Db2") Db2,
}

fun Dialect.displayName(): String =
    when (this) {
        Dialect.Postgres -> "PostgreSQL"
        Dialect.MySql -> "MySQL"
        Dialect.Mssql -> "SQL Server"
        Dialect.Oracle -> "Oracle"
        Dialect.Db2 -> "Db2"
    }

@Serializable data class DriverProperty(val name: String, val value: String)

class InvalidConnectionException(message: String) : IllegalArgumentException(message)

private val SENSITIVE_DRIVER_PROPERTY_FRAGMENTS =
    listOf(
        "password",
        "passwd",
        "pwd",
        "secret",
        "token",
        "credential",
        "privatekey",
        "accesskey",
        "apikey",
    )

private val SENSITIVE_DRIVER_PROPERTY_NAMES =
    setOf(
        // Microsoft JDBC's deprecated Azure Key Vault client-secret property does not
        // contain a generic secret fragment.
        "keyvaultproviderclientkey",
    )

private val COMMON_RESERVED_DRIVER_PROPERTIES =
    setOf(
        "url",
        "jdbcurl",
        "user",
        "username",
        "host",
        "hostname",
        "servername",
        "port",
        "portnumber",
        "database",
        "databasename",
        "readonly",
        "connecttimeout",
        "logintimeout",
        "sockettimeout",
    )

private val DIALECT_RESERVED_DRIVER_PROPERTIES =
    mapOf(
        Dialect.Postgres to
            setOf(
                "ssl",
                "sslmode",
                "sslfactory",
                "sslrootcert",
                "sslcert",
                "sslkey",
                "readonlymode",
                "cancelsignaltimeout",
            ),
        Dialect.MySql to
            setOf(
                "sslmode",
                "usessl",
                "requiressl",
                "verifyservercertificate",
                "allowpublickeyretrieval",
                "trustcertificatekeystoreurl",
                "trustcertificatekeystoretype",
                "clientcertificatekeystoreurl",
                "clientcertificatekeystoretype",
                "readonlypropagatestoserver",
            ),
        Dialect.Mssql to
            setOf(
                "encrypt",
                "trustservercertificate",
                "hostnameincertificate",
                "truststore",
                "truststoretype",
                "querytimeout",
                "locktimeout",
                "cancelquerytimeout",
            ),
        Dialect.Oracle to
            setOf(
                "walletlocation",
                "oraclenetwalletlocation",
                "oraclenetsslserverdnmatch",
                "oraclenetconnecttimeout",
                "oraclejdbcreadtimeout",
                "oraclenetreadtimeout",
            ),
        Dialect.Db2 to
            setOf(
                "sslconnection",
                "ssltruststorelocation",
                "ssltruststorepassword",
                "sslkeystorelocation",
                "sslkeystorepassword",
                "securitymechanism",
                "sslclienthostnamevalidation",
                "sslcertlocation",
                "blockingreadconnectiontimeout",
                "commandtimeout",
            ),
    )

private sealed interface DriverPropertyValueRule {
    fun validate(displayName: String, value: String): String?

    data object AnySafeString : DriverPropertyValueRule {
        override fun validate(displayName: String, value: String): String? = null
    }

    data object BooleanString : DriverPropertyValueRule {
        override fun validate(displayName: String, value: String): String? {
            val trimmed = value.trim()
            return if (
                trimmed.equals("true", ignoreCase = true) ||
                    trimmed.equals("false", ignoreCase = true)
            ) {
                null
            } else {
                "Value for '$displayName' must be 'true' or 'false'"
            }
        }
    }

    data class MinInt(val min: Int) : DriverPropertyValueRule {
        override fun validate(displayName: String, value: String): String? {
            val parsed = value.trim().toIntOrNull()
            return if (parsed != null && parsed >= min) {
                null
            } else {
                "Value for '$displayName' must be a whole number >= $min"
            }
        }
    }

    data class AllowedValues(val values: List<String>) : DriverPropertyValueRule {
        override fun validate(displayName: String, value: String): String? {
            val trimmed = value.trim()
            return if (values.any { it.equals(trimmed, ignoreCase = true) }) {
                null
            } else {
                "Value for '$displayName' must be one of: ${values.joinToString(", ")}"
            }
        }
    }

    data object MySqlSessionVariables : DriverPropertyValueRule {
        override fun validate(displayName: String, value: String): String? =
            validateMySqlSessionVariables(value)
    }
}

private class AllowedDriverProperty(
    val canonicalName: String,
    aliases: Set<String> = emptySet(),
    val valueRule: DriverPropertyValueRule = DriverPropertyValueRule.AnySafeString,
) {
    val lookupKeys: Set<String> =
        (setOf(canonicalName) + aliases).map(::lookupDriverPropertyKey).toSet()
}

private fun lookupDriverPropertyKey(name: String): String = name.trim().lowercase()

private val DIALECT_ALLOWED_DRIVER_PROPERTIES =
    mapOf(
        Dialect.Postgres to
            listOf(
                AllowedDriverProperty("ApplicationName", setOf("application_name")),
                AllowedDriverProperty("currentSchema", setOf("current_schema")),
                AllowedDriverProperty(
                    "targetServerType",
                    setOf("target_server_type"),
                    DriverPropertyValueRule.AllowedValues(
                        listOf(
                            "any",
                            "primary",
                            "secondary",
                            "preferSecondary",
                            "master",
                            "slave",
                            "preferSlave",
                        ),
                    ),
                ),
                AllowedDriverProperty("assumeMinServerVersion", setOf("assume_min_server_version")),
                AllowedDriverProperty(
                    "defaultRowFetchSize",
                    setOf("default_row_fetch_size"),
                    DriverPropertyValueRule.MinInt(0),
                ),
                AllowedDriverProperty(
                    "tcpKeepAlive",
                    setOf("tcp_keep_alive"),
                    DriverPropertyValueRule.BooleanString,
                ),
            ),
        Dialect.MySql to
            listOf(
                AllowedDriverProperty("connectionTimeZone"),
                AllowedDriverProperty("serverTimezone"),
                AllowedDriverProperty(
                    "forceConnectionTimeZoneToSession",
                    valueRule = DriverPropertyValueRule.BooleanString,
                ),
                AllowedDriverProperty(
                    "sessionVariables",
                    valueRule = DriverPropertyValueRule.MySqlSessionVariables,
                ),
                AllowedDriverProperty("characterEncoding"),
                AllowedDriverProperty("connectionCollation"),
                AllowedDriverProperty(
                    "zeroDateTimeBehavior",
                    valueRule =
                        DriverPropertyValueRule.AllowedValues(
                            listOf("CONVERT_TO_NULL", "EXCEPTION", "ROUND"),
                        ),
                ),
                AllowedDriverProperty(
                    "tinyInt1isBit",
                    valueRule = DriverPropertyValueRule.BooleanString,
                ),
                AllowedDriverProperty(
                    "transformedBitIsBoolean",
                    valueRule = DriverPropertyValueRule.BooleanString,
                ),
                AllowedDriverProperty(
                    "yearIsDateType",
                    valueRule = DriverPropertyValueRule.BooleanString,
                ),
                AllowedDriverProperty(
                    "useCompression",
                    valueRule = DriverPropertyValueRule.BooleanString,
                ),
                AllowedDriverProperty(
                    "tcpKeepAlive",
                    valueRule = DriverPropertyValueRule.BooleanString,
                ),
            ),
        Dialect.Mssql to
            listOf(
                AllowedDriverProperty("applicationName", setOf("application name")),
                AllowedDriverProperty(
                    "applicationIntent",
                    setOf("application intent"),
                    DriverPropertyValueRule.AllowedValues(listOf("ReadOnly", "ReadWrite")),
                ),
                AllowedDriverProperty(
                    "multiSubnetFailover",
                    setOf("multi subnet failover"),
                    DriverPropertyValueRule.BooleanString,
                ),
                AllowedDriverProperty("workstationID", setOf("workstation id")),
                AllowedDriverProperty(
                    "sendStringParametersAsUnicode",
                    valueRule = DriverPropertyValueRule.BooleanString,
                ),
                AllowedDriverProperty(
                    "sendTimeAsDatetime",
                    valueRule = DriverPropertyValueRule.BooleanString,
                ),
            ),
        Dialect.Oracle to
            listOf(
                AllowedDriverProperty(
                    "defaultRowPrefetch",
                    setOf("oracle.jdbc.defaultRowPrefetch"),
                    DriverPropertyValueRule.MinInt(1),
                ),
                AllowedDriverProperty(
                    "oracle.jdbc.timezoneAsRegion",
                    setOf("timezoneAsRegion"),
                    DriverPropertyValueRule.BooleanString,
                ),
                AllowedDriverProperty(
                    "defaultNChar",
                    setOf("oracle.jdbc.defaultNChar"),
                    DriverPropertyValueRule.BooleanString,
                ),
                AllowedDriverProperty($$"v$session.program"),
                AllowedDriverProperty($$"v$session.terminal"),
                AllowedDriverProperty($$"v$session.machine"),
                AllowedDriverProperty(
                    "oracle.net.keepAlive",
                    valueRule = DriverPropertyValueRule.BooleanString,
                ),
            ),
        Dialect.Db2 to
            listOf(
                AllowedDriverProperty("currentSchema"),
                AllowedDriverProperty("currentFunctionPath", setOf("currentPath")),
                AllowedDriverProperty("clientProgramName"),
                AllowedDriverProperty("clientApplicationInformation"),
                AllowedDriverProperty("clientWorkstation"),
                AllowedDriverProperty("clientAccountingInformation"),
            ),
    )

private val BLOCKED_MYSQL_SESSION_VARIABLES =
    setOf("transaction_read_only", "tx_read_only", "local_infile")

private fun isSessionVarStartChar(ch: Char): Boolean = ch in 'A'..'Z' || ch in 'a'..'z' || ch == '_'

private fun isSessionVarPartChar(ch: Char): Boolean = isSessionVarStartChar(ch) || ch in '0'..'9'

private fun isSafeUnquotedSessionVarChar(ch: Char): Boolean =
    ch in 'A'..'Z' ||
        ch in 'a'..'z' ||
        ch in '0'..'9' ||
        ch == '_' ||
        ch == '.' ||
        ch == ':' ||
        ch == '+' ||
        ch == '-'

internal fun validateMySqlSessionVariables(value: String): String? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) {
        return "Value for 'sessionVariables' cannot be blank"
    }
    if (
        ';' in trimmed ||
            '(' in trimmed ||
            ')' in trimmed ||
            '\\' in trimmed ||
            '#' in trimmed ||
            "--" in trimmed ||
            "/*" in trimmed ||
            "*/" in trimmed ||
            ":=" in trimmed
    ) {
        return "Value for 'sessionVariables' contains unsupported SQL syntax"
    }
    val segments = mutableListOf<String>()
    val current = StringBuilder()
    var inQuotes = false
    var i = 0
    while (i < trimmed.length) {
        val ch = trimmed[i]
        if (inQuotes) {
            current.append(ch)
            if (ch == '\'') {
                if (i + 1 < trimmed.length && trimmed[i + 1] == '\'') {
                    current.append('\'')
                    i += 2
                    continue
                }
                inQuotes = false
            }
            i += 1
        } else {
            when (ch) {
                '\'' -> {
                    inQuotes = true
                    current.append(ch)
                }
                ',' -> {
                    segments += current.toString()
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
            i += 1
        }
    }
    if (inQuotes) {
        return "Value for 'sessionVariables' has an unclosed single-quoted literal"
    }
    segments += current.toString()

    for (rawSegment in segments) {
        val segment = rawSegment.trim()
        if (segment.isEmpty()) {
            return "Value for 'sessionVariables' contains an empty assignment"
        }
        val eqIndex = segment.indexOf('=')
        if (eqIndex <= 0 || eqIndex == segment.lastIndex) {
            return "Value for 'sessionVariables' must use variable=value assignments"
        }
        val rawName = segment.substring(0, eqIndex).trim()
        val rawLiteral = segment.substring(eqIndex + 1).trim()
        val varName =
            when {
                rawName.startsWith("@@session.", ignoreCase = true) ->
                    rawName.substring("@@session.".length)
                rawName.startsWith("@@") -> rawName.substring(2)
                else -> rawName
            }
        if (
            varName.isEmpty() ||
                !isSessionVarStartChar(varName[0]) ||
                !varName.all(::isSessionVarPartChar)
        ) {
            return "Session variable '$rawName' is not a valid variable name"
        }
        if (varName.lowercase() in BLOCKED_MYSQL_SESSION_VARIABLES) {
            return "Session variable '$varName' is managed by Safe-DB"
        }
        if (rawLiteral.startsWith('\'')) {
            if (rawLiteral.length < 2 || !rawLiteral.endsWith('\'')) {
                return "Value for 'sessionVariables' has an invalid literal"
            }
            var j = 1
            while (j < rawLiteral.lastIndex) {
                if (rawLiteral[j] == '\'') {
                    if (j + 1 < rawLiteral.lastIndex && rawLiteral[j + 1] == '\'') {
                        j += 2
                        continue
                    }
                    return "Value for 'sessionVariables' contains an unescaped single quote"
                }
                j += 1
            }
        } else if (rawLiteral.isEmpty() || !rawLiteral.all(::isSafeUnquotedSessionVarChar)) {
            return "Value for 'sessionVariables' contains an unsupported literal"
        }
    }
    return null
}

private fun findAllowedDriverProperty(dialect: Dialect, name: String): AllowedDriverProperty? {
    val key = lookupDriverPropertyKey(name)
    if (key.isEmpty()) return null
    return DIALECT_ALLOWED_DRIVER_PROPERTIES.getValue(dialect).firstOrNull { key in it.lookupKeys }
}

fun allowedDriverPropertyNames(dialect: Dialect): List<String> =
    DIALECT_ALLOWED_DRIVER_PROPERTIES.getValue(dialect).map { it.canonicalName }

fun canonicalAllowedDriverPropertyName(dialect: Dialect, name: String): String? =
    findAllowedDriverProperty(dialect, name)?.canonicalName

fun isAllowedDriverPropertyName(dialect: Dialect, name: String): Boolean =
    canonicalAllowedDriverPropertyName(dialect, name) != null

fun validateAllowedDriverPropertyValue(dialect: Dialect, name: String, value: String): String? {
    val allowed =
        findAllowedDriverProperty(dialect, name)
            ?: return "Driver parameter '$name' is not supported for ${dialect.displayName()}"
    return allowed.valueRule.validate(name.trim(), value)
}

private fun normalizedDriverPropertyName(name: String): String =
    name.lowercase().filter(Char::isLetterOrDigit)

fun isSensitiveDriverPropertyName(name: String): Boolean {
    val normalized = normalizedDriverPropertyName(name)
    return normalized in SENSITIVE_DRIVER_PROPERTY_NAMES ||
        SENSITIVE_DRIVER_PROPERTY_FRAGMENTS.any(normalized::contains)
}

fun isReservedDriverPropertyName(dialect: Dialect, name: String): Boolean {
    val normalized = normalizedDriverPropertyName(name)
    return normalized in COMMON_RESERVED_DRIVER_PROPERTIES ||
        normalized in DIALECT_RESERVED_DRIVER_PROPERTIES.getValue(dialect)
}

fun validateDriverProperties(dialect: Dialect, properties: List<DriverProperty>): Result<Unit> {
    if (properties.size > MAX_DRIVER_PROPERTIES) {
        return Result.failure(
            InvalidConnectionException(
                "At most $MAX_DRIVER_PROPERTIES driver parameters are allowed",
            ),
        )
    }
    val seen = mutableSetOf<String>()
    properties.forEach { property ->
        if (property.name.isBlank()) {
            return Result.failure(InvalidConnectionException("Driver parameter names are required"))
        }
        if (property.name != property.name.trim()) {
            return Result.failure(
                InvalidConnectionException(
                    "Driver parameter names cannot start or end with whitespace",
                ),
            )
        }
        if (property.name.length > MAX_DRIVER_PROPERTY_NAME_LENGTH) {
            return Result.failure(
                InvalidConnectionException(
                    "Driver parameter names cannot exceed $MAX_DRIVER_PROPERTY_NAME_LENGTH characters",
                ),
            )
        }
        if (property.value.length > MAX_DRIVER_PROPERTY_VALUE_LENGTH) {
            return Result.failure(
                InvalidConnectionException(
                    "Driver parameter values cannot exceed $MAX_DRIVER_PROPERTY_VALUE_LENGTH characters",
                ),
            )
        }
        if (property.name.any(Char::isISOControl) || property.value.any(Char::isISOControl)) {
            return Result.failure(
                InvalidConnectionException("Driver parameters cannot contain control characters"),
            )
        }
        if (dialect == Dialect.Db2 && (';' in property.name || ';' in property.value)) {
            return Result.failure(
                InvalidConnectionException(
                    "Db2 driver parameters cannot contain ';'; the JDBC URL uses it as a separator",
                ),
            )
        }
        if (isSensitiveDriverPropertyName(property.name)) {
            return Result.failure(
                InvalidConnectionException(
                    "Driver parameter '${property.name}' may contain a secret and cannot be saved",
                ),
            )
        }
        if (isReservedDriverPropertyName(dialect, property.name)) {
            return Result.failure(
                InvalidConnectionException(
                    "Driver parameter '${property.name}' is managed by Safe-DB",
                ),
            )
        }
        val canonical =
            canonicalAllowedDriverPropertyName(dialect, property.name)
                ?: return Result.failure(
                    InvalidConnectionException(
                        "Driver parameter '${property.name}' is not supported for ${dialect.displayName()} " +
                            "(supported: ${allowedDriverPropertyNames(dialect).joinToString(", ")})",
                    ),
                )
        validateAllowedDriverPropertyValue(dialect, property.name, property.value)?.let { reason ->
            return Result.failure(InvalidConnectionException(reason))
        }
        if (!seen.add(canonical.lowercase())) {
            return Result.failure(
                InvalidConnectionException("Driver parameter names must be unique (ignoring case)"),
            )
        }
    }
    return Result.success(Unit)
}

private val INVALID_HOST_CHARS = setOf(';', '/', '?', '#', '@', '=', '&', ',', '\\', '{', '}')
private val INVALID_DATABASE_CHARS = setOf(';', '/', '?', '#', '@', '=', '&', '\\', '{', '}')

internal fun isAsciiConnectChar(ch: Char): Boolean =
    ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '.' || ch == '-' || ch == '_'

internal fun stripHostBrackets(host: String): String =
    if (host.startsWith('[') && host.endsWith(']')) host.substring(1, host.length - 1) else host

internal fun isValidIpv6HostLiteral(host: String): Boolean {
    val hasOpen = '[' in host
    val hasClose = ']' in host
    val candidate =
        when {
            hasOpen && hasClose ->
                if (host.startsWith('[') && host.endsWith(']')) {
                    host.substring(1, host.length - 1)
                } else {
                    return false
                }
            hasOpen || hasClose -> return false
            else -> host
        }
    return candidate.count { it == ':' } >= 2 &&
        candidate.any { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } &&
        candidate.all {
            it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.'
        }
}

fun validateConnectionHost(dialect: Dialect?, host: String): Result<Unit> {
    if (host.trim().isEmpty()) {
        return Result.failure(InvalidConnectionException("Host is required"))
    }
    if (host.any(Char::isISOControl)) {
        return Result.failure(
            InvalidConnectionException("Host cannot contain control characters"),
        )
    }
    if (host.any(Char::isWhitespace)) {
        return Result.failure(InvalidConnectionException("Host cannot contain whitespace"))
    }
    if (host.any { it in INVALID_HOST_CHARS }) {
        return Result.failure(
            InvalidConnectionException(
                "Host cannot contain ';', '/', '?', '#', '@', '=', '&', ',', '\\', '{', or '}'",
            ),
        )
    }
    if ((':' in host || '[' in host || ']' in host) && !isValidIpv6HostLiteral(host)) {
        return Result.failure(InvalidConnectionException("Host contains invalid characters"))
    }
    if (
        dialect == Dialect.Oracle &&
            !isValidIpv6HostLiteral(host) &&
            host.any { !isAsciiConnectChar(it) }
    ) {
        return Result.failure(InvalidConnectionException("Host contains invalid characters"))
    }
    return Result.success(Unit)
}

fun validateConnectionDatabase(
    dialect: Dialect?,
    database: String,
    fieldLabel: String = "Database",
): Result<Unit> {
    if (database.trim().isEmpty()) {
        return Result.failure(InvalidConnectionException("$fieldLabel is required"))
    }
    if (database.any(Char::isISOControl)) {
        return Result.failure(
            InvalidConnectionException("$fieldLabel cannot contain control characters"),
        )
    }
    if (database.any { it in INVALID_DATABASE_CHARS }) {
        return Result.failure(
            InvalidConnectionException(
                "$fieldLabel cannot contain ';', '/', '?', '#', '@', '=', '&', '\\', '{', or '}'",
            ),
        )
    }
    // ':' stays legal in the host so IPv6 literals such as "::1" still validate;
    // jdbcAuthority brackets those hosts. On Db2 ':' in database starts extra JDBC URL
    // properties.
    if (dialect == Dialect.Db2 && ':' in database) {
        return Result.failure(
            InvalidConnectionException(
                "$fieldLabel cannot contain ':', ';', '/', '?', '#', '@', '=', '&', '\\', '{', or '}'",
            ),
        )
    }
    if (dialect == Dialect.Oracle && database.any { !isAsciiConnectChar(it) }) {
        return Result.failure(InvalidConnectionException("$fieldLabel contains invalid characters"))
    }
    return Result.success(Unit)
}

@Serializable
data class ConnectionDef(
    val version: Int = CURRENT_CONNECTION_VERSION,
    val id: String,
    val name: String,
    val dialect: Dialect,
    val host: String,
    val port: Int,
    val database: String,
    val username: String,
    @SerialName("transport_security")
    val transportSecurity: TransportSecurity = TransportSecurity(),
    @SerialName("driver_properties") val driverProperties: List<DriverProperty> = emptyList(),
) {
    fun credentialFingerprint(): String {
        val canonicalHost = stripHostBrackets(host.trim())
        val material =
            if (driverProperties.isEmpty()) {
                Json.encodeToString(
                    LegacyFingerprintMaterial.serializer(),
                    LegacyFingerprintMaterial(
                        dialect,
                        canonicalHost,
                        port,
                        database,
                        username,
                        transportSecurity,
                    ),
                )
            } else {
                val canonicalProperties =
                    driverProperties.sortedWith(
                        compareBy<DriverProperty> { it.name.lowercase() }
                            .thenBy { it.name }
                            .thenBy { it.value },
                    )
                Json.encodeToString(
                    DriverPropertyFingerprintMaterial.serializer(),
                    DriverPropertyFingerprintMaterial(
                        dialect,
                        canonicalHost,
                        port,
                        database,
                        username,
                        transportSecurity,
                        canonicalProperties,
                    ),
                )
            }
        val digest = MessageDigest.getInstance("SHA-256").digest(material.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun validate(): Result<Unit> {
        if (version != CURRENT_CONNECTION_VERSION) {
            return Result.failure(
                InvalidConnectionException(
                    "Unsupported connection version $version; expected $CURRENT_CONNECTION_VERSION",
                ),
            )
        }
        if (id.trim().isEmpty())
            return Result.failure(InvalidConnectionException("Connection id is required"))
        validateConnectionHost(dialect, host).getOrElse {
            return Result.failure(it)
        }
        validateConnectionDatabase(dialect, database).getOrElse {
            return Result.failure(it)
        }
        if (username.trim().isEmpty())
            return Result.failure(InvalidConnectionException("Username is required"))
        if (port !in 1..65535) {
            return Result.failure(InvalidConnectionException("Port must be between 1 and 65535"))
        }
        if (
            dialect == Dialect.Oracle &&
                transportSecurity.mode != TransportSecurityMode.Disabled &&
                transportSecurity.oracleWalletLocation.isNullOrBlank()
        ) {
            return Result.failure(
                InvalidConnectionException(
                    "Verified Oracle TCPS requires an Oracle wallet location",
                ),
            )
        }
        validateDriverProperties(dialect, driverProperties).getOrElse {
            return Result.failure(it)
        }
        return Result.success(Unit)
    }
}

@Serializable
private data class LegacyFingerprintMaterial(
    val dialect: Dialect,
    val host: String,
    val port: Int,
    val database: String,
    val username: String,
    @SerialName("transport_security") val transportSecurity: TransportSecurity,
)

@Serializable
private data class DriverPropertyFingerprintMaterial(
    val dialect: Dialect,
    val host: String,
    val port: Int,
    val database: String,
    val username: String,
    @SerialName("transport_security") val transportSecurity: TransportSecurity,
    @SerialName("driver_properties") val driverProperties: List<DriverProperty>,
)
