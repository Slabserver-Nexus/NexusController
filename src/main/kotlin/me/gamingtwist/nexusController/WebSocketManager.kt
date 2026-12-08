package me.gamingtwist.nexusController

import okhttp3.OkHttpClient
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.collections.iterator

/**
 * Manages one WebSocket connection per server and falls back to REST polling
 * when a WebSocket is stale or closed.
 *
 * All events are published to [bus] - callers subscribe there, not here.
 * Status comparison for drift detection uses [lastKnownStatus], which is
 * updated on every dispatch, so [WebSocketManager] is self-contained and
 * has no dependency on [ServerManager].
 */
class WebSocketManager(
    private val servers: List<Server>,
    private val serverApi: ServerApi,
    private val serverWebSocket: ServerWebSocket,
    private val okClient: OkHttpClient,
    private val scheduler: ScheduledExecutorService,
    private val bus: NexusEventBus,
    private val logger: LoggerAdapter,
    private val maxReconnectAttempts: Int = 5,
    private val reconnectDelaySeconds: Int = 5,
    private val pollIntervalSeconds: Long = 20L,
    private val staleThresholdMs: Long = 60_000L,
) : ServerWatcher, WebSocketLifecycleListener {

    private val connections       = ConcurrentHashMap<String, PterodactylWebSocket>()
    private val reconnectCounters = ConcurrentHashMap<String, AtomicInteger>()
    private val lastWsEventTime   = ConcurrentHashMap<String, Long>()
    private val lastKnownStatus   = ConcurrentHashMap<String, ServerStatus>()

    @Volatile private var isShuttingDown = false

    //  ServerWatcher 

    override fun startWatching(serverId: String) {
        reconnectCounters.putIfAbsent(serverId, AtomicInteger(0))
        connections.compute(serverId) { id, existing ->
            if (existing?.isOpen == true) {
                logger.debug("WebSocket already open for $id - skipping.")
                return@compute existing
            }
            openSocket(id)
        }
    }

    override fun stopWatching(serverId: String) {
        connections.remove(serverId)?.close()
        reconnectCounters.remove(serverId)
        lastWsEventTime.remove(serverId)
        lastKnownStatus.remove(serverId)
        logger.info("Stopped watching $serverId.")
    }

    fun shutdown() {
        isShuttingDown = true
        connections.values.forEach { it.close() }
        connections.clear()
        reconnectCounters.clear()
        lastWsEventTime.clear()
        lastKnownStatus.clear()
    }

    //  Polling 

    fun startPolling() {
        scheduler.scheduleAtFixedRate(
            ::pollAll,
            0L, // poll at once so statuses and RAM are right straight after start or reload
            pollIntervalSeconds,
            TimeUnit.SECONDS,
        )
        logger.info("Status polling started (interval=${pollIntervalSeconds}s, stale threshold=${staleThresholdMs}ms).")
    }

    private fun pollAll() {
        for ((serverId, ws) in connections) {
            val wsOpen  = ws.isOpen
            val lastEvt = lastWsEventTime[serverId] ?: 0L
            val isStale = System.currentTimeMillis() - lastEvt > staleThresholdMs

            if (wsOpen && !isStale) continue

            logger.debug("Polling $serverId (wsOpen=$wsOpen, stale=$isStale).")
            pollServer(serverId)
        }

        for (server in servers) {
            if (!connections.containsKey(server.id)) pollServer(server.id)
        }
    }

    private fun pollServer(serverId: String) {
        try {
            val polledStatus = serverApi.getStatus(serverId)
            val current      = lastKnownStatus[serverId] ?: ServerStatus.OFFLINE

            if (polledStatus == current) return

            logger.info("Poll detected status change for $serverId: $current to $polledStatus (WS missed it).")
            dispatchEvent(statusToEvent(serverId, polledStatus))
        } catch (e: Exception) {
            logger.warn("Polling failed for $serverId: ${e.message}")
        }
    }

    //  WebSocketLifecycleListener 

    override fun onClosed(serverId: String, code: Int, reason: String) {
        logger.warn("WebSocket closed for $serverId (code=$code, reason=$reason).")
        connections.remove(serverId)
        if (!isShuttingDown) scheduleReconnect(serverId)
    }

    override fun onError(serverId: String, ex: Exception, isPermanent: Boolean) {
        if (!isPermanent) logger.warn("WebSocket error for $serverId: ${ex.message}")
        connections.remove(serverId)
        if (!isShuttingDown && !isPermanent) scheduleReconnect(serverId)
    }

    //  Internals 

    private fun dispatchEvent(event: ServerEvent) {
        lastKnownStatus[event.serverId] = eventToStatus(event)
        bus.publish(event)
    }

    private fun statusToEvent(serverId: String, status: ServerStatus): ServerEvent = when (status) {
        ServerStatus.ONLINE   -> ServerOnlineEvent(serverId)
        ServerStatus.STARTING -> ServerStartingEvent(serverId)
        ServerStatus.STOPPING -> ServerStoppingEvent(serverId)
        ServerStatus.OFFLINE  -> ServerStoppedEvent(serverId)
    }

    private fun eventToStatus(event: ServerEvent): ServerStatus = when (event) {
        is ServerOnlineEvent -> ServerStatus.ONLINE
        is ServerStartingEvent -> ServerStatus.STARTING
        is ServerStoppingEvent -> ServerStatus.STOPPING
        is ServerStoppedEvent -> ServerStatus.OFFLINE
    }

    private fun openSocket(serverId: String): PterodactylWebSocket? {
        return try {
            val ws = PterodactylWebSocket(
                serverWebSocket   = serverWebSocket,
                okClient          = okClient,
                serverId          = serverId,
                onEvent           = { event ->
                    lastWsEventTime[serverId] = System.currentTimeMillis()
                    dispatchEvent(event)
                },
                lifecycleListener = this,
                logger            = logger,
            )
            ws.connect()
            reconnectCounters[serverId]?.set(0)
            logger.info("WebSocket opened for $serverId.")
            ws
        } catch (e: Exception) {
            logger.error("Failed to open WebSocket for $serverId: ${e.message}")
            null
        }
    }

    private fun scheduleReconnect(serverId: String) {
        val counter = reconnectCounters.getOrPut(serverId) { AtomicInteger(0) }
        val attempt = counter.incrementAndGet()

        if (attempt > maxReconnectAttempts) {
            logger.error("Max WS reconnect attempts reached for $serverId - relying on polling.")
            return
        }

        val delaySec = (reconnectDelaySeconds * Math.pow(2.0, (attempt - 1).toDouble()))
            .toLong().coerceAtMost(60L)

        logger.info("Scheduling WS reconnect for $serverId in ${delaySec}s (attempt $attempt/$maxReconnectAttempts).")
        try {
            scheduler.schedule({ startWatching(serverId) }, delaySec, TimeUnit.SECONDS)
        } catch (_: RejectedExecutionException) {
            logger.debug("Skipping WS reconnect for $serverId - scheduler is shut down.")
        }
    }
}