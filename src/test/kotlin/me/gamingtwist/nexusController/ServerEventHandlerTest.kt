package me.gamingtwist.nexusController

import me.gamingtwist.nexuscontroller.domain.ResourceManager
import kotlin.test.Test
import kotlin.test.assertEquals

class ServerEventHandlerTest {
    private val survival = Server(id = "abc", name = "survival", displayName = "Survival", maxMemory = 1024)
    private val manager = ServerManager(FakeServerApi(), ResourceManager(4096), listOf(survival), SilentLogger)
    private val announced = mutableListOf<String>()
    private val handler = ServerEventHandler(PlayerJoinQueue(), manager, ChatPresenter()) { announced += it.replace(Regex("§."), "") }

    @Test
    fun `status already in place at startup is not announced`() {
        handler.onServerEvent(ServerOnlineEvent("abc"))
        handler.onServerEvent(ServerOnlineEvent("abc"))
        assertEquals(emptyList(), announced)
    }

    @Test
    fun `real changes are announced once`() {
        handler.onServerEvent(ServerStoppedEvent("abc"))
        handler.onServerEvent(ServerStartingEvent("abc"))
        handler.onServerEvent(ServerOnlineEvent("abc"))
        handler.onServerEvent(ServerOnlineEvent("abc"))
        handler.onServerEvent(ServerStoppingEvent("abc"))
        handler.onServerEvent(ServerStoppedEvent("abc"))
        assertEquals(listOf("Survival is now online!", "Survival is offline."), announced)
    }
}
