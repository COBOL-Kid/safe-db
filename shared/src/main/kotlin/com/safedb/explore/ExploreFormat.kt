package com.safedb.explore

import com.safedb.model.ResultCell
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Currency
import java.util.Locale

internal fun createGroupedAutoDecimalFormat(locale: Locale = Locale.getDefault()): DecimalFormat =
    DecimalFormat("#,##0.########", DecimalFormatSymbols.getInstance(locale)).apply {
        roundingMode = RoundingMode.HALF_EVEN
    }

fun formatExploreNumber(value: BigDecimal, format: PivotNumberFormat): String {
    if (format.kind == NumberFormatKind.Auto) return value.stripTrailingZeros().toPlainString()
    val decimals = format.decimals.coerceIn(0, 8)
    val symbols = DecimalFormatSymbols.getInstance(Locale.getDefault())
    val pattern = buildString {
        append(if (format.thousandsSeparator) "#,##0" else "0")
        if (decimals > 0) append('.').append("0".repeat(decimals))
    }
    return when (format.kind) {
        NumberFormatKind.Number -> DecimalFormat(pattern, symbols).format(value)
        NumberFormatKind.Percent -> DecimalFormat("$pattern%", symbols).format(value)
        NumberFormatKind.Currency ->
            DecimalFormat("¤$pattern", symbols)
                .apply {
                    runCatching { Currency.getInstance(format.currencyCode) }
                        .getOrNull()
                        ?.let { currency = it }
                }
                .format(value)
        NumberFormatKind.Scientific ->
            DecimalFormat("0.${"0".repeat(decimals)}E0", symbols).format(value)
    }
}

fun formatWorksheetCellNumber(value: ResultCell, format: PivotNumberFormat?): String? {
    val applied = format ?: return null
    if (applied.kind == NumberFormatKind.Auto) return null
    // BigDecimal has no NaN or infinity, so non-finite doubles return null so GUI/CSV/HTML callers
    // fall back to their plain rendering.
    val number =
        when (value) {
            is ResultCell.IntegerCell -> BigDecimal.valueOf(value.value)
            is ResultCell.FloatCell ->
                value.value.takeIf(Double::isFinite)?.let(BigDecimal::valueOf)
            else -> null
        } ?: return null
    return formatExploreNumber(number, applied)
}
