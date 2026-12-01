package com.imatefx.healthmcp.health

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures

/** Thin wrapper over Health Connect availability, features and permissions. */
class HealthConnectGateway(private val context: Context) {

    enum class Availability { AVAILABLE, NOT_INSTALLED_OR_UPDATE_REQUIRED, UNAVAILABLE }

    fun availability(): Availability =
        when (HealthConnectClient.getSdkStatus(context, PROVIDER_PACKAGE)) {
            HealthConnectClient.SDK_AVAILABLE -> Availability.AVAILABLE
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ->
                Availability.NOT_INSTALLED_OR_UPDATE_REQUIRED
            else -> Availability.UNAVAILABLE
        }

    /** Null when Health Connect is not available on this device. */
    fun clientOrNull(): HealthConnectClient? =
        if (availability() == Availability.AVAILABLE) HealthConnectClient.getOrCreate(context) else null

    fun isFeatureAvailable(client: HealthConnectClient, feature: Int): Boolean =
        client.features.getFeatureStatus(feature) == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE

    fun backgroundReadAvailable(client: HealthConnectClient): Boolean =
        isFeatureAvailable(client, HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND)

    fun historyReadAvailable(client: HealthConnectClient): Boolean =
        isFeatureAvailable(client, HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY)

    /** All permissions this app should request on this device (feature-gated extras included only if supported). */
    fun requestablePermissions(client: HealthConnectClient): Set<String> = buildSet {
        addAll(HealthPermissions.dataPermissions)
        if (backgroundReadAvailable(client)) add(HealthPermissions.BACKGROUND)
        if (historyReadAvailable(client)) add(HealthPermissions.HISTORY)
    }

    suspend fun grantedPermissions(client: HealthConnectClient): Set<String> =
        client.permissionController.getGrantedPermissions()

    /** Play Store intent to install or update the Health Connect provider. */
    fun installOrUpdateIntent(): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            setPackage("com.android.vending")
            data = "market://details?id=$PROVIDER_PACKAGE&url=healthconnect%3A%2F%2Fonboarding".toUri()
            putExtra("overlay", true)
            putExtra("callerId", context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    companion object {
        const val PROVIDER_PACKAGE = "com.google.android.apps.healthdata"
    }
}
