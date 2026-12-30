package com.example

import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import com.example.util.PushDiagnosticHelper
import com.example.util.TokenRegistrationStatus
import com.google.android.gms.common.ConnectionResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PushDiagnosticHelperTest {

    @Test
    fun computeTokenFingerprint_matchesNodeDispatcherSha256Vector() {
        val fp = PushDiagnosticHelper.computeTokenFingerprint("  mini-match-test-token  ")
        assertEquals("68674b3d90cc", fp)
        assertEquals(12, fp.length)
        assertEquals("", PushDiagnosticHelper.computeTokenFingerprint(""))
        assertEquals("", PushDiagnosticHelper.computeTokenFingerprint(null))
    }

    @Test
    fun evaluateRegistrationStatus_classifiesAllStatesUsingFingerprintsOnly() {
        assertEquals(
            TokenRegistrationStatus.UNAVAILABLE,
            PushDiagnosticHelper.evaluateRegistrationStatus("", "abc123def456", setOf("abc123def456"))
        )
        assertEquals(
            TokenRegistrationStatus.MATCHES_SERVER,
            PushDiagnosticHelper.evaluateRegistrationStatus("68674b3d90cc", "000000000000", setOf("68674b3d90cc"))
        )
        assertEquals(
            TokenRegistrationStatus.MISMATCH,
            PushDiagnosticHelper.evaluateRegistrationStatus("68674b3d90cc", "111111111111", setOf("222222222222"))
        )
        assertEquals(
            TokenRegistrationStatus.LOCAL_ONLY_SYNCED,
            PushDiagnosticHelper.evaluateRegistrationStatus("68674b3d90cc", "68674b3d90cc", emptySet())
        )
        assertEquals(
            TokenRegistrationStatus.NOT_REGISTERED,
            PushDiagnosticHelper.evaluateRegistrationStatus("68674b3d90cc", "", emptySet())
        )
    }

    @Test
    fun formatPlayServicesStatus_mapsCommonResultCodes() {
        assertEquals("Available", PushDiagnosticHelper.formatPlayServicesStatus(ConnectionResult.SUCCESS))
        assertEquals(
            "Update required",
            PushDiagnosticHelper.formatPlayServicesStatus(ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED)
        )
        assertEquals("Disabled", PushDiagnosticHelper.formatPlayServicesStatus(ConnectionResult.SERVICE_DISABLED))
        assertEquals("Missing", PushDiagnosticHelper.formatPlayServicesStatus(ConnectionResult.SERVICE_MISSING))
        assertEquals("Unavailable (code 99)", PushDiagnosticHelper.formatPlayServicesStatus(99))
    }

    @Test
    fun classifyChannelImportance_reportsHealthyAndBlockedStates() {
        val (appOffOk, appOffLabel) = PushDiagnosticHelper.classifyChannelImportance(
            importance = NotificationManager.IMPORTANCE_HIGH,
            exists = true,
            appNotificationsEnabled = false
        )
        assertFalse(appOffOk)
        assertEquals("App notifications off", appOffLabel)

        val (missingOk, missingLabel) = PushDiagnosticHelper.classifyChannelImportance(
            importance = NotificationManager.IMPORTANCE_HIGH,
            exists = false,
            appNotificationsEnabled = true
        )
        assertFalse(missingOk)
        assertEquals("Not created", missingLabel)

        val (blockedOk, blockedLabel) = PushDiagnosticHelper.classifyChannelImportance(
            importance = NotificationManager.IMPORTANCE_NONE,
            exists = true,
            appNotificationsEnabled = true
        )
        assertFalse(blockedOk)
        assertEquals("Blocked", blockedLabel)

        val (lowOk, lowLabel) = PushDiagnosticHelper.classifyChannelImportance(
            importance = NotificationManager.IMPORTANCE_LOW,
            exists = true,
            appNotificationsEnabled = true
        )
        assertFalse(lowOk)
        assertEquals("Low / silent", lowLabel)

        val (defaultOk, defaultLabel) = PushDiagnosticHelper.classifyChannelImportance(
            importance = NotificationManager.IMPORTANCE_DEFAULT,
            exists = true,
            appNotificationsEnabled = true
        )
        assertTrue(defaultOk)
        assertEquals("Default", defaultLabel)

        val (highOk, highLabel) = PushDiagnosticHelper.classifyChannelImportance(
            importance = NotificationManager.IMPORTANCE_HIGH,
            exists = true,
            appNotificationsEnabled = true
        )
        assertTrue(highOk)
        assertEquals("High", highLabel)
    }

    @Test
    fun formatStandbyBucket_mapsAndroidBuckets() {
        assertEquals("Exempted", PushDiagnosticHelper.formatStandbyBucket(5))
        assertEquals("Active", PushDiagnosticHelper.formatStandbyBucket(UsageStatsManager.STANDBY_BUCKET_ACTIVE))
        assertEquals("Working set", PushDiagnosticHelper.formatStandbyBucket(UsageStatsManager.STANDBY_BUCKET_WORKING_SET))
        assertEquals("Frequent", PushDiagnosticHelper.formatStandbyBucket(UsageStatsManager.STANDBY_BUCKET_FREQUENT))
        assertEquals("Rare", PushDiagnosticHelper.formatStandbyBucket(UsageStatsManager.STANDBY_BUCKET_RARE))
        assertEquals("Restricted", PushDiagnosticHelper.formatStandbyBucket(UsageStatsManager.STANDBY_BUCKET_RESTRICTED))
        assertEquals("Unknown", PushDiagnosticHelper.formatStandbyBucket(999))
    }

    @Test
    fun formatTimestamp_handlesEmptyAndValidTimestamps() {
        assertEquals("Not recorded yet", PushDiagnosticHelper.formatTimestamp(0L))
        assertEquals("Not recorded yet", PushDiagnosticHelper.formatTimestamp(-5L))
        val formatted = PushDiagnosticHelper.formatTimestamp(1_767_117_341_000L)
        assertTrue(formatted.matches(Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}""")))
    }
}
