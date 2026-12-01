package com.imatefx.healthmcp.ui

import com.imatefx.healthmcp.data.Settings
import com.imatefx.healthmcp.health.HealthPermissions
import com.imatefx.healthmcp.health.HealthType

/** Which top section the main screen leads with. */
enum class HomeMode {
    /** Paired with an account on a hosted relay: one connection card with Unpair. */
    PAIRED,

    /** The hosted relay removed this phone: tell the user and offer to pair again. */
    REVOKED,

    /** Not paired, but a relay URL and token were typed in by hand (open-source relay). */
    SELF_HOSTED,

    /** Nothing set up yet: pairing is the main call to action. */
    NOT_SET_UP;

    companion object {
        fun of(settings: Settings): HomeMode = when {
            settings.paired -> PAIRED
            settings.revoked -> REVOKED
            settings.isConfigured -> SELF_HOSTED
            else -> NOT_SET_UP
        }
    }
}

/** State of an optional extra permission (background or history read). */
enum class Access { GRANTED, MISSING, UNSUPPORTED }

/** Compact view of the Health Connect grants for the permissions card. */
data class PermissionSummary(
    val types: List<TypeGrant>,
    val background: Access,
    val history: Access,
) {
    data class TypeGrant(val type: HealthType, val granted: Boolean)

    val grantedTypes: Int get() = types.count { it.granted }
    val totalTypes: Int get() = types.size
    val allTypesGranted: Boolean get() = grantedTypes == totalTypes
    val everythingGranted: Boolean get() = allTypesGranted && background != Access.MISSING && history != Access.MISSING

    companion object {
        fun of(health: HealthState): PermissionSummary {
            fun access(permission: String, available: Boolean) = when {
                !available -> Access.UNSUPPORTED
                permission in health.granted -> Access.GRANTED
                else -> Access.MISSING
            }
            return PermissionSummary(
                types = HealthType.entries.map { TypeGrant(it, it.readPermission in health.granted) },
                background = access(HealthPermissions.BACKGROUND, health.backgroundReadAvailable),
                history = access(HealthPermissions.HISTORY, health.historyReadAvailable),
            )
        }
    }
}

/** Short, human name for a record type, for chips. */
fun HealthType.displayName(): String = when (this) {
    HealthType.STEPS -> "Steps"
    HealthType.DISTANCE -> "Distance"
    HealthType.ACTIVE_CALORIES -> "Active calories"
    HealthType.TOTAL_CALORIES -> "Total calories"
    HealthType.EXERCISE -> "Exercise"
    HealthType.SLEEP -> "Sleep"
    HealthType.HEART_RATE -> "Heart rate"
    HealthType.RESTING_HEART_RATE -> "Resting heart rate"
    HealthType.HRV_RMSSD -> "HRV"
    HealthType.OXYGEN_SATURATION -> "Blood oxygen"
    HealthType.BLOOD_PRESSURE -> "Blood pressure"
    HealthType.WEIGHT -> "Weight"
    HealthType.BODY_FAT -> "Body fat"
    HealthType.HEIGHT -> "Height"
    HealthType.NUTRITION -> "Nutrition"
    HealthType.HYDRATION -> "Hydration"
}
