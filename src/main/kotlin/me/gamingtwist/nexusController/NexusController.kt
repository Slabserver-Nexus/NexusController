package me.gamingtwist.nexusController

import me.gamingtwist.nexuscontroller.domain.*
import net.md_5.bungee.api.CommandSender
import net.md_5.bungee.api.chat.TextComponent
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

    private val presenter = ChatPresenter()
    private lateinit var configPath: Path

    /** Made once, not in [start], so players waiting on a starting server survive a reload. */
    private lateinit var joinQueue: PlayerJoinQueue

    /** Held server ids, made once for the same reason as [joinQueue]. */
    private val heldServerIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    override fun onEnable() {
        logger.info("Enabling Nexus Controller...")

        dataFolder.mkdirs()
        configPath = Path.of(dataFolder.path, "config.yml")
        if (!configPath.toFile().exists()) {
            javaClass.getResourceAsStream("/config.yml")
                ?.use { Files.copy(it, configPath) }
                ?: logger.warning("Could not find default config.yml in JAR.")
        }
        joinQueue = PlayerJoinQueue()

        start(ConfigManager(ConfigLoader(configPath)))
    }

    override fun onDisable() {
        stop()
        logger.info("Nexus Controller disabled.")
    }

    /** Builds every service from [config] and registers the listeners and command. */
    @Synchronized
    private fun start(config: ConfigManager) {
        //  Infrastructure
        val apiClient = PterodactylApiClient(config.panelUrl, config.clientApiKey)

        val okClient = OkHttpClient.Builder()
            .pingInterval(30, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
        this.okClient = okClient

        val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "nexus-scheduler").also { it.isDaemon = true }
        }
        this.scheduler = scheduler

        //  Domain
        val bungeeLogger    = BungeeLoggerAdapter(logger)
        val servers         = config.getServers()
        // A name Bungee doesn't know can never be joined, and queued players would be dropped silently.
        servers.filter { proxy.getServerInfo(it.name) == null }
            .forEach { logger.warning("Server '${it.name}' is not in the BungeeCord config; players can't be sent to it.") }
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
            heldServerIds     = heldServerIds,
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
        bus.subscribeServer(serverManager)
        val broadcast: (String) -> Unit = { message ->
            val component = TextComponent(ChatPresenter.PREFIX + message)
            proxy.players.forEach { it.sendMessage(component) }
        }
        bus.subscribeServer(ServerEventHandler(joinQueue, serverManager, presenter, broadcast))
        bus.subscribeServer(autoShutdown)
        bus.subscribePlayer(autoShutdown)

        //  Start WebSockets & polling
        servers
            .filter { it.isWatched }
            .forEach { webSocketManager.startWatching(it.id) }

        webSocketManager.startPolling()

        //  BungeeCord listeners & commands
        val runAsync: (() -> Unit) -> Unit = { task -> proxy.scheduler.runAsync(this, task) }

        proxy.pluginManager.registerListener(this,
            ConnectListener(serverManager, serverManager, presenter, joinQueue, runAsync))
        proxy.pluginManager.registerListener(this,
            BungeeEventAdapter(bus, serverManager))
        proxy.pluginManager.registerCommand(this, LobbyCommand(presenter))
        proxy.pluginManager.registerCommand(this,
            NexusCommand(serverManager, serverManager, resourceManager, autoShutdown, presenter, runAsync, ::reload))

        logger.info("Nexus Controller started - managing ${servers.size} server(s).")
    }

    /** Unregisters the listeners and command and shuts down every service [start] built. */
    @Synchronized
    private fun stop() {
        proxy.pluginManager.unregisterListeners(this)
        proxy.pluginManager.unregisterCommands(this)
        webSocketManager?.shutdown()
        scheduler?.shutdownNow()
        okClient?.run {
            dispatcher.executorService.shutdown()
            connectionPool.evictAll()
        }
        webSocketManager = null
        scheduler = null
        okClient = null
    }

    /** Rebuilds everything from config.yml, keeping the running setup if the new config is broken. */
    private fun reload(sender: CommandSender) {
        // Off the network thread: opening WebSockets makes HTTP calls.
        proxy.scheduler.runAsync(this) {
            val config = try {
                ConfigManager(ConfigLoader(configPath)).also { it.validate() }
            } catch (e: Exception) {
                sender.sendMessage(presenter.error("Reload failed, keeping the old config: ${e.message}"))
                logger.warning("Config reload failed: ${e.message}")
                return@runAsync
            }
            try {
                synchronized(this) {
                    stop()
                    start(config)
                }
            } catch (e: Exception) {
                sender.sendMessage(presenter.error("Reload failed while starting, Nexus is stopped: ${e.message}"))
                logger.severe("Restart after reload failed: ${e.message}")
                return@runAsync
            }
            sender.sendMessage(presenter.info("Config reloaded."))
            logger.info("Config reloaded.")
        }
    }
}
