package com.imatefx.healthmcp.relay.tools

import com.imatefx.healthmcp.health.HealthConnectGateway.Availability
import com.imatefx.healthmcp.health.HealthType
import com.imatefx.healthmcp.health.RecordMapper
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.Instant

class OverviewTool : HealthTool {
    override val name = "get_health_overview"
    override val title = "Health data overview"
    override val description =
        "Start here. Returns the phone's local date, IANA timezone and UTC offset, whether Health Connect is " +
            "available, which data types the app may read (granted vs missing), and whether background and " +
            "history reads are available/granted. Without the history permission Health Connect only allows " +
            "reading data from up to 30 days before the app's first permission grant. All other tools use local " +
            "YYYY-MM-DD dates in this timezone."
    override val inputSchema: JsonObject = Schemas.obj { }

    override suspend fun invoke(args: JsonObject, env: ToolEnv): JsonElement = buildJsonObject {
        put("today", env.today.toString())
        put("timezone", env.timezone.id)
        put("utcOffset", RecordMapper.offset(env.timezone.rules.getOffset(Instant.now())))
        put("healthConnect", when (env.availability) {
            Availability.AVAILABLE -> "available"
            Availability.NOT_INSTALLED_OR_UPDATE_REQUIRED -> "not_installed_or_update_required"
            Availability.UNAVAILABLE -> "unavailable"
        })
        putJsonArray("granted") { HealthType.entries.filter { env.has(it) }.forEach { add(it.wireName) } }
        putJsonArray("missing") { HealthType.entries.filterNot { env.has(it) }.forEach { add(it.wireName) } }
        putJsonObject("backgroundRead") {
            put("available", env.backgroundReadAvailable)
            put("granted", env.backgroundReadGranted)
        }
        putJsonObject("historyRead") {
            put("available", env.historyReadAvailable)
            put("granted", env.historyReadGranted)
        }
        put(
            "notes",
            "Totals from get_daily_summaries and other aggregate fields are de-duplicated across apps by Health " +
                "Connect app priority. " + if (env.historyReadGranted) {
                "History permission granted: older data is readable."
            } else {
                "History permission not granted: data older than 30 days before the first grant cannot be read."
            }
        )
    }
}
