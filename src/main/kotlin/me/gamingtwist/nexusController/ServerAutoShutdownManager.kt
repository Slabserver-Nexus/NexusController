package me.gamingtwist.nexusController

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Schedules automatic server shutdown when no players remain.
 * Subscribes to [PlayerActivityEvent] via [NexusEventBus] - no direct caller needed.
 *
 * Flow:
 *  - PlayerJoinedServerEvent → cancel any pending shutdown.
 *  - PlayerLeftServerEvent   → schedule a delayed shutdown.
 *  - On shutdown tick        → re-check activity (guards against race where a player
 *                              joined between the schedule and the tick).
 */
class ServerAutoShutdownManager(
    private val scheduler: ScheduledExecutorService,
    private val serverControl: ServerController,
    private val statusProvider: ServerStatusProvider,
    private val activityChecker: ServerActivityChecker,
    private val logger: LoggerAdapter,
    private val graceMinutes: Long = 1L,
    /** Ids of servers kept on while empty; owned by the plugin so holds survive a reload. */
    private val heldServerIds: MutableSet<String> = ConcurrentHashMap.newKeySet(),
) : PlayerEventListener, ServerEventListener {

    private val pendingShutdowns = ConcurrentHashMap<String, ScheduledFuture<*>>()

    override fun onServerEvent(event: ServerEvent) {
        when (event) {
            is ServerOnlineEvent -> {
                val server = statusProvider.getServerById(event.serverId) ?: return
                if (!activityChecker.isActive(server)) {
                    onServerEmpty(server)  // same grace-period countdown as a player leaving
                }
            }
            // A countdown left over from before a stop would otherwise stop the next start mid-boot.
            is ServerStoppedEvent, is ServerStartingEvent -> cancelShutdown(event.serverId)
            is ServerStoppingEvent -> Unit
        }
    }

    override fun onPlayerEvent(event: PlayerActivityEvent) {
        when (event) {
            is PlayerJoinedServerEvent -> onServerActive(event.server)
            is PlayerLeftServerEvent   -> onServerEmpty(event.server)
        }
    }

    fun isHeld(server: Server) = server.id in heldServerIds

    /** Keeps [server] on while empty, for jobs like world passes that run with no players. */
    fun hold(server: Server) {
        heldServerIds += server.id
        cancelShutdown(server.id)
    }

    /** Ends a hold; an empty, online server then gets the normal countdown. */
    fun release(server: Server) {
        if (!heldServerIds.remove(server.id)) return
        if (server.status == ServerStatus.ONLINE && !activityChecker.isActive(server)) onServerEmpty(server)
    }

    private fun onServerActive(server: Server) {
        logger.info("${server.name} has players - cancelling any pending shutdown.")
        server.isActive = true
        cancelShutdown(server.id)
    }

    private fun onServerEmpty(server: Server) {
        server.isActive = false
        if (isHeld(server)) {
            logger.info("${server.name} is empty but held - not scheduling shutdown.")
            return
        }
        logger.info("${server.name} is empty - scheduling shutdown in ${graceMinutes}m.")
        scheduleShutdown(server)
    }

    private fun scheduleShutdown(server: Server) {
        cancelShutdown(server.id)

        val task = scheduler.schedule({
            if (isHeld(server)) {
                logger.info("${server.name} is held - skipping auto-shutdown.")
            } else if (activityChecker.isActive(server)) {
                logger.info("${server.name} has players again - skipping auto-shutdown.")
            } else {
                logger.info("${server.name} still empty - sending stop signal.")
                serverControl.requestStop(server)
            }
        }, graceMinutes, TimeUnit.MINUTES)

        pendingShutdowns[server.id] = task
    }

    private fun cancelShutdown(serverId: String) {
        pendingShutdowns.remove(serverId)?.also {
            it.cancel(false)
            logger.info("Cancelled pending shutdown for $serverId.")
        }
    }
}