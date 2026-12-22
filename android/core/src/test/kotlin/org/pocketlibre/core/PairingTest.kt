package org.pocketlibre.core

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.pocketlibre.core.sync.HubClient
import org.pocketlibre.core.sync.HubException
import org.pocketlibre.core.sync.PairingInvite

/** The phone's side of pairing against the real companion. */
class PairingTest {
    @get:Rule val folder = TemporaryFolder()
    private val mac by lazy { Companion(folder.newFolder()) }
    @After fun down() = mac.close()

    private fun PairingInvite.here() = copy(hosts = listOf("127.0.0.1"))
    private fun fails(block: suspend () -> Unit) = (runCatching { runBlocking { block() } }.exceptionOrNull() as? HubException)?.kind

    @Test fun `scanned code`() = runBlocking {
        val invite = PairingInvite.parse(mac.invite().text("qr"))!!.here()
        val link = HubClient.pair(invite, "phone-1", "Pixel 8", pollMs = 50)
        assertEquals(link.hubId, HubClient(link).status().hubId)
        HubClient(link).unpair()
        assertEquals(HubException.Kind.UNAUTHORIZED, fails { HubClient(link).status() })
    }

    @Test fun `typed code, sloppily`() = runBlocking {
        val code = mac.invite().text("code").lowercase().replace('0', 'o').replace('1', 'l')
        val link = HubClient.pair(PairingInvite.manual("127.0.0.1:${mac.phonePort}", code)!!, "phone-1", "Pixel 8", pollMs = 50)
        assertEquals(43, link.fingerprint.length)
        assertTrue(link.name.isNotEmpty())
    }

    @Test fun `wrong code and a click on don't allow`() {
        mac.invite(allow = false)
        assertEquals(HubException.Kind.CODE_REJECTED, fails { HubClient.pair(PairingInvite.manual("127.0.0.1:${mac.phonePort}", "0000-0000-0000")!!, "p", "P") })
        val invite = PairingInvite.parse(mac.invite(allow = false).text("qr"))!!.here()
        assertEquals(HubException.Kind.DECLINED, fails { HubClient.pair(invite, "p", "P", pollMs = 50) })
    }

    @Test fun `another certificate is refused before anything is sent`() = runBlocking {
        val link = HubClient.pair(PairingInvite.parse(mac.invite().text("qr"))!!.here(), "phone-1", "Pixel 8", pollMs = 50)
        Companion(folder.newFolder()).use { other ->
            other.invite()
            assertEquals(HubException.Kind.WRONG_CERTIFICATE, fails { HubClient(link.copy(port = other.phonePort)).status() })
        }
        mac.stop()
        assertEquals(HubException.Kind.UNREACHABLE, fails { HubClient(link).status() })
    }
}
