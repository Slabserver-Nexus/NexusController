package me.gamingtwist.nexusController

import me.gamingtwist.nexuscontroller.domain.ResourceManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServerManagerTest {
    private val survival = Server(id = "abc", name = "survival", maxMemory = 4096)
    private val api = FakeServerApi()
    private val resources = ResourceManager(configuredMaxMemory = 6144)
    private val manager = ServerManager(api, resources, listOf(survival), SilentLogger)

    @Test
    fun `start allocates RAM once and a second start is refused`() {
        assertTrue(manager.requestStart(survival).isSuccess)
        assertEquals(4096, resources.getUsedMemory())
        assertEquals(ServerStatus.STARTING, survival.status)

        val again = manager.requestStart(survival)
        assertFalse(again.isSuccess)
        assertTrue("already starting" in again.message)
        assertEquals(4096, resources.getUsedMemory())
        assertEquals(listOf("abc"), api.startedIds)
    }

    @Test
    fun `start without enough RAM never calls the panel`() {
        val big = Server(id = "big", name = "big", maxMemory = 8192)
        val result = ServerManager(api, resources, listOf(big), SilentLogger).requestStart(big)
        assertFalse(result.isSuccess)
        assertTrue(api.startedIds.isEmpty())
        assertEquals(0, resources.getUsedMemory())
    }

    @Test
    fun `forced start goes past the limit`() {
        val big = Server(id = "big", name = "big", maxMemory = 8192)
        val result = ServerManager(api, resources, listOf(big), SilentLogger).requestStart(big, ignoreMemory = true)
        assertTrue(result.isSuccess)
        assertEquals(listOf("big"), api.startedIds)
        assertEquals(8192, resources.getUsedMemory())
    }

    @Test
    fun `panel rejecting a start releases RAM and leaves the server offline`() {
        api.accept = false
        assertFalse(manager.requestStart(survival).isSuccess)
        assertEquals(0, resources.getUsedMemory())
        assertEquals(ServerStatus.OFFLINE, survival.status)
    }

    @Test
    fun `stop is refused when already offline`() {
        assertFalse(manager.requestStop(survival).isSuccess)
        assertTrue(api.stoppedIds.isEmpty())
    }

    @Test
    fun `stopped event releases RAM`() {
        manager.requestStart(survival)
        manager.onServerEvent(ServerOnlineEvent("abc"))
        assertEquals(4096, resources.getUsedMemory())
        manager.onServerEvent(ServerStoppedEvent("abc"))
        assertEquals(0, resources.getUsedMemory())
        assertEquals(ServerStatus.OFFLINE, survival.status)
    }

    @Test
    fun `offline event for a server that was never up frees nothing`() {
        val lobby = Server(id = "lobby", name = "lobby", maxMemory = 1024)
        val both = ServerManager(api, resources, listOf(survival, lobby), SilentLogger)
        both.onServerEvent(ServerOnlineEvent("abc"))
        both.onServerEvent(ServerStoppedEvent("lobby"))
        both.onServerEvent(ServerStoppedEvent("lobby"))
        assertEquals(4096, resources.getUsedMemory())
    }

    @Test
    fun `server already running at startup is allocated when first seen`() {
        manager.onServerEvent(ServerOnlineEvent("abc"))
        assertEquals(4096, resources.getUsedMemory())
        assertEquals(ServerStatus.ONLINE, survival.status)
    }
}
