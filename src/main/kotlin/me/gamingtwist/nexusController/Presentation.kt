package me.gamingtwist.nexusController

import me.gamingtwist.nexusController.ChatPresenter.Companion.PREFIX
import me.gamingtwist.nexuscontroller.domain.ResourceManager
import net.md_5.bungee.api.CommandSender
import net.md_5.bungee.api.ProxyServer
import net.md_5.bungee.api.chat.TextComponent
import net.md_5.bungee.api.config.ServerInfo
import net.md_5.bungee.api.connection.ProxiedPlayer
import net.md_5.bungee.api.event.PlayerDisconnectEvent
import net.md_5.bungee.api.event.ServerConnectEvent
import net.md_5.bungee.api.event.ServerConnectedEvent
import net.md_5.bungee.api.event.ServerDisconnectEvent
import net.md_5.bungee.api.plugin.Command
import net.md_5.bungee.api.plugin.Listener
import net.md_5.bungee.api.plugin.TabExecutor
import net.md_5.bungee.event.EventHandler

private val ServerStatus.color get() = when (this) {
    ServerStatus.ONLINE   -> "§a"
    ServerStatus.STARTING -> "§e"
    ServerStatus.STOPPING -> "§6"
    ServerStatus.OFFLINE  -> "§7"
}

//  ChatPresenter 

class ChatPresenter {
    companion object { const val PREFIX = "§6[Nexus]§r " }

    fun info(msg: String)    = TextComponent("${PREFIX}§7$msg")
    fun error(msg: String)   = TextComponent("${PREFIX}§c$msg")
    fun warning(msg: String) = TextComponent("${PREFIX}§e$msg")
}

//  PlayerJoinQueue 

/** Players waiting for a starting server, keyed by server id so the queue survives a reload. */
class PlayerJoinQueue {
    private val waiting = HashMap<String, MutableList<ProxiedPlayer>>()
    private val proxy   = ProxyServer.getInstance()

    @Synchronized
    fun queuePlayer(player: ProxiedPlayer, server: Server) {
        // A player waits for one server only: the last one they tried to join.
        waiting.values.forEach { it.remove(player) }
        waiting.getOrPut(server.id) { mutableListOf() } += player
        player.sendMessage(TextComponent("${PREFIX}§7Server §e${server.displayName}§7 is starting"))
        proxy.createTitle().apply {
            title(TextComponent("§e§lStarting Server"))
            subTitle(TextComponent(server.displayName))
            stay(80)
        }.send(player)
    }

    @Synchronized
    fun flushQueue(server: Server) {
        val players = waiting.remove(server.id) ?: return
        val info: ServerInfo = proxy.getServerInfo(server.name) ?: return
        for (player in players) {
            if (!player.isConnected) continue
            player.sendMessage(TextComponent("${PREFIX}§7Connecting you to §e${server.displayName}§7..."))
            player.connect(info)
        }
    }

    /** Drops everyone waiting on [server] and tells them why, for when its start failed. */
    @Synchronized
    fun cancel(server: Server, message: TextComponent) {
        val players = waiting.remove(server.id) ?: return
        players.filter { it.isConnected }.forEach { it.sendMessage(message) }
    }

    /** Stops [player] waiting for any server. */
    @Synchronized
    fun remove(player: ProxiedPlayer) {
        waiting.values.forEach { it.remove(player) }
    }
}

//  ConnectListener 

