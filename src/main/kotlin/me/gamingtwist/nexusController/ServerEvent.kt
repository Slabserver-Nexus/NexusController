package me.gamingtwist.nexusController

/**
 * Sealed hierarchy for all server lifecycle events.
 * Using a sealed class means every listener gets a single [onServerEvent] method
 * and uses a `when` expression - no accidental missed cases.
 */
sealed class ServerEvent(open val serverId: String)

data class ServerOnlineEvent(override val serverId: String)   : ServerEvent(serverId)
data class ServerStartingEvent(override val serverId: String) : ServerEvent(serverId)
data class ServerStoppingEvent(override val serverId: String) : ServerEvent(serverId)
data class ServerStoppedEvent(override val serverId: String)  : ServerEvent(serverId)
