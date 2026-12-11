package me.gamingtwist.nexusController

import org.yaml.snakeyaml.Yaml
import java.nio.file.Files
import java.nio.file.Path

/**
 * Low-level YAML reader. Supports dot-separated key paths, e.g. "pterodactyl.panel_url".
 */
class ConfigLoader(path: Path) {
    private val data: Map<String, Any>

    init {
        data = Files.newInputStream(path).use { stream ->
            Yaml().load<Map<String, Any>>(stream)
        } ?: error("Config file at $path is empty.")
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> get(key: String): T {
        var current: Any = data
        for (part in key.split(".")) {
            current = (current as? Map<String, Any>)?.get(part)
                ?: error("Missing config key: '$key' (failed at segment '$part')")
        }
        @Suppress("UNCHECKED_CAST")
        return current as T
    }

    fun <T : Any> getOrDefault(key: String, default: T): T = try {
        get(key)
    } catch (_: IllegalStateException) {
        default
    }
}

/**
 * Typed access to config.yml.
 *
 * Expected structure:
 * ```yaml
 * pterodactyl:
 *   panel_url: "https://panel.example.com"
 *   client_api_key: "ptlc_..."
 *
 * server_management:
 *   memory:
 *     total_available_ram: 16384
 *
 * websocket:
 *   max_reconnects: 5
 *   reconnect_delay_seconds: 5
 *   poll_interval_seconds: 20
 *   stale_threshold_seconds: 60
 *
 * auto_shutdown:
 *   grace_minutes: 1
 *
 * servers:
 *   lobby:
 *     server_id: "abc123"
 *     ram_allocation: 2048
 *     watched: true
 *   survival:
 *     server_id: "def456"
 *     ram_allocation: 4096
 *     watched: true
 * ```
 */
class ConfigManager(private val loader: ConfigLoader) {

    //  Pterodactyl 
    val panelUrl:      String get() = loader.get("pterodactyl.panel_url")
    val clientApiKey:  String get() = loader.get("pterodactyl.client_api_key")

    //  Resource management 
    val totalAvailableRam: Int get() = loader.get("server_management.memory.total_available_ram")

    //  WebSocket / polling 
    val wsMaxReconnects:        Int  get() = loader.getOrDefault("websocket.max_reconnects",          5)
    val wsReconnectDelaySeconds: Int get() = loader.getOrDefault("websocket.reconnect_delay_seconds", 5)
    val wsPollIntervalSeconds:   Long get() = loader.getOrDefault<Int>("websocket.poll_interval_seconds",   20).toLong()
    val wsStaleThresholdSeconds: Long get() = loader.getOrDefault<Int>("websocket.stale_threshold_seconds", 60).toLong()

    //  Auto-shutdown 
    val autoShutdownGraceMinutes: Long get() = loader.getOrDefault<Int>("auto_shutdown.grace_minutes", 1).toLong()

    /** Reads every required key, so a broken config fails here before a reload tears anything down. */
    fun validate() {
        panelUrl
        clientApiKey
        totalAvailableRam
        getServers()
    }

    //  Servers 
    @Suppress("UNCHECKED_CAST")
    fun getServers(): List<Server> {
        val raw = loader.get<Map<String, Map<String, Any>>>("servers")
        return raw.map { (name, props) ->
            Server(
                id          = props["server_id"] as String,
                name        = name,
                displayName = props.getOrDefault("display_name", name) as String,
                maxMemory   = (props["ram_allocation"] as Number).toInt(),
                isWatched   = props["watched"] as? Boolean ?: true,
                minClientProtocol = (props["min_client_protocol"] as? Number)?.toInt() ?: 0,
                minClientVersion  = props["min_client_version"]?.toString() ?: "",
            )
        }
    }
}
