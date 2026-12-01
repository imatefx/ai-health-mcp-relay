package com.imatefx.healthmcp.ui

import com.imatefx.healthmcp.data.Settings
import com.imatefx.healthmcp.health.HealthConnectGateway.Availability
import com.imatefx.healthmcp.health.HealthPermissions
import com.imatefx.healthmcp.health.HealthType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeModelTest {
    private fun settings(url: String = "", token: String = "", paired: Boolean = false, revoked: Boolean = false) =
        Settings(relayUrl = url, deviceToken = token, keepConnected = false, paired = paired, revoked = revoked)

    @Test
    fun pairedPhoneLeadsWithItsConnection() {
        assertEquals(HomeMode.PAIRED, HomeMode.of(settings("https://health.example.com", "t", paired = true)))
    }

    @Test
    fun revokedPhoneIsToldToPairAgain() {
        // markRevoked() clears the token and the paired flag but keeps the URL.
        assertEquals(HomeMode.REVOKED, HomeMode.of(settings("https://health.example.com", "", revoked = true)))
    }

    @Test
    fun handTypedCredentialsAreSelfHosted() {
        assertEquals(HomeMode.SELF_HOSTED, HomeMode.of(settings("https://relay.example.com", "token")))
    }

    @Test
    fun nothingSavedMeansNotSetUp() {
        assertEquals(HomeMode.NOT_SET_UP, HomeMode.of(settings()))
        // A URL alone (no token) is not a working setup either.
        assertEquals(HomeMode.NOT_SET_UP, HomeMode.of(settings("https://relay.example.com")))
    }

    @Test
    fun permissionSummaryCountsDataTypesAndExtras() {
        val allData = HealthPermissions.dataPermissions
        val full = PermissionSummary.of(
            HealthState(
                availability = Availability.AVAILABLE,
                requestable = allData + HealthPermissions.BACKGROUND + HealthPermissions.HISTORY,
                granted = allData + HealthPermissions.BACKGROUND + HealthPermissions.HISTORY,
                backgroundReadAvailable = true,
                historyReadAvailable = true,
            ),
        )
        assertEquals(HealthType.entries.size, full.totalTypes)
        assertEquals(full.totalTypes, full.grantedTypes)
        assertTrue(full.everythingGranted)
        assertEquals(Access.GRANTED, full.background)

        val partial = PermissionSummary.of(
            HealthState(
                availability = Availability.AVAILABLE,
                requestable = allData + HealthPermissions.BACKGROUND,
                granted = allData - HealthType.SLEEP.readPermission,
                backgroundReadAvailable = true,
                historyReadAvailable = false,
            ),
        )
        assertEquals(full.totalTypes - 1, partial.grantedTypes)
        assertFalse(partial.allTypesGranted)
        assertFalse(partial.types.single { it.type == HealthType.SLEEP }.granted)
        assertEquals(Access.MISSING, partial.background)
        assertEquals(Access.UNSUPPORTED, partial.history)
        assertFalse(partial.everythingGranted)
    }

    @Test
    fun unsupportedExtrasDoNotCountAsMissing() {
        val s = PermissionSummary.of(
            HealthState(
                availability = Availability.AVAILABLE,
                requestable = HealthPermissions.dataPermissions,
                granted = HealthPermissions.dataPermissions,
            ),
        )
        assertTrue(s.everythingGranted)
    }

    @Test
    fun everyTypeHasAHumanName() {
        HealthType.entries.forEach { assertTrue(it.displayName().isNotBlank() && !it.displayName().contains('_')) }
    }
}
