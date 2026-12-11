package me.gamingtwist.nexusController

import java.util.concurrent.atomic.AtomicReference

enum class ServerStatus {
    OFFLINE, STARTING, ONLINE, STOPPING;

    /** Lower-case name for player-facing messages. */
    val label: String get() = name.lowercase()
}

sealed class ServerOperationResult {
    object Success : ServerOperationResult()
    data class Failure(val reason: String) : ServerOperationResult()

    val isSuccess get() = this is Success
    val message get() = if (this is Failure) reason else "OK"

    companion object {
        fun success() = Success
        fun failure(reason: String) = Failure(reason)
    }
}

/**
 * Represents a managed game server.
 *
 * [id]        - Pterodactyl server UUID
 * [name]      - BungeeCord server name (must match bungee config)
 * [maxMemory] - RAM allocation in MB
 * [isWatched] - whether WebSocket + auto-shutdown applies
 */
data class Server(
    val id: String,
    /** BungeeCord server name - must match the BungeeCord config exactly. Used for internal lookups. */
    val name: String,
    /** Human-readable name shown to players. Supports colour codes. Defaults to [name] if unset. */
    val displayName: String = name,
    val maxMemory: Int,
    val isWatched: Boolean = true,
    /** Lowest client protocol number that may join; 0 lets every client in. */
    val minClientProtocol: Int = 0,
    /** The Minecraft version [minClientProtocol] stands for, shown to players who are turned away. */
    val minClientVersion: String = "",
) {
    private val _status = AtomicReference(ServerStatus.OFFLINE)
    private val _active = AtomicReference(false)

    var status: ServerStatus
        get() = _status.get()
        set(value) { _status.set(value) }

    var isActive: Boolean
        get() = _active.get()
        set(value) { _active.set(value) }
}
