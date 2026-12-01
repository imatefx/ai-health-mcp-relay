package com.imatefx.healthmcp.relay.tools

import com.imatefx.healthmcp.health.HealthConnectGateway.Availability
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ToolRegistryTest {
    private val registry = ToolRegistry()
    private val manifest = registry.manifest()

    private val expectedNames = setOf(
        "get_health_overview", "get_daily_summaries", "get_sleep_sessions", "get_exercise_sessions",
        "get_heart_rate", "get_vitals", "get_body_measurements", "get_nutrition", "get_raw_records",
    )

    @Test
    fun manifestHasAllToolsWithUniqueNames() {
        val names = manifest.map { it["name"]!!.jsonPrimitive.content }
        assertEquals(names.size, names.toSet().size)
        assertEquals(expectedNames, names.toSet())
    }

    @Test
    fun everyToolHasObjectSchemaAndReadOnlyAnnotations() {
        for (tool in manifest) {
            val name = tool["name"]!!.jsonPrimitive.content
            assertTrue(name, tool["title"]!!.jsonPrimitive.content.isNotBlank())
            assertTrue(name, tool["description"]!!.jsonPrimitive.content.length > 40)

            val schema = tool["inputSchema"]!!.jsonObject
            assertEquals(name, "object", schema["type"]!!.jsonPrimitive.content)
            val properties = schema["properties"]!!.jsonObject
            schema["required"]?.jsonArray?.forEach { req ->
                assertTrue("$name requires undeclared ${req.jsonPrimitive.content}", req.jsonPrimitive.content in properties)
            }
            properties.values.forEach { prop -> assertTrue(name, prop.jsonObject["type"] is JsonPrimitive) }

            val annotations = tool["annotations"]!!.jsonObject
            assertTrue(name, annotations["readOnlyHint"]!!.jsonPrimitive.boolean)
            assertFalse(name, annotations["openWorldHint"]!!.jsonPrimitive.boolean)
        }
    }

    @Test
    fun dateRangeToolsDeclareFromAndTo() {
        manifest.filter { it["name"]!!.jsonPrimitive.content != "get_health_overview" }.forEach { tool ->
            val props = tool["inputSchema"]!!.jsonObject["properties"]!!.jsonObject
            assertEquals("date", props["from"]!!.jsonObject["format"]!!.jsonPrimitive.content)
            assertEquals("date", props["to"]!!.jsonObject["format"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun rawRecordsRequiresTypeEnum() {
        val schema = manifest.single { it["name"]!!.jsonPrimitive.content == "get_raw_records" }["inputSchema"]!!.jsonObject
        assertEquals(listOf("type"), schema["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        val types = schema["properties"]!!.jsonObject["type"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue("steps" in types && "sleep" in types && "hydration" in types)
    }

    private fun env(availability: Availability = Availability.AVAILABLE) = ToolEnv(
        availability = availability,
        client = null,
        granted = emptySet(),
        timezone = ZoneId.of("Asia/Kolkata"),
        today = LocalDate.of(2026, 12, 1),
        backgroundReadAvailable = false,
        historyReadAvailable = false,
    )

    @Test
    fun unknownToolIsAnError() = runBlocking {
        val outcome = registry.call("nope", JsonObject(emptyMap())) { env() }
        assertTrue(outcome.isError)
        assertTrue(outcome.text.contains("Unknown tool"))
    }

    @Test
    fun invalidArgumentsAreAnErrorResult() = runBlocking {
        val outcome = registry.call("get_daily_summaries", JsonObject(mapOf("from" to JsonPrimitive("yesterday")))) { env() }
        assertTrue(outcome.isError)
        assertTrue(outcome.text, outcome.text.contains("YYYY-MM-DD"))
    }

    @Test
    fun missingHealthConnectIsAnErrorResult() = runBlocking {
        val outcome = registry.call("get_sleep_sessions", JsonObject(emptyMap())) { env(Availability.UNAVAILABLE) }
        assertTrue(outcome.isError)
        assertTrue(outcome.text, outcome.text.contains("Health Connect"))
    }
}
