package me.gamingtwist.nexusController

import me.gamingtwist.nexuscontroller.domain.ResourceManager
import net.md_5.bungee.api.ProxyServer
import net.md_5.bungee.api.chat.TextComponent
import net.md_5.bungee.api.config.ServerInfo
import net.md_5.bungee.api.connection.ProxiedPlayer
import net.md_5.bungee.api.event.ServerConnectEvent
import net.md_5.bungee.api.event.ServerConnectedEvent
import net.md_5.bungee.api.event.ServerDisconnectEvent
import net.md_5.bungee.api.CommandSender
import net.md_5.bungee.api.plugin.Command
import net.md_5.bungee.api.plugin.Listener
import net.md_5.bungee.event.EventHandler

//  ChatPresenter 

class ChatPresenter {
    companion object { const val PREFIX = "§a[Nexus]§r " }

    fun info(msg: String)    = TextComponent("${PREFIX}§f$msg")
    fun error(msg: String)   = TextComponent("${PREFIX}§c$msg")
    fun warning(msg: String) = TextComponent("${PREFIX}§e$msg")
}

//  PlayerJoinQueue 

class PlayerJoinQueue {
    private val waiting = HashMap<Server, MutableList<ProxiedPlayer>>()
    private val proxy   = ProxyServer.getInstance()

    fun queuePlayer(player: ProxiedPlayer, server: Server) {
        waiting.getOrPut(server) { mutableListOf() } += player

        player.sendMessage(TextComponent("§eServer §b${server.name}§e is starting - please wait…"))

        val title = proxy.createTitle().apply {
            title(TextComponent("§e§l⏳ Starting Server"))
            subTitle(TextComponent("§f${server.name}"))
            stay(80)
        }
        title.send(player)
    }

    fun flushQueue(server: Server) {
        val players = waiting.remove(server) ?: return
        val info: ServerInfo = proxy.getServerInfo(server.name) ?: return

        for (player in players) {
            player.sendMessage(TextComponent("§aConnecting you to §b${server.name}§a…"))
            player.connect(info)
        }
    }
}

//  ConnectListener 

class ConnectListener(
    private val serverControl: ServerController,
    private val statusProvider: ServerStatusProvider,
    private val presenter: ChatPresenter,
    private val joinQueue: PlayerJoinQueue,
    private val logger: LoggerAdapter,
) : Listener {

    @EventHandler
    fun onServerConnect(event: ServerConnectEvent) {
        val server = statusProvider.getServerByName(event.target.name) ?: return

        when (server.status) {
            ServerStatus.ONLINE -> return

            ServerStatus.OFFLINE -> {
                val result = serverControl.requestStart(server) // TODO: make async
                if (!result.isSuccess) {
                    event.isCancelled = true
                    event.player.sendMessage(presenter.error(result.message))
                    return
                }
                joinQueue.queuePlayer(event.player, server)
                event.isCancelled = true
            }

            ServerStatus.STARTING -> {
                joinQueue.queuePlayer(event.player, server)
                event.isCancelled = true
            }

            ServerStatus.STOPPING -> {
                event.isCancelled = true
                event.player.sendMessage(presenter.warning("${server.name} is shutting down. Try again in a moment."))
            }
        }
    }
}

//  BungeeEventAdapter 

/**
 * Translates BungeeCord player events into [PlayerActivityEvent]s on the bus.
 * Has no direct dependency on [ServerAutoShutdownManager]
 * - new subscribers (Discord bots, placeholder APIs, etc.) just subscribe to the bus.
 */
class BungeeEventAdapter(
    private val bus: NexusEventBus,
    private val statusProvider: ServerStatusProvider,
    private val logger: LoggerAdapter,
) : Listener {

    @EventHandler
    fun onPlayerJoinServer(event: ServerConnectedEvent) {
        val server = statusProvider.getServerByName(event.server.info.name) ?: return
        bus.publish(PlayerJoinedServerEvent(server))
    }

    @EventHandler
    fun onPlayerLeaveServer(event: ServerDisconnectEvent) {
        val target = event.target
        if (target.players.size > 1) return

        val server = statusProvider.getServerByName(target.name) ?: return
        bus.publish(PlayerLeftServerEvent(server))
    }
}

//  ServerEventHandler 

class ServerEventHandler(
    private val joinQueue: PlayerJoinQueue,
    private val statusProvider: ServerStatusProvider,
) : ServerEventListener {

    override fun onServerEvent(event: ServerEvent) {
        when (event) {
            is ServerOnlineEvent -> {
                val server = statusProvider.getServerById(event.serverId) ?: return
                joinQueue.flushQueue(server)

                val msg = "§a${server.name} is now online!"
                ProxyServer.getInstance().players.forEach { it.sendMessage(TextComponent(msg)) }
            }
            is ServerStoppedEvent  -> {}
            is ServerStartingEvent -> {}
            is ServerStoppingEvent -> {}
        }
    }
}

//  NexusCommand 

class NexusCommand(
    private val serverControl: ServerController,
    private val statusProvider: ServerStatusProvider,
    private val resourceManager: ResourceManager,
    private val presenter: ChatPresenter,
    private val onReload: (CommandSender) -> Unit,
) : Command("nexus", "", "nc") {

    override fun execute(sender: CommandSender, args: Array<String>) {
        if (args.isEmpty()) {
            sender.sendMessage(TextComponent("Usage: /nexus <status|start|stop|free|reload> [server]"))
            return
        }

        val action = args[0].lowercase()

        if (action == "reload") {
            onReload(sender)
            return
        }

        if (action == "free") {
            val used = resourceManager.getUsedMemory()
            val max  = resourceManager.maxMemory
            val free = resourceManager.getFreeMemory()
            sender.sendMessage(presenter.info("RAM: ${used}/${max} MB used, ${free} MB free."))
            return
        }

        if (args.size < 2) {
            sender.sendMessage(presenter.error("Usage: /nexus $action <server>"))
            return
        }

        val server = statusProvider.getServerByName(args[1])
        if (server == null) {
            sender.sendMessage(presenter.error("Unknown server: '${args[1]}'"))
            return
        }

        when (action) {
            "status" -> sender.sendMessage(presenter.info("${server.name} → ${server.status}"))
            "start"  -> {
                val result = serverControl.requestStart(server)
                if (result.isSuccess)
                    sender.sendMessage(presenter.info("Starting ${server.name}…"))
                else
                    sender.sendMessage(presenter.error(result.message))
            }
            "stop"   -> {
                val result = serverControl.requestStop(server)
                if (result.isSuccess)
                    sender.sendMessage(presenter.info("Stopping ${server.name}…"))
                else
                    sender.sendMessage(presenter.error(result.message))
            }
            else -> sender.sendMessage(presenter.error("Unknown action: '$action'"))
        }
    }
}