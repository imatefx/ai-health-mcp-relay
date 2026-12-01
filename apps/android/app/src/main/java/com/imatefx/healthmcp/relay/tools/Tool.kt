package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.HealthConnectClient
import com.imatefx.healthmcp.health.HealthConnectGateway.Availability
import com.imatefx.healthmcp.health.HealthPermissions
import com.imatefx.healthmcp.health.HealthType
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate
import java.time.ZoneId

/** A tool-level failure: reported to Claude as `isError: true` with [message]. */
class ToolError(message: String) : Exception(message)

/** One MCP tool executed on the phone. Implementations are stateless; per-call state lives in [ToolEnv]. */
interface HealthTool {
    val name: String
    val title: String
    val description: String
    /** JSON Schema of the arguments; always `{"type":"object",...}`. */
    val inputSchema: JsonObject

    suspend fun invoke(args: JsonObject, env: ToolEnv): JsonElement
}

/**
 * Everything a tool needs for one call, captured at call time (permissions can change between calls).
 * [client] is null when Health Connect is unavailable; tools other than the overview call [requireClient].
 */
class ToolEnv(
    val availability: Availability,
    private val client: HealthConnectClient?,
    val granted: Set<String>,
    val timezone: ZoneId,
    val today: LocalDate,
    val backgroundReadAvailable: Boolean,
    val historyReadAvailable: Boolean,
) {
    fun requireClient(): HealthConnectClient = client ?: throw ToolError(
        when (availability) {
            Availability.NOT_INSTALLED_OR_UPDATE_REQUIRED ->
                "Health Connect is not installed or needs an update on the phone"
            else -> "Health Connect is not available on the phone"
        }
    )

    fun has(type: HealthType): Boolean = type.readPermission in granted

    fun require(type: HealthType) {
        if (!has(type)) throw ToolError("Permission for ${type.wireName} data not granted on the phone")
    }

    val backgroundReadGranted: Boolean get() = HealthPermissions.BACKGROUND in granted
    val historyReadGranted: Boolean get() = HealthPermissions.HISTORY in granted
}
