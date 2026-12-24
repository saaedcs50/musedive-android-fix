// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RedactorTest {
    @Test fun otpCodesAreRemoved() {
        assertEquals("Your OTP is [redacted]", Redactor.scrub("Your OTP is 482913"))
        assertEquals("رمز التحقق: [redacted]", Redactor.scrub("رمز التحقق: 731204"))
        assertEquals("[redacted] is your verification code", Redactor.scrub("991122 is your verification code"))
        assertEquals("كود التحقق هو [redacted] لا تشاركه", Redactor.scrub("كود التحقق هو 4455 لا تشاركه"))
    }

    @Test fun codesAreRemovedWhereverTheySit() {
        listOf(
            "123456 is your Google verification code", "G-482913 is your Google verification code.",
            "Your WhatsApp code: 123-456", "Your verification code for Amazon is 482913",
            "كود التفعيل 482913", "رمز التحقق الخاص بك هو 482913", "Use 482913 to verify your account",
        ).forEach { assertFalse(it, Redactor.scrub(it)!!.contains(Regex("""\d{3}"""))) }
        val (_, body) = Redactor.scrubNotification("com.x", "Verification", "482913")
        assertEquals("[redacted]", body)
    }

    @Test fun loginCodesAndPinsAreRemoved() {
        assertEquals("Your login code is [redacted]", Redactor.scrub("Your login code is 123456"))
        assertEquals("PIN: [redacted]", Redactor.scrub("PIN: 4829"))
        assertEquals("Code [redacted]", Redactor.scrub("Code 123456"))
        assertEquals("الرقم السري [redacted]", Redactor.scrub("الرقم السري 4829"))
        assertEquals("iban [redacted] ok", Redactor.scrub("iban eg380019000500000000263180002 ok"))
    }

    @Test fun sensitiveAppsAreExcluded() {
        assertTrue(Redactor.isSensitive("com.qnb.mobile", null))
        assertTrue(Redactor.isSensitive("com.google.android.apps.authenticator2", "Authenticator"))
        assertFalse(Redactor.isSensitive("com.whatsapp", "أحمد"))
    }

    @Test fun passwordsAreRemoved() {
        assertEquals("password: [redacted]", Redactor.scrub("password: hunter2"))
        assertEquals("كلمة السر هي [redacted]", Redactor.scrub("كلمة السر هي abc123"))
    }

    @Test fun cardAndAccountNumbersAreRemoved() {
        assertEquals("card [redacted] charged", Redactor.scrub("card 4242 4242 4242 4242 charged"))
        assertEquals("acct [redacted]", Redactor.scrub("acct 1234567890123456"))
        assertEquals("iban [redacted] ok", Redactor.scrub("iban EG380019000500000000263180002 ok"))
    }

    @Test fun ordinaryTextSurvives() {
        val msg = "هقابلك الساعة 5 عند المحطة، هات 200 جنيه"
        assertEquals(msg, Redactor.scrub(msg))
        assertEquals("meeting moved to 2026-12-25", Redactor.scrub("meeting moved to 2026-12-25"))
        assertEquals(null, Redactor.scrub(null))
    }

    @Test fun financeNotificationsKeepMinimum() {
        val (title, body) = Redactor.scrubNotification(
            "com.vodafone.cash", "Vodafone Cash", "Received 500 EGP, balance 1234, acct 987654321098",
        )
        assertEquals("Vodafone Cash", title)
        assertEquals("[finance notification: details omitted]", body)
        val (t2, b2) = Redactor.scrubNotification("com.whatsapp", "أحمد", "تمام، أشوفك بكرة")
        assertEquals("أحمد", t2)
        assertEquals("تمام، أشوفك بكرة", b2)
    }
}

class ContextLogicTest {
    private fun event(ts: Long, body: String = "hi") =
        ContextEvent(ts = ts, type = "notification", pkg = "com.whatsapp", title = "أحمد", body = body)

    @Test fun dedupCollapsesSameMinuteOnly() {
        val a = event(1_700_000_045_000)
        val b = event(1_700_000_090_000)
        val c = event(1_700_000_105_000)
        assertEquals(a.dedupKey, b.dedupKey)
        assertFalse(a.dedupKey == c.dedupKey)
        assertFalse(a.dedupKey == event(1_700_000_045_000, body = "different").dedupKey)
    }

    @Test fun retentionIsSevenDays() {
        val now = 1_700_000_000_000
        assertFalse(ContextLogic.isExpired(now - ContextLogic.RETENTION_MS + 1, now))
        assertTrue(ContextLogic.isExpired(now - ContextLogic.RETENTION_MS - 1, now))
    }

    @Test fun batchIsOldestFirstAndCapped() {
        val pending = (1..250).map { event(it * 60_000L, body = "m$it") }.reversed()
        val batch = ContextLogic.selectBatch(pending)
        assertEquals(200, batch.size)
        assertEquals(60_000L, batch.first().ts)
        assertEquals(200 * 60_000L, batch.last().ts)
    }

    @Test fun uploadDueHourly() {
        val now = 1_700_000_000_000
        assertTrue(ContextLogic.uploadDue(0, now))
        assertFalse(ContextLogic.uploadDue(now - 30 * 60_000, now))
        assertTrue(ContextLogic.uploadDue(now - 61 * 60_000, now))
    }

    @Test fun foregroundThrottling() {
        val t0 = 1_700_000_000_000
        // Same screen again within a minute: skip.
        assertFalse(ContextLogic.shouldRecordForeground("a.app", "Home", t0, "a.app", "Home", t0 + 30_000))
        // Same app, new screen after the burst gap: record.
        assertTrue(ContextLogic.shouldRecordForeground("a.app", "Home", t0, "a.app", "Chat", t0 + 30_000))
        // Different app immediately: record (real switch).
        assertTrue(ContextLogic.shouldRecordForeground("a.app", "Home", t0, "b.app", "Home", t0 + 1_000))
        // Same screen after a minute: record again.
        assertTrue(ContextLogic.shouldRecordForeground("a.app", "Home", t0, "a.app", "Home", t0 + 61_000))
    }
}
