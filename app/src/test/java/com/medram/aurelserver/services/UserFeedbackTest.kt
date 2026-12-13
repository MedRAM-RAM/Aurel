package com.medram.aurelserver.services

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserFeedbackTest {
    @Test fun validatesTrimmedReportLength() {
        assertFalse(UserFeedback.validBody("          "))
        assertFalse(UserFeedback.validBody("123456789"))
        assertTrue(UserFeedback.validBody("  1234567890  "))
        assertTrue(UserFeedback.validBody("ا".repeat(4000)))
        assertFalse(UserFeedback.validBody("ا".repeat(4001)))
    }
}
