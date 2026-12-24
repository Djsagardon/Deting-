package com.example.util

import java.util.Calendar
import java.util.GregorianCalendar

/**
 * Validated Date of Birth components using standard Indian DD / MM / YYYY input order
 * and unambiguous ISO-8601 (`YYYY-MM-DD`) persistence format.
 */
data class ParsedDob(
    val day: Int,
    val month: Int,
    val year: Int,
    val age: Int
) {
    /** Canonical Firestore persistence format (`YYYY-MM-DD`). */
    fun toStorageString(): String = "%04d-%02d-%02d".format(year, month, day)

    /** User-facing Indian display format (`DD / MM / YYYY`). */
    fun toDisplayString(): String = "%02d / %02d / %04d".format(day, month, year)

    fun dayPadded(): String = "%02d".format(day)
    fun monthPadded(): String = "%02d".format(month)
    fun yearPadded(): String = "%04d".format(year)
}

sealed class DobValidationResult {
    data class Valid(val parsed: ParsedDob) : DobValidationResult()
    data class Invalid(val errorMessage: String) : DobValidationResult()
}

/**
 * Strict calendar and age validator for Date of Birth input (`DD / MM / YYYY`).
 *
 * Guarantees:
 * - Rejects blank or partial inputs
 * - Rejects impossible calendar dates (e.g. Feb 30, non-leap Feb 29, Apr 31)
 * - Rejects future dates
 * - Enforces exact 18+ age eligibility down to month and day
 * - Parses both canonical `YYYY-MM-DD` and legacy `DD/MM/YYYY` stored values without fabricating defaults
 */
object DobValidator {

    const val MIN_AGE_YEARS = 18
    const val MAX_AGE_YEARS = 120
    const val MIN_BIRTH_YEAR = 1900

    fun validate(
        dayRaw: String,
        monthRaw: String,
        yearRaw: String,
        today: Calendar = Calendar.getInstance()
    ): DobValidationResult {
        val dStr = dayRaw.trim()
        val mStr = monthRaw.trim()
        val yStr = yearRaw.trim()

        if (dStr.isEmpty() && mStr.isEmpty() && yStr.isEmpty()) {
            return DobValidationResult.Invalid("Please enter your date of birth (DD / MM / YYYY).")
        }
        if (dStr.isEmpty() || mStr.isEmpty() || yStr.isEmpty()) {
            return DobValidationResult.Invalid("Please enter Day, Month, and Year (DD / MM / YYYY).")
        }
        if (yStr.length != 4) {
            return DobValidationResult.Invalid("Please enter a 4-digit birth year (YYYY).")
        }

        val day = dStr.toIntOrNull()
            ?: return DobValidationResult.Invalid("Day must be a valid calendar day.")
        val month = mStr.toIntOrNull()
            ?: return DobValidationResult.Invalid("Month must be a number between 01 and 12.")
        val year = yStr.toIntOrNull()
            ?: return DobValidationResult.Invalid("Year must be a valid 4-digit year.")

        if (month !in 1..12) {
            return DobValidationResult.Invalid("Month must be between 01 and 12.")
        }

        val currentYear = today.get(Calendar.YEAR)
        val currentMonth = today.get(Calendar.MONTH) + 1
        val currentDay = today.get(Calendar.DAY_OF_MONTH)

        if (year < MIN_BIRTH_YEAR) {
            return DobValidationResult.Invalid("Please enter a valid birth year ($MIN_BIRTH_YEAR or later).")
        }
        if (year > currentYear) {
            return DobValidationResult.Invalid("Date of birth cannot be in the future.")
        }

        val maxDayInMonth = daysInMonth(year, month)
        if (day !in 1..maxDayInMonth) {
            val monthName = monthDisplayName(month)
            return DobValidationResult.Invalid("$monthName $year has only $maxDayInMonth days.")
        }

        // Strict non-lenient calendar check as a second guard.
        val cal = GregorianCalendar().apply {
            isLenient = false
            clear()
            set(year, month - 1, day)
        }
        val verified = runCatching {
            cal.get(Calendar.YEAR) == year &&
                cal.get(Calendar.MONTH) == month - 1 &&
                cal.get(Calendar.DAY_OF_MONTH) == day
        }.getOrDefault(false)

        if (!verified) {
            return DobValidationResult.Invalid("Please enter a valid calendar date.")
        }

        val isFutureDate = year > currentYear ||
            (year == currentYear && month > currentMonth) ||
            (year == currentYear && month == currentMonth && day > currentDay)
        if (isFutureDate) {
            return DobValidationResult.Invalid("Date of birth cannot be in the future.")
        }

        val exactAge = calculateExactAge(
            birthYear = year,
            birthMonth = month,
            birthDay = day,
            today = today
        )

        if (exactAge < MIN_AGE_YEARS) {
            return DobValidationResult.Invalid("You must be at least $MIN_AGE_YEARS years old to use Mini Match.")
        }
        if (exactAge > MAX_AGE_YEARS) {
            return DobValidationResult.Invalid("Please enter a valid date of birth.")
        }

        return DobValidationResult.Valid(
            ParsedDob(
                day = day,
                month = month,
                year = year,
                age = exactAge
            )
        )
    }

