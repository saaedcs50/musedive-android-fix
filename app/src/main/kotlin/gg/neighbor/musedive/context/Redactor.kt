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
    private val iban = Regex("""(?i)\b[A-Z]{2}\d{2}(?:[ ]?[A-Z0-9]{4}){2,7}(?:[ ]?[A-Z0-9]{1,3})?\b""")
    // Card-like: 13-19 digits, optionally grouped by spaces or dashes.
    private val card = Regex("""\b(?:\d[ -]?){12,18}\d\b""")
    // Long bare digit runs (account numbers, long references). Shorter runs (amounts, years,
    // phone numbers up to 11 digits starting with 0/+) survive unless an OTP keyword is near.
    private val longDigits = Regex("""\b\d{12,}\b""")
    // OTP: a keyword in English or Arabic near a 4-8 digit code, either order.
    private val otpAfter = Regex(
        """(?i)(otp|one[- ]?time (?:code|password)|verification code|security code|confirmation code|login code|sign[- ]?in code|access code|auth(?:entication)? code|passcode|pin(?: code)?|code|رمز (?:التحقق|التأكيد|الدخول|الأمان|السري)?|كود (?:التحقق|التأكيد|الدخول)?|الرقم السري|رمزك|الكود)[:\s]*?(?:is|:|هو)?[:\s]*?(\d[\d ]{2,10}\d)"""
    )
    private val otpBefore = Regex(
        """(?i)(\d{4,8})\s+(?:is your|هو)?\s*(?:otp|verification code|security code|login code|code|رمز التحقق|كود التحقق|الكود)"""
    )
    // Password values stated in text: "password: hunter2", "كلمة السر هي ...".
    private val password = Regex(
        """(?i)(password|passwd|كلمة السر|كلمة المرور|الباسورد)\s*(?:is|:|=|هي)?\s*(\S+)"""
    )

    // Any message that talks about a code or a password loses every 4-10 digit run,
    // wherever the digits sit ("123456 is your Google verification code", "G-482913").
    private val secretCue = Regex(
        """(?i)otp|code|passcode|password|passwd|\bpin\b|verif|one[- ]time|رمز|كود|تحقق|تفعيل|تأكيد|الرقم السري|كلمة السر|كلمة المرور|الباسورد"""
    )
    private val codeDigits = Regex("""(?<!\d)\d(?:[ -]?\d){3,9}(?!\d)""")

    private val financeHints = listOf(
        "bank", "wallet", "vodafone cash", "instapay", "fawry", "paymob", "aman", "masary",
        "qnb", "cib", "hsbc", "nbe", "banque", "orange cash", "etisalat cash", "we pay",
        "بنك", "محفظة", "فودافون كاش", "انستاباي", "فوري", "أورانج كاش", "اتصالات كاش",
    )

    private val authHints = listOf(
        "authenticator", "authy", "1password", "bitwarden", "lastpass", "keepass",
        "google authenticator", "microsoft authenticator", "password manager",
    )

    /** Banking/wallet/auth apps: excluded from collection entirely, by default. */
    fun isSensitive(packageName: String?, title: String?): Boolean {
        val hay = ((packageName ?: "") + " " + (title ?: "")).lowercase()
        return financeHints.any { it in hay } || authHints.any { it in hay }
    }

    /** True for banking/wallet apps or titles: store the bare minimum, no body details. */
    fun isFinance(packageName: String?, title: String?): Boolean {
        val hay = ((packageName ?: "") + " " + (title ?: "")).lowercase()
        return financeHints.any { it in hay }
    }

    fun scrub(text: String?): String? = scrub(text, hasCue(text))

    private fun hasCue(text: String?) = text != null && secretCue.containsMatchIn(text)

    private fun scrub(text: String?, secret: Boolean): String? {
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
        if (secret) out = codeDigits.replace(out, MARK)
        return out
    }

    /** Finance notifications keep app + scrubbed title only; the body never leaves the app. */
    fun scrubNotification(packageName: String?, title: String?, body: String?): Pair<String?, String?> {
        // The cue is often in the title and the code in the body.
        val secret = hasCue(title) || hasCue(body)
        return if (isFinance(packageName, title)) scrub(title, secret) to "[finance notification: details omitted]"
        else scrub(title, secret) to scrub(body, secret)
    }
}
