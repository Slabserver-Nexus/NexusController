package me.gamingtwist.nexusController

import net.md_5.bungee.api.CommandSender
import net.md_5.bungee.api.chat.BaseComponent

/** Logger that drops everything. */
object SilentLogger : LoggerAdapter {
    override fun debug(msg: String) = Unit
    override fun info(msg: String) = Unit
    override fun warn(msg: String) = Unit
    override fun error(msg: String) = Unit
}

/** Panel API that records power signals and answers with [accept]. */
class FakeServerApi(var accept: Boolean = true) : ServerApi {
    val startedIds = mutableListOf<String>()
    val stoppedIds = mutableListOf<String>()

    override fun startServer(id: String): Boolean {
        startedIds += id
        return accept
    }

    override fun stopServer(id: String): Boolean {
        stoppedIds += id
        return accept
    }

    override fun getStatus(id: String) = ServerStatus.OFFLINE
}

/** Command sender holding exactly the [permissions] given. */
class FakeSender(private val permissions: Set<String>) : CommandSender {
    val messages = mutableListOf<String>()

    override fun getName() = "tester"
    override fun hasPermission(permission: String) = permission in permissions
    override fun getPermissions(): Collection<String> = permissions
    override fun setPermission(permission: String, value: Boolean) = Unit
    override fun getGroups(): Collection<String> = emptyList()
    override fun addGroups(vararg groups: String) = Unit
    override fun removeGroups(vararg groups: String) = Unit

    @Deprecated("Bungee API")
    override fun sendMessage(message: String) { messages += message }

    @Deprecated("Bungee API")
    override fun sendMessages(vararg messages: String) { this.messages += messages }

    override fun sendMessage(vararg message: BaseComponent) { messages += message.joinToString("") { it.toPlainText() } }
    override fun sendMessage(message: BaseComponent) { messages += message.toPlainText() }
}
