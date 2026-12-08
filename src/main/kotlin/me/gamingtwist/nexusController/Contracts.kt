package me.gamingtwist.nexusController

/** Platform-agnostic logger so domain never touches java.util.logging or SLF4J directly. */
interface LoggerAdapter {
    fun debug(msg: String)
    fun info(msg: String)
    fun warn(msg: String)
    fun error(msg: String)
}

/** REST operations against the panel. */
interface ServerApi {
    fun startServer(id: String): Boolean
    fun stopServer(id: String): Boolean
    fun getStatus(id: String): ServerStatus
}

/** WebSocket credentials provider. */
interface ServerWebSocket {
    fun getWebSocketInfo(id: String): WebSocketInfo
}

data class WebSocketInfo(val socket: String, val token: String, val origin: String)

/** Single method - use a when() expression over the sealed class in implementations. */
fun interface ServerEventListener {
    fun onServerEvent(event: ServerEvent)
}

/** Single method for player join/leave events published via NexusEventBus. */
fun interface PlayerEventListener {
    fun onPlayerEvent(event: PlayerActivityEvent)
}

/** Read-only access to the server list and current status. */
interface ServerStatusProvider {
    fun getServerById(id: String): Server?
    fun getServerByName(name: String): Server?
    fun getAllServers(): List<Server>
}

/** Mutating control: start and stop servers. */
interface ServerController {
    /** [ignoreMemory] starts the server even if it goes over the RAM limit. */
    fun requestStart(server: Server, ignoreMemory: Boolean = false): ServerOperationResult
    fun requestStop(server: Server): ServerOperationResult
}

/** BungeeCord player-presence check. Kept in a contract so it's testable. */
fun interface ServerActivityChecker {
    fun isActive(server: Server): Boolean
}

/** Lifecycle hooks back into WebSocketManager from individual socket connections. */
interface WebSocketLifecycleListener {
    fun onClosed(serverId: String, code: Int, reason: String)
    /** [isPermanent] true means retrying will not help (e.g. HTTP 403). */
    fun onError(serverId: String, ex: Exception, isPermanent: Boolean = false)
}

/** Start / stop watching a server via WebSocket. */
interface ServerWatcher {
    fun startWatching(serverId: String)
    fun stopWatching(serverId: String)
}
