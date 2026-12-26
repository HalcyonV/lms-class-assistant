package com.example

import com.example.domain.LmsUrlPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LmsUrlPolicyTest {

    @Test
    fun `credential URL policy allows only exact HTTPS lms3 ui ac ir`() {
        assertTrue(LmsUrlPolicy.isOfficialLmsCredentialUrl("https://lms3.ui.ac.ir/login"))
        assertTrue(LmsUrlPolicy.isOfficialLmsCredentialUrl("https://lms3.ui.ac.ir/pages/calendar/"))

        assertFalse(LmsUrlPolicy.isOfficialLmsCredentialUrl("http://lms3.ui.ac.ir/login"))
        assertFalse(LmsUrlPolicy.isOfficialLmsCredentialUrl("https://evil.com/login"))
        assertFalse(LmsUrlPolicy.isOfficialLmsCredentialUrl("https://lms3.ui.ac.ir.evil.com/login"))
        assertFalse(LmsUrlPolicy.isOfficialLmsCredentialUrl("https://user@lms3.ui.ac.ir/login"))
        assertFalse(LmsUrlPolicy.isOfficialLmsCredentialUrl("javascript:alert(1)"))
    }

    @Test
    fun `session URL policy allows ui ac ir subdomains and optional configured host`() {
        assertTrue(LmsUrlPolicy.isAllowedSessionUrl("https://vc.ui.ac.ir/bbb/room1"))
        assertTrue(LmsUrlPolicy.isAllowedSessionUrl("https://lms3.ui.ac.ir/mod/bigbluebuttonbn/view.php?id=5"))
        assertTrue(LmsUrlPolicy.isAllowedSessionUrl("https://bbb.custom.ir/join", extraAllowedHost = "bbb.custom.ir"))

        assertFalse(LmsUrlPolicy.isAllowedSessionUrl("http://vc.ui.ac.ir/bbb/room1"))
        assertFalse(LmsUrlPolicy.isAllowedSessionUrl("https://other.example.org/bbb/room1"))
        assertFalse(LmsUrlPolicy.isAllowedSessionUrl("file:///etc/passwd"))
        assertNull(LmsUrlPolicy.resolveCalendarLink("javascript:void(0)"))
    }
}
