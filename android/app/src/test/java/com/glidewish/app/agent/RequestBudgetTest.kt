package com.glidewish.app.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestBudgetTest {
    @Test fun oneLimitConfirmationExtendsTheBudgetForTheSameRequest() {
        val tracker = RequestTracker(maxActions = 2)
        assertFalse(tracker.overActionLimit())
        assertFalse(tracker.overActionLimit())
        assertTrue(tracker.overActionLimit())
        tracker.extendAfterLimitConfirmation()
        assertFalse(tracker.overActionLimit())
        assertFalse(tracker.overActionLimit())
        assertTrue(tracker.overActionLimit())
    }

    @Test fun interruptedRequestCannotExtendItsBudget() {
        val tracker = RequestTracker(maxActions = 1)
        assertFalse(tracker.overActionLimit())
        assertTrue(tracker.overActionLimit())
        tracker.interrupt()
        tracker.extendAfterLimitConfirmation()
        assertTrue(tracker.overActionLimit())
    }
}
