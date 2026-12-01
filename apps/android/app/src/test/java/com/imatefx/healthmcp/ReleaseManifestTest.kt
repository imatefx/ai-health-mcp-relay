package com.imatefx.healthmcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Static checks on the `src/main` manifest and XML resources, which are all a release build gets (debug-only
 * permissions and cleartext live in `src/debug`). Guards the Play and Health Connect requirements: no backup or
 * device transfer of the DataStore that holds the device token, no write permissions, no Play-restricted battery
 * exemption permission, HTTPS-only networking, and the permissions rationale entry points.
 */
class ReleaseManifestTest {
    private val androidNs = "http://schemas.android.com/apk/res/android"

    private fun parse(path: String): Element {
        val file = File(path)
        assertTrue("missing $path (unit tests run from the app module)", file.isFile)
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return factory.newDocumentBuilder().parse(file).documentElement
    }

    private fun Element.children(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun Element.android(name: String): String? = getAttributeNodeNS(androidNs, name)?.value

    private val manifest by lazy { parse("src/main/AndroidManifest.xml") }
    private val application by lazy { manifest.children("application").single() }

    @Test
    fun `backup is off and data extraction rules are set`() {
        assertEquals("false", application.android("allowBackup"))
        assertEquals("@xml/data_extraction_rules", application.android("dataExtractionRules"))
        assertEquals("@xml/backup_rules", application.android("fullBackupContent"))
    }

    @Test
    fun `legacy full backup rules exclude every app-private domain`() {
        val rules = parse("src/main/res/xml/backup_rules.xml")
        assertTrue(rules.children("include").isEmpty())
        val excluded = rules.children("exclude").filter { it.getAttribute("path") == "." }.map { it.getAttribute("domain") }
        assertTrue("excludes $excluded", excluded.containsAll(listOf("root", "file", "database", "sharedpref")))
    }

    @Test
    fun `cloud backup and device transfer exclude every app-private domain`() {
        val rules = parse("src/main/res/xml/data_extraction_rules.xml")
        // Preferences DataStore keeps the device token in files/datastore/, i.e. the "file" domain.
        val required = setOf("root", "file", "database", "sharedpref")
        for (section in listOf("cloud-backup", "device-transfer")) {
            val block = rules.children(section).single()
            assertTrue("$section must not include anything", block.children("include").isEmpty())
            val excluded = block.children("exclude").map { it.getAttribute("domain") }.toSet()
            assertTrue("$section excludes $excluded, needs $required", excluded.containsAll(required))
        }
    }

    @Test
    fun `release manifest requests no health write permissions and allows no cleartext`() {
        val permissions = manifest.children("uses-permission").mapNotNull { it.android("name") }
        assertTrue(permissions.contains("android.permission.health.READ_STEPS"))
        assertTrue(
            "write permissions belong in src/debug only",
            permissions.none { it.startsWith("android.permission.health.WRITE_") },
        )
        assertNull(application.android("usesCleartextTraffic"))
        assertEquals("@xml/network_security_config", application.android("networkSecurityConfig"))
    }

    @Test
    fun `release manifest does not request the battery optimisation exemption permission`() {
        val permissions = manifest.children("uses-permission").mapNotNull { it.android("name") }
        assertFalse(
            "Play restricts REQUEST_IGNORE_BATTERY_OPTIMIZATIONS; open the settings list instead",
            permissions.contains("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"),
        )
    }

    @Test
    fun `special use foreground service declares its subtype`() {
        val service = manifest.children("service").single { it.android("name") == ".relay.RelayService" }
        assertEquals("specialUse", service.android("foregroundServiceType"))
        val subtype = service.children("property")
            .single { it.android("name") == "android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" }
            .android("value")
        assertNotNull(subtype)
        assertTrue("subtype must cover hosted and self-hosted relays: $subtype", "self-hosted" in subtype!!)
    }

    @Test
    fun `network security config is https only apart from device loopback`() {
        val config = parse("src/main/res/xml/network_security_config.xml")
        assertEquals("false", config.children("base-config").single().getAttribute("cleartextTrafficPermitted"))
        val cleartextDomains = config.children("domain-config")
            .filter { it.getAttribute("cleartextTrafficPermitted") == "true" }
            .flatMap { it.children("domain") }
            .map { it.textContent.trim() }
            .toSet()
        assertTrue(
            "cleartext allowed for $cleartextDomains",
            setOf("10.0.2.2", "localhost", "127.0.0.1").containsAll(cleartextDomains),
        )
    }

    @Test
    fun `health connect permissions rationale entry points are declared`() {
        val rationale = manifest.children("activity").single { it.android("name") == ".ui.PermissionsRationaleActivity" }
        assertEquals("true", rationale.android("exported"))
        val rationaleActions = rationale.children("action").map { it.android("name") }
        assertTrue(rationaleActions.contains("androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE"))

        val alias = manifest.children("activity-alias").single { it.android("name") == "ViewPermissionUsageActivity" }
        assertEquals("true", alias.android("exported"))
        assertEquals(".ui.PermissionsRationaleActivity", alias.android("targetActivity"))
        assertEquals("android.permission.START_VIEW_PERMISSION_USAGE", alias.android("permission"))
        val filter = alias.children("intent-filter").single()
        assertEquals(
            listOf("android.intent.action.VIEW_PERMISSION_USAGE"),
            filter.children("action").map { it.android("name") },
        )
        assertEquals(
            listOf("android.intent.category.HEALTH_PERMISSIONS"),
            filter.children("category").map { it.android("name") },
        )
    }

    @Test
    fun `health connect app is visible to the package manager`() {
        val packages = manifest.children("queries").single().children("package").map { it.android("name") }
        assertNotNull(packages.singleOrNull { it == "com.google.android.apps.healthdata" })
    }
}
