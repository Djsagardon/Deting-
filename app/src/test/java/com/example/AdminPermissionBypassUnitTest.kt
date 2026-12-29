package com.example

import com.example.data.repository.BondlyRepository
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying the trusted Firestore role-based Admin Permission Bypass helpers
 * across active, inactive, blocked, self, regular-user, and allowlist scenarios (A-I).
 */
class AdminPermissionBypassUnitTest {

    @Test
    fun isAccountActive_acceptsOnlyActiveOrLegacyEmptyStatus() {
        assertTrue(BondlyRepository.isAccountActive("active"))
        assertTrue(BondlyRepository.isAccountActive("ACTIVE"))
        assertTrue(BondlyRepository.isAccountActive("  active  "))
        assertTrue(BondlyRepository.isAccountActive(null))
        assertTrue(BondlyRepository.isAccountActive(""))
        assertTrue(BondlyRepository.isAccountActive("   "))

        assertFalse(BondlyRepository.isAccountActive("suspended"))
        assertFalse(BondlyRepository.isAccountActive("banned"))
        assertFalse(BondlyRepository.isAccountActive("deleted"))
        assertFalse(BondlyRepository.isAccountActive("disabled"))
    }

    @Test
    fun scenariosG_and_H_trustedAdminUserRole_requiresExactAdminRoleAndActiveAccount() {
        // Scenario H: verified active Firestore role == "admin"
        assertTrue(BondlyRepository.isTrustedAdminUserRole(role = "admin", accountStatus = "active"))
        assertTrue(BondlyRepository.isTrustedAdminUserRole(role = "admin", accountStatus = null))
        assertTrue(BondlyRepository.isTrustedAdminUserRole(role = " admin ", accountStatus = ""))

        // Scenario G: regular users and non-exact role values are denied
        assertFalse(BondlyRepository.isTrustedAdminUserRole(role = "user", accountStatus = "active"))
        assertFalse(BondlyRepository.isTrustedAdminUserRole(role = null, accountStatus = "active"))
        assertFalse(BondlyRepository.isTrustedAdminUserRole(role = "", accountStatus = "active"))
        assertFalse(BondlyRepository.isTrustedAdminUserRole(role = "ADMIN", accountStatus = "active"))
        assertFalse(BondlyRepository.isTrustedAdminUserRole(role = "moderator", accountStatus = "active"))

        // Suspended, banned, or deleted admins lose admin privileges immediately
        assertFalse(BondlyRepository.isTrustedAdminUserRole(role = "admin", accountStatus = "suspended"))
        assertFalse(BondlyRepository.isTrustedAdminUserRole(role = "admin", accountStatus = "banned"))
        assertFalse(BondlyRepository.isTrustedAdminUserRole(role = "admin", accountStatus = "deleted"))
    }

    @Test
    fun trustedAdminAllowlistEntry_preservesValidActiveEntriesAndRejectsRevokedOrUnknown() {
        assertTrue(BondlyRepository.isTrustedAdminAllowlistEntry(active = true, role = "super_admin"))
        assertTrue(BondlyRepository.isTrustedAdminAllowlistEntry(active = true, role = "admin"))
        assertTrue(BondlyRepository.isTrustedAdminAllowlistEntry(active = true, role = "moderator"))
        assertTrue(BondlyRepository.isTrustedAdminAllowlistEntry(active = true, role = "finance_admin"))
        assertTrue(BondlyRepository.isTrustedAdminAllowlistEntry(active = true, role = "analyst"))
        assertTrue(BondlyRepository.isTrustedAdminAllowlistEntry(active = true, role = null))
        assertTrue(BondlyRepository.isTrustedAdminAllowlistEntry(active = null, role = ""))

        assertFalse(BondlyRepository.isTrustedAdminAllowlistEntry(active = false, role = "super_admin"))
        assertFalse(BondlyRepository.isTrustedAdminAllowlistEntry(active = false, role = "admin"))
        assertFalse(BondlyRepository.isTrustedAdminAllowlistEntry(active = true, role = "unknown_role"))
    }

    @Test
    fun scenariosA_B_C_verifiedActiveAdminCanInitiateDirectContactToValidActiveUser() {
        assertTrue(
            BondlyRepository.canAdminInitiateDirectContact(
                isVerifiedAdmin = true,
                senderActive = true,
                targetActive = true,
                isBlocked = false,
                isSelf = false
            )
        )
    }

    @Test
    fun scenariosD_E_F_I_regularUserAndUnsafeTargetsAreDeniedDirectContactBypass() {
        // Scenarios D, E, F: regular user cannot bypass mutual match
        assertFalse(
            BondlyRepository.canAdminInitiateDirectContact(
                isVerifiedAdmin = false,
                senderActive = true,
                targetActive = true,
                isBlocked = false,
                isSelf = false
            )
        )
        // Suspended or banned admin cannot initiate bypass
        assertFalse(
            BondlyRepository.canAdminInitiateDirectContact(
                isVerifiedAdmin = true,
                senderActive = false,
                targetActive = true,
                isBlocked = false,
                isSelf = false
            )
        )
        // Admin cannot bypass to contact suspended/banned/inactive target
        assertFalse(
            BondlyRepository.canAdminInitiateDirectContact(
                isVerifiedAdmin = true,
                senderActive = true,
                targetActive = false,
                isBlocked = false,
                isSelf = false
            )
        )
        // Admin cannot override block restrictions
        assertFalse(
            BondlyRepository.canAdminInitiateDirectContact(
                isVerifiedAdmin = true,
                senderActive = true,
                targetActive = true,
                isBlocked = true,
                isSelf = false
            )
        )
        // Admin cannot open direct channel with self
        assertFalse(
            BondlyRepository.canAdminInitiateDirectContact(
                isVerifiedAdmin = true,
                senderActive = true,
                targetActive = true,
                isBlocked = false,
                isSelf = true
            )
        )
    }
}
