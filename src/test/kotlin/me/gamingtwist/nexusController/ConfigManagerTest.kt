package me.gamingtwist.nexusController

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ConfigManagerTest {
    private fun load(yaml: String): ConfigManager {
        val file = Files.createTempFile("nexus", ".yml")
        Files.writeString(file, yaml)
        return ConfigManager(ConfigLoader(file))
    }

    @Test
    fun `reads servers in the shape NexusConfigs renders`() {
        val config = load("""
            pterodactyl:
              panel_url: "https://panel.example"
              client_api_key: "key"
            server_management:
              memory:
                total_available_ram: 7168
            servers:
              survival:
                server_id: "abc"
                display_name: "§aSurvival"
                ram_allocation: 4096
                watched: true
              lobby:
                server_id: "def"
                ram_allocation: 1024
                min_client_protocol: 775
                min_client_version: "26.1.2"
        """.trimIndent())

        config.validate()
        val servers = config.getServers()
        assertEquals(listOf("survival", "lobby"), servers.map { it.name })
        assertEquals(Server(id = "abc", name = "survival", displayName = "§aSurvival", maxMemory = 4096, isWatched = true), servers[0])
        assertEquals("lobby", servers[1].displayName)
        assertEquals(true, servers[1].isWatched)
        assertEquals(0, servers[0].minClientProtocol)
        assertEquals(775, servers[1].minClientProtocol)
        assertEquals("26.1.2", servers[1].minClientVersion)
        assertEquals(2L, load("auto_shutdown:\n  grace_minutes: 2\n").autoShutdownGraceMinutes)
    }

    @Test
    fun `validate fails on a missing required key`() {
        assertFailsWith<IllegalStateException> { load("servers: {}\n").validate() }
    }
}