class ConnectListener(
    private val serverControl: ServerController,
    private val statusProvider: ServerStatusProvider,
    private val presenter: ChatPresenter,
    private val joinQueue: PlayerJoinQueue,
    private val runAsync: (() -> Unit) -> Unit,
) : Listener {

    @EventHandler
    fun onServerConnect(event: ServerConnectEvent) {
        val server = statusProvider.getServerByName(event.target.name) ?: return
        val player = event.player
        // Bungee throws if a connect is cancelled while the player is on no server (joining the proxy),
        // so there the player is disconnected with a message instead. Disconnect must come before the cancel.
        val joiningProxy = player.server == null

        // Checked before the server starts, so an old client doesn't start it for nothing.
        // ViaBungee leaves the handshake alone, so this is the client's real protocol.
        if (player.pendingConnection.version < server.minClientProtocol) {
            val message = presenter.warning("${server.displayName}§e needs Minecraft ${server.minClientVersion} or newer.")
            if (joiningProxy) player.disconnect(message) else player.sendMessage(message)
            event.isCancelled = true
            return
        }
        if (server.status == ServerStatus.ONLINE) return

        when (server.status) {
            ServerStatus.ONLINE -> return

            ServerStatus.OFFLINE -> {
                // The panel call is HTTP, so keep it off the network thread.
                // Queue only after it, so a refused start (e.g. no RAM) doesn't show the starting title.
                runAsync {
                    val result = serverControl.requestStart(server)
                    if (!result.isSuccess && server.status == ServerStatus.OFFLINE) {
                        val error = presenter.error(result.message)
                        player.sendMessage(error)
                        joinQueue.cancel(server, error)
                        return@runAsync
                    }
                    if (joiningProxy) return@runAsync
                    // Success, or another join started it first: wait with the others.
                    joinQueue.queuePlayer(player, server)
                    if (server.status == ServerStatus.ONLINE) joinQueue.flushQueue(server)
                }
                if (joiningProxy) player.disconnect(presenter.warning("${server.displayName} is starting. Rejoin in a minute."))
            }

            ServerStatus.STARTING -> {
                if (joiningProxy) {
                    player.disconnect(presenter.warning("${server.displayName} is starting. Rejoin in a minute."))
                } else {
                    joinQueue.queuePlayer(player, server)
                }
            }

            ServerStatus.STOPPING -> {
                val message = presenter.warning("${server.displayName} is shutting down. Try again in a moment.")
                if (joiningProxy) player.disconnect(message) else player.sendMessage(message)
            }
        }
        event.isCancelled = true
    }

    /** Joining any server ends a wait, so a player isn't pulled away from where they went. */
    @EventHandler
    fun onServerConnected(event: ServerConnectedEvent) = joinQueue.remove(event.player)

    @EventHandler
    fun onPlayerDisconnect(event: PlayerDisconnectEvent) = joinQueue.remove(event.player)
}

//  BungeeEventAdapter 

/**
 * Translates BungeeCord player events into [PlayerActivityEvent]s on the bus.
 * New subscribers (Discord bots, placeholder APIs, etc.) just subscribe to the bus.
 */
class BungeeEventAdapter(
    private val bus: NexusEventBus,
    private val statusProvider: ServerStatusProvider,
) : Listener {

    @EventHandler
    fun onPlayerJoinServer(event: ServerConnectedEvent) {
        val server = statusProvider.getServerByName(event.server.info.name) ?: return
        bus.publish(PlayerJoinedServerEvent(server))
    }

    @EventHandler
    fun onPlayerLeaveServer(event: ServerDisconnectEvent) {
        val target = event.target
        // Counts others rather than the list size, which may or may not still include the leaving player.
        if (target.players.any { it != event.player }) return
        val server = statusProvider.getServerByName(target.name) ?: return
        bus.publish(PlayerLeftServerEvent(server))
    }
}

//  ServerEventHandler 

