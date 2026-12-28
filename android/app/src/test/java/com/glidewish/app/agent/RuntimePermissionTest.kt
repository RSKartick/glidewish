package com.glidewish.app.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimePermissionTest {
    private val camera = "Allow Sketch Pad to take pictures and record video?"
    private val options = setOf(PermissionChoice.ONCE, PermissionChoice.WHILE_USING, PermissionChoice.DENY)

    @Test fun honorsTheVisibleChoiceAndDuration() {
        assertEquals(PermissionChoice.ONCE, RuntimePermission.authorize("Tap Only this time", camera, options))
        assertEquals(PermissionChoice.ONCE, RuntimePermission.authorize("Allow the camera permission", camera, options))
        assertEquals(PermissionChoice.WHILE_USING, RuntimePermission.authorize("Allow camera while using the app", camera, options))
        assertEquals(PermissionChoice.DENY, RuntimePermission.authorize("Don't allow", camera, options))
        assertEquals(PermissionChoice.DENY, RuntimePermission.authorize("Deny the camera", camera, options))
        assertEquals(PermissionChoice.DENY, RuntimePermission.authorize("Please don't grant camera access", camera, options))
        assertEquals(PermissionChoice.ALLOW, RuntimePermission.authorize("Allow the notification permission",
            "Allow Calendar to send you notifications?", setOf(PermissionChoice.ALLOW, PermissionChoice.DENY)))
    }

    @Test fun refusesUnrelatedImplicitOrBroaderAuthorization() {
        assertNull(RuntimePermission.authorize("Open Camera", camera, options))
        assertNull(RuntimePermission.authorize("Go ahead", camera, options))
        assertNull(RuntimePermission.authorize("Allow microphone", camera, options))
        assertNull(RuntimePermission.authorize("Allow camera and contacts", camera, options))
        assertNull(RuntimePermission.authorize("Allow camera", camera, options - PermissionChoice.ONCE))
        assertNull(RuntimePermission.authorize("Only this time", camera, options - PermissionChoice.ONCE))
        assertNull(RuntimePermission.authorize("Allow camera", "Allow Camera Tools to access location?", options))
    }

    @Test fun unspecifiedGrantReviewsTheOneTimeChoiceWhenAvailable() {
        assertTrue(RuntimePermission.reviewOption(PermissionChoice.ONCE, options))
        assertTrue(RuntimePermission.reviewOption(PermissionChoice.DENY, options))
        assertFalse(RuntimePermission.reviewOption(PermissionChoice.WHILE_USING, options))
        assertTrue(RuntimePermission.reviewOption(PermissionChoice.WHILE_USING, options - PermissionChoice.ONCE))
        assertFalse(RuntimePermission.reviewOption(PermissionChoice.ALLOW, options))
    }

    @Test fun googleControllerCanUseAospResourceIds() {
        val owner = "com.google.android.permissioncontroller"
        val id = PermissionChoice.DENY.id
        assertTrue(RuntimePermission.matchesResource(owner, "com.android.permissioncontroller:id/$id", id))
        assertTrue(RuntimePermission.matchesResource(owner, "$owner:id/$id", id))
        assertFalse(RuntimePermission.matchesResource("demo.app", "com.android.permissioncontroller:id/$id", id))
        assertFalse(RuntimePermission.matchesResource(owner, "com.android.packageinstaller:id/$id", id))
        assertFalse(RuntimePermission.matchesResource(owner, "$owner:id/permission_allow_button", id))
    }

    @Test fun oneTimeCameraAccessIsDistinctFromOneTimeCredentials() {
        assertFalse(PrivacyRules.screenSensitive("One-time camera permission"))
        assertFalse(PrivacyRules.screenSensitive("Only this time"))
        assertTrue(PrivacyRules.screenSensitive("Enter your one-time password"))
        assertTrue(PrivacyRules.screenSensitive("One-time passcode"))
    }
}
