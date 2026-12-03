package com.safedb.explore

import java.math.BigDecimal
import java.math.MathContext

data class FormulaResult(val value: BigDecimal?, val error: String? = null)

fun validatePivotMeasureFormula(
    measureAlias: String,
    formula: String,
    measures: List<PivotMeasure>,
): String? {
    if (formula.isBlank()) return "Formula cannot be blank"
    val allAliases =
        measures.associate { it.alias to BigDecimal.ONE } + (measureAlias to BigDecimal.ONE)
    evaluatePivotFormula(formula, allAliases).error?.let {
        return it
    }
    val references = formulaReferences(formula)
    if (measureAlias in references) {
        return "Formula cannot reference [$measureAlias]"
    }
    val formulaByAlias = measures.associate { it.alias to it.formula }
    fun dependsOnTarget(start: String): Boolean {
        val visited = mutableSetOf<String>()
        val stack = ArrayDeque<String>()
        stack.addLast(start)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (current == measureAlias) return true
            if (!visited.add(current)) continue
            val expr = formulaByAlias[current] ?: continue
            formulaReferences(expr).forEach(stack::addLast)
        }
        return false
    }
    val cyclicRef = references.firstOrNull(::dependsOnTarget)
    if (cyclicRef != null) {
        return "Formula creates a circular reference via [$cyclicRef]"
    }
    return null
}

fun evaluatePivotFormula(
    formula: String,
    values: Map<String, BigDecimal?>,
    referenceLabel: String = "measure",
): FormulaResult = runCatching {
    PivotFormulaParser(formula, values, referenceLabel).parse()
}
    .fold(
        onSuccess = { FormulaResult(it) },
        onFailure = { FormulaResult(null, it.message ?: "Invalid formula") },
    )

private class PivotFormulaParser(
    private val source: String,
    private val values: Map<String, BigDecimal?>,
    private val referenceLabel: String,
) {
    private var offset = 0

    fun parse(): BigDecimal? {
        val value = parseExpression()
        skipWhitespace()
        require(offset == source.length) {
            "Unexpected '${source[offset]}' at position ${offset + 1}"
        }
        return value
    }

    private fun parseExpression(): BigDecimal? {
        var value = parseTerm()
        while (true) {
            skipWhitespace()
            value =
                when {
                    consume('+') -> combine(value, parseTerm(), BigDecimal::add)
                    consume('-') -> combine(value, parseTerm(), BigDecimal::subtract)
                    else -> return value
                }
        }
    }

    private fun parseTerm(): BigDecimal? {
        var value = parseFactor()
        while (true) {
            skipWhitespace()
            value =
                when {
                    consume('*') -> combine(value, parseFactor(), BigDecimal::multiply)
                    consume('/') -> {
                        val right = parseFactor()
                        if (right != null && right.compareTo(BigDecimal.ZERO) == 0) {
                            throw IllegalArgumentException("Division by zero")
                        }
                        if (value == null || right == null) null
                        else value.divide(right, MathContext.DECIMAL128)
                    }
                    else -> return value
                }
        }
    }

    private fun parseFactor(): BigDecimal? {
        skipWhitespace()
        if (consume('+')) return parseFactor()
        if (consume('-')) return parseFactor()?.negate()
        if (consume('(')) {
            val value = parseExpression()
            skipWhitespace()
            require(consume(')')) { "Missing ')'" }
            return value
        }
        if (peek() == '[') return parseReference()
        return parseNumber()
    }

    private fun parseReference(): BigDecimal? {
        consume('[')
        val end = source.indexOf(']', startIndex = offset)
        require(end >= 0) { "Missing ']' in $referenceLabel reference" }
        val alias = source.substring(offset, end).trim()
        require(alias.isNotEmpty()) {
            "${referenceLabel.replaceFirstChar(Char::uppercase)} reference cannot be empty"
        }
        offset = end + 1
        require(values.containsKey(alias)) { "Unknown $referenceLabel '$alias'" }
        return values[alias]
    }

    private fun parseNumber(): BigDecimal {
        val start = offset
        var seenDot = false
        while (offset < source.length) {
            val char = source[offset]
            if (char.isDigit()) {
                offset++
            } else if (char == '.' && !seenDot) {
                seenDot = true
                offset++
            } else {
                break
            }
        }
        require(offset > start) {
            "Expected a number, $referenceLabel reference, or '(' at position ${offset + 1}"
        }
        return source.substring(start, offset).toBigDecimalOrNull()
            ?: throw IllegalArgumentException("Invalid number at position ${start + 1}")
    }

    private fun combine(
        left: BigDecimal?,
        right: BigDecimal?,
        operation: (BigDecimal, BigDecimal) -> BigDecimal,
    ): BigDecimal? = if (left == null || right == null) null else operation(left, right)

    private fun skipWhitespace() {
        while (offset < source.length && source[offset].isWhitespace()) offset++
    }

    private fun consume(expected: Char): Boolean {
        if (offset >= source.length || source[offset] != expected) return false
        offset++
        return true
    }

    private fun peek(): Char? = source.getOrNull(offset)
}
