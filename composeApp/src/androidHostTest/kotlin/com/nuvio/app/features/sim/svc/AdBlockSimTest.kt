package com.nuvio.app.features.sim.svc

import com.nuvio.app.features.browser.AdBlockList
import com.nuvio.app.features.browser.IOS_MAX_CONTENT_RULES
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/*
 * The bundled ad host list as shipped (composeResources/files/adblock/hosts.txt) through the real matcher:
 * it parses, carries its licence credit, blocks known ad hosts, leaves ordinary sites and file hosts alone,
 * and its iOS rule list stays inside WebKit's limit. The WebView hooks themselves are device-only.
 */
class AdBlockSimTest {
    private val file = File("src/commonMain/composeResources/files/adblock/hosts.txt")
    private val text = file.readText()
    private val list = AdBlockList.parse(text)

    @Test
    fun bundledListParsesAndCreditsItsLicence() {
        assertTrue(list.size > 3000, "hosts: ${list.size}")
        assertTrue(text.contains("CC BY 3.0"))
        assertTrue(text.contains("AdAway"))
    }

    @Test
    fun blocksKnownAdHostsAndTheirSubdomains() {
        assertTrue(list.isListedHost("googleadservices.com"))
        assertTrue(list.isListedHost("pagead.googleadservices.com"))
        assertTrue(list.isListedHost("a.adcolony.com"))
    }

    @Test
    fun leavesOrdinarySitesAndFileHostsAlone() {
        listOf(
            "google.com", "www.google.com", "github.com", "raw.githubusercontent.com", "mega.nz", "mediafire.com",
            "drive.google.com", "dropbox.com", "cloudflare.com", "amazonaws.com", "wikipedia.org", "youtube.com",
        ).forEach { assertFalse(list.isListedHost(it), it) }
    }

    @Test
    fun iosRuleListFitsWebKit() {
        assertTrue(list.contentRuleCount() in 1 until IOS_MAX_CONTENT_RULES)
        val json = list.contentRuleListJson()
        assertEquals(list.contentRuleCount(), Regex("\"action\"").findAll(json).count())
        assertTrue(json.length < 2_000_000, "json bytes: ${json.length}")
    }
}
