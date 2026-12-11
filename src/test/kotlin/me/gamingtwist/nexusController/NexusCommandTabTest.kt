package me.gamingtwist.nexusController

import me.gamingtwist.nexuscontroller.domain.ResourceManager
import kotlin.test.Test
import kotlin.test.assertEquals

class NexusCommandTabTest {
    private val lobby = Server(id = "1", name = "lobby", maxMemory = 1024).apply { status = ServerStatus.ONLINE }
    private val survival = Server(id = "2", name = "survival", maxMemory = 2048)
    private val creative = Server(id = "3", name = "creative", maxMemory = 2048).apply { status = ServerStatus.STARTING }
    private val resources = ResourceManager(8192)
    private val api = FakeServerApi()
    private val manager = ServerManager(api, resources, listOf(lobby, survival, creative), SilentLogger)
    private val scheduler = java.util.concurrent.ScheduledThreadPoolExecutor(1)
    private val autoShutdown = ServerAutoShutdownManager(scheduler, manager, manager, ServerActivityChecker { false }, SilentLogger)
    private val command = NexusCommand(manager, manager, resources, autoShutdown, ChatPresenter(), { it() }, {})

    private val admin = FakeSender(setOf(
        "nexus.list", "nexus.status", "nexus.start", "nexus.start.force", "nexus.stop",
        "nexus.hold", "nexus.free", "nexus.memory", "nexus.reload",
    ))

    private fun plain(sender: FakeSender) = sender.messages.map { it.replace(Regex("§."), "") }

    private fun complete(sender: FakeSender, vararg args: String) = command.onTabComplete(sender, arrayOf(*args)).toList()

    @Test
    fun `first word lists permitted subcommands`() {
        assertEquals(listOf("list", "status", "start", "stop", "hold", "free", "memory", "reload"), complete(admin, ""))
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
        assertEquals(listOf("[Nexus] lobby is already online."), plain(admin))
    }

    @Test
    fun `force and reset are offered in the right place`() {
        assertEquals(listOf("force"), complete(admin, "start", "survival", ""))
        assertEquals(emptyList(), complete(FakeSender(setOf("nexus.start")), "start", "survival", ""))
        assertEquals(listOf("reset"), complete(admin, "memory", "r"))
    }

    @Test
    fun `memory sets and resets the limit`() {
        command.execute(admin, arrayOf("memory", "2048"))
        assertEquals(2048, resources.maxMemory)
        command.execute(admin, arrayOf("memory", "lots"))
        assertEquals(2048, resources.maxMemory)
        command.execute(admin, arrayOf("memory", "reset"))
        assertEquals(8192, resources.maxMemory)
    }

    @Test
    fun `force start goes past the limit only with its permission`() {
        resources.maxMemory = 1024
        val starter = FakeSender(setOf("nexus.start"))
        command.execute(starter, arrayOf("start", "survival", "force"))
        assertEquals(listOf("[Nexus] You don't have permission to force a start."), plain(starter))
        assertEquals(emptyList(), api.startedIds)

        command.execute(admin, arrayOf("start", "survival", "force"))
        assertEquals(listOf("2"), api.startedIds)
        assertEquals(2048, resources.getUsedMemory())
    }
}
