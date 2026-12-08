package me.gamingtwist.nexusController

import me.gamingtwist.nexuscontroller.domain.*
import net.md_5.bungee.api.plugin.Plugin
import okhttp3.OkHttpClient
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class NexusController : Plugin() {

    private var scheduler: ScheduledExecutorService? = null
    private var webSocketManager: WebSocketManager? = null
    private var okClient: OkHttpClient? = null

    override fun onEnable() {
        logger.info("Enabling Nexus Controller...")

        //  Config 
        dataFolder.mkdirs()
        val configPath = Path.of(dataFolder.path, "config.yml")
        if (!configPath.toFile().exists()) {
            javaClass.getResourceAsStream("/config.yml")
                ?.use { Files.copy(it, configPath) }
                ?: logger.warning("Could not find default config.yml in JAR.")
        }
        val config = ConfigManager(ConfigLoader(configPath))

        //  Infrastructure 
        val apiClient = PterodactylApiClient(config.panelUrl, config.clientApiKey)

        val okClient = OkHttpClient.Builder()
            .pingInterval(30, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
        this.okClient = okClient

        val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "nexus-scheduler").also { it.isDaemon = true }
        }
        this.scheduler = scheduler

        //  Domain 
        val bungeeLogger    = BungeeLoggerAdapter(logger)
        val servers         = config.getServers()
        val resourceManager = ResourceManager(config.totalAvailableRam)
        val bus             = NexusEventBus(bungeeLogger)

        val serverManager = ServerManager(
            api             = apiClient,
            resourceManager = resourceManager,
            servers         = servers,
            logger          = bungeeLogger,
        )

        val autoShutdown = ServerAutoShutdownManager(
            scheduler         = scheduler,
            serverControl     = serverManager,
            statusProvider    = serverManager,
            activityChecker   = BungeeServerActivityChecker(),
            logger            = bungeeLogger,
            graceMinutes      = config.autoShutdownGraceMinutes,
        )

        val webSocketManager = WebSocketManager(
            servers               = servers,
            serverApi             = apiClient,
            serverWebSocket       = apiClient,
            okClient              = okClient,
            scheduler             = scheduler,
            bus                   = bus,
            logger                = bungeeLogger,
            maxReconnectAttempts  = config.wsMaxReconnects,
            reconnectDelaySeconds = config.wsReconnectDelaySeconds,
            pollIntervalSeconds   = config.wsPollIntervalSeconds,
            staleThresholdMs      = config.wsStaleThresholdSeconds * 1_000L,
        )
        this.webSocketManager = webSocketManager

        //  Subscribe to the bus 
        // To add a new integration (PlaceholderAPI, Discord, etc.) just add
        // bus.subscribeServer(...) or bus.subscribePlayer(...) here.
        val joinQueue = PlayerJoinQueue()

        bus.subscribeServer(serverManager)
        bus.subscribeServer(ServerEventHandler(joinQueue, serverManager))
        bus.subscribeServer(autoShutdown)
        bus.subscribePlayer(autoShutdown)

        //  Start WebSockets & polling 
        servers
            .filter { it.isWatched }
            .forEach { webSocketManager.startWatching(it.id) }

        webSocketManager.startPolling()

        //  BungeeCord listeners & commands 
        val presenter = ChatPresenter()

        proxy.pluginManager.registerListener(this,
            ConnectListener(serverManager, serverManager, presenter, joinQueue, bungeeLogger))
        proxy.pluginManager.registerListener(this,
            BungeeEventAdapter(bus, serverManager, bungeeLogger))
        proxy.pluginManager.registerCommand(this,
            NexusCommand(serverManager, serverManager, resourceManager, presenter) { sender ->
                try {
                    val newConfig = ConfigManager(ConfigLoader(configPath))
                    resourceManager.maxMemory = newConfig.totalAvailableRam
                    autoShutdown.graceMinutes  = newConfig.autoShutdownGraceMinutes
                    sender.sendMessage(presenter.info("Config reloaded. (Server list / API key changes require a restart.)"))
                    logger.info("Config reloaded.")
                } catch (e: Exception) {
                    sender.sendMessage(presenter.error("Reload failed: ${e.message}"))
                    logger.warning("Config reload failed: ${e.message}")
                }
            })

        logger.info("Nexus Controller enabled - managing ${servers.size} server(s).")
    }

    override fun onDisable() {
        webSocketManager?.shutdown()
        scheduler?.shutdownNow()
        okClient?.run {
            dispatcher.executorService.shutdown()
            connectionPool.evictAll()
        }
        logger.info("Nexus Controller disabled.")
    }
}