/** Moves queued players and announces servers coming up or going down. */
class ServerEventHandler(
    private val joinQueue: PlayerJoinQueue,
    private val statusProvider: ServerStatusProvider,
    private val presenter: ChatPresenter,
    private val broadcast: (String) -> Unit,
) : ServerEventListener {

    // The first status seen for a server is just where it already was (startup, reload, WebSocket
    // reconnect), so it is never announced. Only changes from a known status are.
    private val lastStatus = java.util.concurrent.ConcurrentHashMap<String, ServerStatus>()

    override fun onServerEvent(event: ServerEvent) {
        val server = statusProvider.getServerById(event.serverId) ?: return
        val newStatus = when (event) {
            is ServerOnlineEvent   -> ServerStatus.ONLINE
            is ServerStartingEvent -> ServerStatus.STARTING
            is ServerStoppingEvent -> ServerStatus.STOPPING
            is ServerStoppedEvent  -> ServerStatus.OFFLINE
        }
        val previous = lastStatus.put(server.id, newStatus)

        when (event) {
            is ServerOnlineEvent -> {
                joinQueue.flushQueue(server)
                if (previous != null && previous != ServerStatus.ONLINE) broadcast("§e${server.displayName}§7 is now online!")
            }
            is ServerStoppedEvent -> {
                // A server that stops (crash, manual stop) before it comes up would leave its queue waiting forever.
                joinQueue.cancel(server, presenter.error("${server.displayName} stopped before it finished starting."))
                if (previous != null && previous != ServerStatus.OFFLINE) broadcast("§e${server.displayName}§7 is offline.")
            }
            is ServerStartingEvent, is ServerStoppingEvent -> Unit
        }
    }
}

//  NexusCommand 