    /**
     * Parses a previously stored Firestore `dob` string into Indian `(day, month, year)` padded strings.
     * Returns `Triple("", "", "")` if blank or malformed — NEVER fabricates a default date.
     *
     * Supported stored formats:
     * - Canonical ISO `YYYY-MM-DD` (or `YYYY/MM/DD`)
     * - Legacy Bondly `DD/MM/YYYY` (or `DD-MM-YYYY`)
     */
    fun parseStoredDobToDmyStrings(rawDob: String?): Triple<String, String, String> {
        val trimmed = rawDob?.trim().orEmpty()
        if (trimmed.isEmpty()) return Triple("", "", "")

        val parts = trimmed.split("-", "/").map { it.trim() }
        if (parts.size != 3) return Triple("", "", "")

        val yearInt: Int
        val monthInt: Int
        val dayInt: Int

        if (parts[0].length == 4) {
            // Canonical ISO YYYY-MM-DD
            yearInt = parts[0].toIntOrNull() ?: return Triple("", "", "")
            monthInt = parts[1].toIntOrNull() ?: return Triple("", "", "")
            dayInt = parts[2].toIntOrNull() ?: return Triple("", "", "")
        } else if (parts[2].length == 4) {
            // Legacy Bondly DD/MM/YYYY unless second token > 12 (unambiguously MM/DD/YYYY)
            val first = parts[0].toIntOrNull() ?: return Triple("", "", "")
            val second = parts[1].toIntOrNull() ?: return Triple("", "", "")
            yearInt = parts[2].toIntOrNull() ?: return Triple("", "", "")
            if (second > 12 && first in 1..12) {
                monthInt = first
                dayInt = second
            } else {
                dayInt = first
                monthInt = second
            }
        } else {
            return Triple("", "", "")
        }

        if (monthInt !in 1..12 || yearInt < MIN_BIRTH_YEAR) return Triple("", "", "")
        val maxDay = daysInMonth(yearInt, monthInt)
        if (dayInt !in 1..maxDay) return Triple("", "", "")

        return Triple(
            "%02d".format(dayInt),
            "%02d".format(monthInt),
            "%04d".format(yearInt)
        )
    }

    fun calculateExactAgeFromStoredDob(
        rawDob: String?,
        today: Calendar = Calendar.getInstance()
    ): Int {
        val (dayStr, monthStr, yearStr) = parseStoredDobToDmyStrings(rawDob)
        if (dayStr.isEmpty() || monthStr.isEmpty() || yearStr.isEmpty()) return 0
        val day = dayStr.toIntOrNull() ?: return 0
        val month = monthStr.toIntOrNull() ?: return 0
        val year = yearStr.toIntOrNull() ?: return 0
        return calculateExactAge(year, month, day, today).coerceAtLeast(0)
    }

    fun calculateExactAge(
        birthYear: Int,
        birthMonth: Int,
        birthDay: Int,
        today: Calendar = Calendar.getInstance()
    ): Int {
        val currentYear = today.get(Calendar.YEAR)
        val currentMonth = today.get(Calendar.MONTH) + 1
        val currentDay = today.get(Calendar.DAY_OF_MONTH)
        var age = currentYear - birthYear
        if (currentMonth < birthMonth || (currentMonth == birthMonth && currentDay < birthDay)) {
            age -= 1
        }
        return age
    }

    fun isLeapYear(year: Int): Boolean {
        return (year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)
    }

    fun daysInMonth(year: Int, month: Int): Int {
        return when (month) {
            1, 3, 5, 7, 8, 10, 12 -> 31
            4, 6, 9, 11 -> 30
            2 -> if (isLeapYear(year)) 29 else 28
            else -> 0
        }
    }

    private fun monthDisplayName(month: Int): String = when (month) {
        1 -> "January"
        2 -> "February"
        3 -> "March"
        4 -> "April"
        5 -> "May"
        6 -> "June"
        7 -> "July"
        8 -> "August"
        9 -> "September"
        10 -> "October"
        11 -> "November"
        12 -> "December"
        else -> "Month $month"
    }
}
