package me.gamingtwist.nexusController

import me.gamingtwist.nexuscontroller.domain.ResourceManager
import kotlin.test.Test
import kotlin.test.assertEquals

class NexusCommandTabTest {
    private val lobby = Server(id = "1", name = "lobby", maxMemory = 1024).apply { status = ServerStatus.ONLINE }
    private val survival = Server(id = "2", name = "survival", maxMemory = 2048)
    private val creative = Server(id = "3", name = "creative", maxMemory = 2048).apply { status = ServerStatus.STARTING }
    private val manager = ServerManager(FakeServerApi(), ResourceManager(8192), listOf(lobby, survival, creative), SilentLogger)
    private val command = NexusCommand(manager, manager, ResourceManager(8192), ChatPresenter(), { it() }, {})

    private val admin = FakeSender(setOf("nexus.list", "nexus.status", "nexus.start", "nexus.stop", "nexus.free", "nexus.reload"))

    private fun complete(sender: FakeSender, vararg args: String) = command.onTabComplete(sender, arrayOf(*args)).toList()

    @Test
    fun `first word lists permitted subcommands`() {
        assertEquals(listOf("list", "status", "start", "stop", "free", "reload"), complete(admin, ""))
        assertEquals(listOf("list", "status"), complete(FakeSender(setOf("nexus.list", "nexus.status")), ""))
    }

    @Test
    fun `first word filters by prefix, ignoring case`() {
        assertEquals(listOf("status", "start", "stop"), complete(admin, "ST"))
    }

    @Test
    fun `start offers offline servers and stop offers running ones`() {
        assertEquals(listOf("survival"), complete(admin, "start", ""))
        assertEquals(listOf("lobby", "creative"), complete(admin, "stop", ""))
        assertEquals(listOf("lobby", "survival", "creative"), complete(admin, "status", ""))
    }

    @Test
    fun `server names filter by prefix`() {
        assertEquals(listOf("creative"), complete(admin, "status", "Cr"))
    }

    @Test
    fun `no server names without the subcommand permission or for subcommands without a server`() {
        assertEquals(emptyList(), complete(FakeSender(setOf("nexus.status")), "start", ""))
        assertEquals(emptyList(), complete(admin, "free", ""))
        assertEquals(emptyList(), complete(admin, "status", "lobby", ""))
    }

    @Test
    fun `starting a running server reports it without allocating`() {
        command.execute(admin, arrayOf("start", "lobby"))
        assertEquals(listOf("[Nexus] lobby is already online."), admin.messages.map { it.replace(Regex("§."), "") })
    }
}