class NexusCommand(
    private val serverControl: ServerController,
    private val statusProvider: ServerStatusProvider,
    private val resourceManager: ResourceManager,
    private val autoShutdown: ServerAutoShutdownManager,
    private val presenter: ChatPresenter,
    /** Runs a task off the network thread; a lambda rather than the plugin so tests can build this. */
    private val runAsync: (() -> Unit) -> Unit,
    private val onReload: (CommandSender) -> Unit,
) : Command("nexus", "", "nc"), TabExecutor {

    private interface SubCommand {
        val permission: String
        /** Argument hint shown in /nexus help, e.g. "<server>" */
        val usage: String
        /** Tab-completion choices for the argument at [position] (1 = first after the subcommand). */
        fun complete(sender: CommandSender, position: Int): List<String> = emptyList()
        fun execute(sender: CommandSender, args: Array<String>)
    }

    private companion object {
        const val FORCE_PERMISSION = "nexus.start.force"
    }

    // LinkedHashMap preserves insertion order for the help listing.
    private val subCommands: Map<String, SubCommand> = linkedMapOf(
        "list"   to ListCommand(),
        "status" to StatusCommand(),
        "start"  to StartCommand(),
        "stop"   to StopCommand(),
        "hold"   to HoldCommand(),
        "free"   to FreeCommand(),
        "memory" to MemoryCommand(),
        "reload" to ReloadCommand(),
    )

    override fun execute(sender: CommandSender, args: Array<String>) {
        if (args.isEmpty()) {
            sendHelp(sender)
            return
        }
        val sub = subCommands[args[0].lowercase()]
        if (sub == null) {
            sender.sendMessage(presenter.error("Unknown subcommand '${args[0]}'. Use /nexus for help."))
            return
        }
        if (!sender.hasPermission(sub.permission)) {
            sender.sendMessage(presenter.error("You don't have permission to do that."))
            return
        }
        sub.execute(sender, args.drop(1).toTypedArray())
    }

    override fun onTabComplete(sender: CommandSender, args: Array<String>): Iterable<String> {
        val choices = when (args.size) {
            0 -> emptyList()
            1 -> subCommands.filterValues { sender.hasPermission(it.permission) }.keys
            else -> {
                val sub = subCommands[args[0].lowercase()]
                if (sub == null || !sender.hasPermission(sub.permission)) {
                    emptyList()
                } else {
                    sub.complete(sender, args.size - 1)
                }
            }
        }
        val typed = args.lastOrNull().orEmpty()
        return choices.filter { it.startsWith(typed, ignoreCase = true) }
    }

    private fun sendHelp(sender: CommandSender) {
        val allowed = subCommands.filterValues { sender.hasPermission(it.permission) }
        if (allowed.isEmpty()) {
            sender.sendMessage(presenter.info("No subcommands available."))
            return
        }
        sender.sendMessage(TextComponent("${PREFIX}§7Subcommands:"))
        for ((name, sub) in allowed) {
            val hint = if (sub.usage.isNotEmpty()) " §7${sub.usage}" else ""
            sender.sendMessage(TextComponent("  §b/nexus $name$hint"))
        }
    }

    /** Resolves a server by name from args[0], sending an error message on failure. */
    private fun resolveServer(sender: CommandSender, args: Array<String>): Server? {
        if (args.isEmpty()) {
            sender.sendMessage(presenter.error("Please provide a server name."))
            return null
        }
        val server = statusProvider.getServerByName(args[0])
        if (server == null) {
            val known = statusProvider.getAllServers().joinToString(", ") { it.name }
            sender.sendMessage(presenter.error("Unknown server: §e${args[0]}§c. Servers: $known"))
        }
        return server
    }

    private fun ramSummary(): String {
        val used = resourceManager.getUsedMemory()
        val max  = resourceManager.maxMemory
        val free = resourceManager.getFreeMemory()
        return "RAM: §e${used}§7/§e${max}§7 MB used, §e${free}§7 MB free."
    }

    private inner class ListCommand : SubCommand {
        override val permission = "nexus.list"
        override val usage = ""
        override fun execute(sender: CommandSender, args: Array<String>) {
            val servers = statusProvider.getAllServers()
            sender.sendMessage(presenter.info("Managed servers (§e${servers.size}§7):"))
            for (server in servers) {
                val color = server.status.color
                val held = if (autoShutdown.isHeld(server)) "  §dheld" else ""
                sender.sendMessage(TextComponent("  ${server.displayName}§7  ${color}${server.status.label}§7  ${server.maxMemory} MB$held"))
            }
            sender.sendMessage(presenter.info(ramSummary()))
        }
    }

    private inner class StatusCommand : SubCommand {
        override val permission = "nexus.status"
        override val usage = "<server>"
        override fun complete(sender: CommandSender, position: Int) =
            if (position == 1) statusProvider.getAllServers().map { it.name } else emptyList()
        override fun execute(sender: CommandSender, args: Array<String>) {
            val server = resolveServer(sender, args) ?: return
            val color = server.status.color
            sender.sendMessage(presenter.info("§e${server.displayName}§7 is ${color}${server.status.label}§7."))
        }
    }

    private inner class StartCommand : SubCommand {
        override val permission = "nexus.start"
        override val usage = "<server> [force]"
        override fun complete(sender: CommandSender, position: Int) = when {
            position == 1 -> statusProvider.getAllServers().filter { it.status == ServerStatus.OFFLINE }.map { it.name }
            position == 2 && sender.hasPermission(FORCE_PERMISSION) -> listOf("force")
            else -> emptyList()
        }
        override fun execute(sender: CommandSender, args: Array<String>) {
            val server = resolveServer(sender, args) ?: return
            val force = args.size > 1
            if (force && !args[1].equals("force", ignoreCase = true)) {
                sender.sendMessage(presenter.error("Usage: /nexus start $usage"))
                return
            }
            if (force && !sender.hasPermission(FORCE_PERMISSION)) {
                sender.sendMessage(presenter.error("You don't have permission to force a start."))
                return
            }
            runAsync {
                val result = serverControl.requestStart(server, ignoreMemory = force)
                if (result.isSuccess) {
                    sender.sendMessage(presenter.info("Starting §e${server.displayName}§7..."))
                } else {
                    sender.sendMessage(presenter.error(result.message))
                }
            }
        }
    }

    private inner class StopCommand : SubCommand {
        override val permission = "nexus.stop"
        override val usage = "<server>"
        override fun complete(sender: CommandSender, position: Int) =
            if (position == 1) {
                statusProvider.getAllServers()
                    .filter { it.status == ServerStatus.ONLINE || it.status == ServerStatus.STARTING }
                    .map { it.name }
            } else {
                emptyList()
            }
        override fun execute(sender: CommandSender, args: Array<String>) {
            val server = resolveServer(sender, args) ?: return
            runAsync {
                val result = serverControl.requestStop(server)
                if (result.isSuccess) {
                    sender.sendMessage(presenter.info("Stopping §e${server.displayName}§7..."))
                } else {
                    sender.sendMessage(presenter.error(result.message))
                }
            }
        }
    }

    /** Toggles a hold, which keeps a server on with no players; holding an offline server starts it. */
    private inner class HoldCommand : SubCommand {
        override val permission = "nexus.hold"
        override val usage = "<server>"
        override fun complete(sender: CommandSender, position: Int) =
            if (position == 1) statusProvider.getAllServers().map { it.name } else emptyList()
        override fun execute(sender: CommandSender, args: Array<String>) {
            val server = resolveServer(sender, args) ?: return
            if (autoShutdown.isHeld(server)) {
                autoShutdown.release(server)
                sender.sendMessage(presenter.info("Released §e${server.displayName}§7; it stops once empty."))
                return
            }
            autoShutdown.hold(server)
            sender.sendMessage(presenter.info("Holding §e${server.displayName}§7 on until /nexus hold ${server.name} again."))
            if (server.status != ServerStatus.OFFLINE) return
            runAsync {
                val result = serverControl.requestStart(server)
                if (result.isSuccess) {
                    sender.sendMessage(presenter.info("Starting §e${server.displayName}§7..."))
                } else {
                    sender.sendMessage(presenter.error(result.message))
                }
            }
        }
    }

    private inner class FreeCommand : SubCommand {
        override val permission = "nexus.free"
        override val usage = ""
        override fun execute(sender: CommandSender, args: Array<String>) {
            sender.sendMessage(presenter.info(ramSummary()))
        }
    }

    private inner class MemoryCommand : SubCommand {
        override val permission = "nexus.memory"
        override val usage = "[MB|reset]"
        override fun complete(sender: CommandSender, position: Int) =
            if (position == 1) listOf("reset") else emptyList()
        override fun execute(sender: CommandSender, args: Array<String>) {
            val configured = resourceManager.configuredMaxMemory
            if (args.isEmpty()) {
                sender.sendMessage(presenter.info("RAM limit: §e${resourceManager.maxMemory}§7 MB (config: §e${configured}§7 MB)."))
                return
            }
            if (args[0].equals("reset", ignoreCase = true)) {
                resourceManager.maxMemory = configured
                sender.sendMessage(presenter.info("RAM limit back to the config value, §e${configured}§7 MB."))
                return
            }
            val limitMb = args[0].toIntOrNull()
            if (limitMb == null || limitMb <= 0) {
                sender.sendMessage(presenter.error("Usage: /nexus memory $usage"))
                return
            }
            resourceManager.maxMemory = limitMb
            sender.sendMessage(presenter.info("RAM limit set to §e${limitMb}§7 MB until the next reload or restart."))
            sender.sendMessage(presenter.info(ramSummary()))
        }
    }

    private inner class ReloadCommand : SubCommand {
        override val permission = "nexus.reload"
        override val usage = ""
        override fun execute(sender: CommandSender, args: Array<String>) = onReload(sender)
    }
}

//  LobbyCommand

/** /lobby, /hub and /zoo: send the player to the proxy's default server from any server. */
class LobbyCommand(private val presenter: ChatPresenter) : Command("lobby", "", "hub", "zoo") {
    override fun execute(sender: CommandSender, args: Array<String>) {
        val player = sender as? ProxiedPlayer
            ?: return sender.sendMessage(presenter.error("Only players can go to the lobby."))
        // The first priority server, so this follows the proxy config instead of a second copy of the name.
        val lobbyName = ProxyServer.getInstance().config.listeners.first().serverPriority.first()
        val lobby = ProxyServer.getInstance().getServerInfo(lobbyName)
            ?: return player.sendMessage(presenter.error("The lobby server '$lobbyName' isn't set up."))
        if (player.server?.info == lobby) return player.sendMessage(presenter.info("You're already in the lobby."))
        player.connect(lobby)
    }
}
