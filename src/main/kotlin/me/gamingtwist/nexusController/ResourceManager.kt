package me.gamingtwist.nexuscontroller.domain

import me.gamingtwist.nexusController.Server

/**
 * Tracks RAM across all running servers and gate-keeps new starts.
 * All public methods are thread-safe via [synchronized].
 */
class ResourceManager(var maxMemory: Int) {

    private var usedMemory: Int = 0

    @Synchronized
    fun canStart(server: Server): Boolean =
        usedMemory + server.maxMemory <= maxMemory

    /** Atomically checks capacity and allocates. Returns false without mutating if insufficient RAM. */
    @Synchronized
    fun tryAllocate(server: Server): Boolean {
        if (usedMemory + server.maxMemory > maxMemory) return false
        usedMemory += server.maxMemory
        return true
    }

    @Synchronized
    fun allocate(server: Server) {
        usedMemory += server.maxMemory
    }

    @Synchronized
    fun release(server: Server) {
        usedMemory = (usedMemory - server.maxMemory).coerceAtLeast(0)
    }

    @Synchronized
    fun getUsedMemory(): Int = usedMemory

    fun getFreeMemory(): Int = maxMemory - getUsedMemory()
}
