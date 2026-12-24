// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.context

/**
 * Mandatory scrubbing before any context event is stored. One-time codes, passwords and full
 * card/account numbers must never reach disk, the Worker, or Muse. Applied to every title/body.
 */
object Redactor {
    const val MARK = "[redacted]"

    // IBAN: 2 letters + 2 digits + up to 30 alphanumerics (spaces allowed between groups).
    private val iban = Regex("""\b[A-Z]{2}\d{2}(?:[ ]?[A-Z0-9]{4}){2,7}(?:[ ]?[A-Z0-9]{1,3})?\b""")
    // Card-like: 13-19 digits, optionally grouped by spaces or dashes.
    private val card = Regex("""\b(?:\d[ -]?){12,18}\d\b""")
    // Long bare digit runs (account numbers, long references). Shorter runs (amounts, years,
    // phone numbers up to 11 digits starting with 0/+) survive unless an OTP keyword is near.
    private val longDigits = Regex("""\b\d{12,}\b""")
    // OTP: a keyword in English or Arabic near a 4-8 digit code, either order.
    private val otpAfter = Regex(
        """(?i)(otp|one[- ]?time (?:code|password)|verification code|security code|confirmation code|رمز (?:التحقق|التأكيد|الدخول)|كود (?:التحقق|التأكيد|الدخول)|رمزك|الكود)[:\s]*?(?:is|:|هو)?[:\s]*?(\d[\d ]{2,10}\d)"""
    )
    private val otpBefore = Regex(
        """(?i)(\d{4,8})\s+(?:is your|هو)?\s*(?:otp|verification code|security code|رمز التحقق|كود التحقق)"""
    )
    // Password values stated in text: "password: hunter2", "كلمة السر هي ...".
    private val password = Regex(
        """(?i)(password|passwd|كلمة السر|كلمة المرور|الباسورد)\s*(?:is|:|=|هي)?\s*(\S+)"""
    )

    private val financeHints = listOf(
        "bank", "wallet", "vodafone cash", "instapay", "fawry", "paymob", "aman", "masary",
        "بنك", "محفظة", "فودافون كاش", "انستاباي", "فوري",
    )

    /** True for banking/wallet apps or titles: store the bare minimum, no body details. */
    fun isFinance(packageName: String?, title: String?): Boolean {
        val hay = ((packageName ?: "") + " " + (title ?: "")).lowercase()
        return financeHints.any { it in hay }
    }

    fun scrub(text: String?): String? {
        if (text.isNullOrEmpty()) return text
        var out = text
        out = iban.replace(out, MARK)
        out = card.replace(out) { m ->
            val digits = m.value.count { it.isDigit() }
            if (digits in 13..19) MARK else m.value
        }
        out = longDigits.replace(out, MARK)
        out = otpAfter.replace(out) { m -> m.value.replace(m.groupValues[2], MARK) }
        out = otpBefore.replace(out) { m -> m.value.replace(m.groupValues[1], MARK) }
        out = password.replace(out) { m -> m.value.replace(m.groupValues[2], MARK) }
        return out
    }

    /** Finance notifications keep app + scrubbed title only; the body never leaves the app. */
    fun scrubNotification(packageName: String?, title: String?, body: String?): Pair<String?, String?> =
        if (isFinance(packageName, title)) scrub(title) to "[finance notification: details omitted]"
        else scrub(title) to scrub(body)
}
