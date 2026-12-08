package io.github.mouse233.localsendkotlin.security

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** The TLS identity must never be copied to another device by backup or device transfer. */
class BackupRulesTest {
    private val identityExclusions = setOf(
        "file" to "localsend-identity.p12",
        "sharedpref" to "${TlsIdentity.IDENTITY_PREFERENCES_NAME}.xml"
    )

    @Test
    fun androidTwelveRulesExcludeIdentityFromCloudBackupAndDeviceTransfer() {
        val root = parse("data_extraction_rules.xml")
        for (section in listOf("cloud-backup", "device-transfer")) {
            val elements = root.getElementsByTagName(section)
            assertEquals(section, 1, elements.length)
            assertTrue(section, exclusions(elements.item(0) as Element).containsAll(identityExclusions))
        }
    }

    @Test
    fun legacyAutoBackupRulesExcludeIdentity() {
        assertTrue(exclusions(parse("backup_rules.xml")).containsAll(identityExclusions))
    }

    private fun parse(name: String): Element {
        val resources = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(resources, "xml/$name")).documentElement
    }

    private fun exclusions(parent: Element): Set<Pair<String, String>> {
        val nodes = parent.getElementsByTagName("exclude")
        return (0 until nodes.length).map { index ->
            val element = nodes.item(index) as Element
            element.getAttribute("domain") to element.getAttribute("path")
        }.toSet()
    }
}
