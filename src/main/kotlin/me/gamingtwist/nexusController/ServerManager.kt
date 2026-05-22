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

    override fun getServerByName(name: String): Server? =
        servers.firstOrNull { it.name.equals(name, ignoreCase = true) }
            .also { if (it == null) logger.warn("Server with name '$name' not found.") }

    override fun getAllServers(): List<Server> = servers

    //  ServerController 

    override fun requestStart(server: Server): ServerOperationResult {
        if (!resourceManager.tryAllocate(server)) {
            val msg = "Not enough RAM to start ${server.displayName} " +
                    "(needs ${server.maxMemory} MB, ${resourceManager.getFreeMemory()} MB free)."
            logger.warn("Not enough RAM to start ${server.name} (needs ${server.maxMemory} MB, ${resourceManager.getFreeMemory()} MB free).")
            return ServerOperationResult.failure(msg)
        }

        if (!api.startServer(server.id)) {
            resourceManager.release(server)
            return ServerOperationResult.failure("Panel API rejected start signal for ${server.displayName}.")
        }

        server.status = ServerStatus.STARTING
        logger.info("Start signal sent for ${server.name}. RAM allocated: ${server.maxMemory} MB.")
        return ServerOperationResult.success()
    }

    override fun requestStop(server: Server): ServerOperationResult {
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
                server.status = ServerStatus.OFFLINE
                resourceManager.release(server)
                logger.info("${server.name} is OFFLINE. RAM released.")
            }
        }
    }
}