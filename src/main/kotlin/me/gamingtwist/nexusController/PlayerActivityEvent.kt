package me.gamingtwist.nexusController

sealed class PlayerActivityEvent(open val server: Server)

data class PlayerJoinedServerEvent(override val server: Server) : PlayerActivityEvent(server)
data class PlayerLeftServerEvent(override val server: Server)   : PlayerActivityEvent(server)