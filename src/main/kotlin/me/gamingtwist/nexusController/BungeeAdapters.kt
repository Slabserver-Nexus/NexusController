package me.gamingtwist.nexusController

import net.md_5.bungee.api.ProxyServer
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Checks whether a server currently has at least one player connected,
 * as reported by BungeeCord.
 */
class BungeeServerActivityChecker : ServerActivityChecker {
    override fun isActive(server: Server): Boolean {
        val info = ProxyServer.getInstance().getServerInfo(server.name) ?: return false
        return info.players.isNotEmpty()
    }
}

/**
 * Bridges the domain's [LoggerAdapter] interface to BungeeCord's [Logger].
 *
 * Fix from original: debug() now logs at FINE level so it can be filtered
 * rather than flooding the INFO stream with "FINE: ..." prefixes.
 */
class BungeeLoggerAdapter(private val logger: Logger) : LoggerAdapter {
    override fun debug(msg: String) = logger.log(Level.FINE, msg)
    override fun info(msg: String)  = logger.info(msg)
    override fun warn(msg: String)  = logger.warning(msg)
    override fun error(msg: String) = logger.severe(msg)
}
