package dev.stalin.healthmcp.relay.tools

import android.content.Context
import dev.stalin.healthmcp.health.HealthConnectGateway
import java.time.LocalDate
import java.time.ZoneId

/** Builds a fresh [ToolEnv] per call so permission changes and timezone changes take effect immediately. */
class ToolEnvFactory(context: Context) {
    private val gateway = HealthConnectGateway(context.applicationContext)

    suspend fun create(): ToolEnv {
        val zone = ZoneId.systemDefault()
        val client = gateway.clientOrNull()
        return ToolEnv(
            availability = gateway.availability(),
            client = client,
            granted = client?.let { gateway.grantedPermissions(it) }.orEmpty(),
            timezone = zone,
            today = LocalDate.now(zone),
            backgroundReadAvailable = client?.let { gateway.backgroundReadAvailable(it) } ?: false,
            historyReadAvailable = client?.let { gateway.historyReadAvailable(it) } ?: false,
        )
    }
}
