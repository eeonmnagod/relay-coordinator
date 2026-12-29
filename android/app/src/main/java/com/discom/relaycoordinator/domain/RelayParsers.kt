package com.discom.relaycoordinator.domain

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Direct port of field-entry cleanup & normalization helpers from relay_app.py.
 */
object RelayParsers {

    private val STANDALONE_O = Regex("(?i)\\bO\\b")
    private val O_BEFORE_DOT = Regex("(?i)O(?=\\.)")
    private val O_AFTER_DOT = Regex("(?i)(?<=\\.)O")
    private val NUMBER_PATTERN = Regex("-?\\d+(?:\\.\\d+)?")
    private val CURVE_THREE_WORD = Regex("\\b3\\b")
    private val MVA_PATTERN = Regex("(\\d+(?:\\.\\d+)?)\\s*MVA")
    private val INVALID_TAB_CHARS = Regex("[\\\\/*?:\\[\\]]")

    /**
     * Cleans field-entered relay numbers:
     * - Fixes letter 'O' typed instead of '0' (e.g., 'O.03' -> 0.03, 'O' -> 0.0)
     * - Strips '%' signs and whitespace
     * - Returns null for 'No relay', blanks, or non-numeric text
     */
    fun cleanNumericField(value: String?): Double? {
        if (value == null) return null
        var s = value.trim()
        val lower = s.lowercase(Locale.ROOT)
        if (
            s.isEmpty() ||
            lower.contains("no relay") ||
            lower in setOf("nan", "none", "na", "n/a", "-", "null")
        ) {
            return null
        }
        s = STANDALONE_O.replace(s, "0")
        s = O_BEFORE_DOT.replace(s, "0")
        s = O_AFTER_DOT.replace(s, "0")
        s = s.replace("%", "").trim()
        return NUMBER_PATTERN.find(s)?.value?.toDoubleOrNull()
    }

    fun parseCtPrimary(ctStr: String?): Double? {
        if (ctStr.isNullOrBlank()) return null
        val s = ctStr.trim()
        val primaryPart = if (s.contains("/")) s.substringBefore("/") else s
        return cleanNumericField(primaryPart)
    }

    fun normalizeVoltageLabel(vStr: String?): String {
        val s = (vStr ?: "").lowercase(Locale.ROOT)
        return when {
            s.contains("132") -> "132 kV"
            s.contains("33") -> "33 kV"
            else -> "11 kV"
        }
    }

    fun normalizeCurveLabel(cStr: String?): String {
        val s = (cStr ?: "").trim().lowercase(Locale.ROOT)
        return when {
            s.contains("1.3") || s.contains("1,3") -> "1.3 Sec curve"
            s.contains("3.0") || CURVE_THREE_WORD.containsMatchIn(s) -> "3.0 Sec curve"
            else -> "1.3 Sec curve"
        }
    }

    fun parseVoltage(vStr: String?): Double {
        if (vStr == null) return 11.0
        return vStr.lowercase(Locale.ROOT)
            .replace("kv", "")
            .trim()
            .toDoubleOrNull() ?: 11.0
    }

    fun inferPtrMvaFromFeeder(feederName: String): Double? {
        return MVA_PATTERN.find(feederName.uppercase(Locale.ROOT))
            ?.groupValues
            ?.getOrNull(1)
            ?.toDoubleOrNull()
    }

    fun sanitizeTabName(rawName: String?): String {
        if (rawName.isNullOrBlank()) {
            return SimpleDateFormat("dd-MMM-yyyy", Locale.US).format(Date())
        }
        val clean = INVALID_TAB_CHARS.replace(rawName.trim().uppercase(Locale.ROOT), "-")
        return clean.take(95)
    }

    /**
     * Extracts Google Spreadsheet ID from a full URL or returns the raw value if already an ID.
     */
    fun extractSpreadsheetId(urlOrId: String): String? {
        val trimmed = urlOrId.trim()
        if (trimmed.isEmpty()) return null
        val match = Regex("/spreadsheets/d/([a-zA-Z0-9-_]+)").find(trimmed)
        if (match != null) return match.groupValues[1]
        if (Regex("^[a-zA-Z0-9-_]{20,}$").matches(trimmed)) return trimmed
        return null
    }
}
