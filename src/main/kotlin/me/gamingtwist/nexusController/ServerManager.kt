package me.gamingtwist.nexusController

import me.gamingtwist.nexuscontroller.domain.ResourceManager

class ServerManager(
    private val api: ServerApi,
    private val resourceManager: ResourceManager,
    private val servers: List<Server>,
    private val logger: LoggerAdapter,
) : ServerEventListener, ServerStatusProvider, ServerController {

    //  ServerStatusProvider 

    override fun getServerById(id: String): Server? =
        servers.firstOrNull { it.id.equals(id, ignoreCase = true) }
            .also { if (it == null) logger.warn("Server '$id' not found.") }

    // No warning on a miss: this runs for every connect to an unmanaged server and every tab press.
    override fun getServerByName(name: String): Server? =
        servers.firstOrNull { it.name.equals(name, ignoreCase = true) }

    override fun getAllServers(): List<Server> = servers

    //  ServerController 

    // Synchronized so two players joining the same offline server can't both start it and allocate its RAM twice.
    @Synchronized
    override fun requestStart(server: Server, ignoreMemory: Boolean): ServerOperationResult {
        // A start on a running server would allocate its RAM a second time.
        if (server.status != ServerStatus.OFFLINE) {
            return ServerOperationResult.failure("${server.displayName} is already ${server.status.label}.")
        }

        if (ignoreMemory) {
            resourceManager.allocate(server)
            logger.warn("Force-starting ${server.name} past the RAM limit (${resourceManager.getFreeMemory()} MB free after).")
        } else if (!resourceManager.tryAllocate(server)) {
            val msg = "Not enough RAM to start ${server.displayName} " +
                    "(needs ${server.maxMemory} MB, ${resourceManager.getFreeMemory()} MB free)."
            logger.warn("Not enough RAM to start ${server.name} (needs ${server.maxMemory} MB, ${resourceManager.getFreeMemory()} MB free).")
            return ServerOperationResult.failure(msg)
        }

        // Set before the panel call so a WebSocket "starting" event in the meantime doesn't allocate RAM again.
        server.status = ServerStatus.STARTING
        if (!api.startServer(server.id)) {
            server.status = ServerStatus.OFFLINE
            resourceManager.release(server)
            return ServerOperationResult.failure("Panel API rejected start signal for ${server.displayName}.")
        }

        logger.info("Start signal sent for ${server.name}. RAM allocated: ${server.maxMemory} MB.")
        return ServerOperationResult.success()
    }

    @Synchronized
    override fun requestStop(server: Server): ServerOperationResult {
        if (server.status == ServerStatus.OFFLINE || server.status == ServerStatus.STOPPING) {
            return ServerOperationResult.failure("${server.displayName} is already ${server.status.label}.")
        }

        if (!api.stopServer(server.id)) {
            logger.error("Panel API rejected stop signal for ${server.name}.")
            return ServerOperationResult.failure("Panel API rejected stop signal for ${server.displayName}.")
        }
        server.status = ServerStatus.STOPPING
        logger.info("Stop signal sent for ${server.name}.")
        return ServerOperationResult.success()
    }

    //  ServerEventListener 

    override fun onServerEvent(event: ServerEvent) {
        val server = getServerById(event.serverId) ?: return
        when (event) {
            is ServerOnlineEvent -> {
                if (server.status == ServerStatus.OFFLINE) {
                    resourceManager.allocate(server)
                    logger.info("${server.name} was already running on startup - RAM allocated: ${server.maxMemory} MB.")
                }
                server.status = ServerStatus.ONLINE
                logger.info("${server.name} is ONLINE.")
            }
            is ServerStartingEvent -> {
                if (server.status == ServerStatus.OFFLINE) {
                    resourceManager.allocate(server)
                    logger.info("${server.name} started externally - RAM allocated: ${server.maxMemory} MB.")
                }
                server.status = ServerStatus.STARTING
                logger.info("${server.name} is STARTING.")
            }
            is ServerStoppingEvent -> {
                server.status = ServerStatus.STOPPING
                logger.info("${server.name} is STOPPING.")
            }
            is ServerStoppedEvent -> {
                // The panel sends "offline" for servers that were never up (e.g. on WebSocket connect);
                // releasing then would free RAM that belongs to other servers.
                if (server.status == ServerStatus.OFFLINE) return
                server.status = ServerStatus.OFFLINE
                resourceManager.release(server)
                logger.info("${server.name} is OFFLINE. RAM released.")
            }
        }
    }
}