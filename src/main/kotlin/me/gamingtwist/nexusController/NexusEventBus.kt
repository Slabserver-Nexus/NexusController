package me.gamingtwist.nexusController

import java.util.concurrent.CopyOnWriteArrayList

class NexusEventBus(private val logger: LoggerAdapter) {

    private val serverListeners = CopyOnWriteArrayList<ServerEventListener>()
    private val playerListeners = CopyOnWriteArrayList<PlayerEventListener>()

    fun subscribeServer(listener: ServerEventListener) { serverListeners += listener }
    fun subscribePlayer(listener: PlayerEventListener) { playerListeners += listener }

    fun publish(event: ServerEvent) {
        for (listener in serverListeners) {
            try { listener.onServerEvent(event) }
            catch (e: Exception) { logger.error("Listener threw on $event: ${e.message}") }
        }
    }

    fun publish(event: PlayerActivityEvent) {
        for (listener in playerListeners) {
            try { listener.onPlayerEvent(event) }
            catch (e: Exception) { logger.error("Listener threw on $event: ${e.message}") }
        }
    }
}