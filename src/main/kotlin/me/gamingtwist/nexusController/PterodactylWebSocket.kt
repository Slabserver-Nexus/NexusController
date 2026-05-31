package me.gamingtwist.nexusController

import com.google.gson.Gson
import com.google.gson.JsonParseException
import okhttp3.*
import java.util.concurrent.atomic.AtomicReference

/**
 * Maintains a single WebSocket connection to the Pterodactyl panel for one server.
 *
 * Token refresh is handled transparently: when the panel sends a "token expiring"
 * frame this class fetches a fresh token and re-authenticates without reconnecting.
 *
 * All status events are surfaced via [onEvent]; lifecycle events (close / error)
 * are forwarded to [lifecycleListener] so [WebSocketManager] can decide whether
 * to reconnect.
 */
class PterodactylWebSocket(
    private val serverWebSocket: ServerWebSocket,
    private val okClient: OkHttpClient,
    private val serverId: String,
    private val onEvent: (ServerEvent) -> Unit,
    private val lifecycleListener: WebSocketLifecycleListener,
    private val logger: LoggerAdapter,
) {
    enum class State { CONNECTING, OPEN, CLOSING, CLOSED }

    private val state = AtomicReference(State.CLOSED)
    private val gson  = Gson()

    @Volatile private var ws: WebSocket? = null
    @Volatile private var wsInfo = fetchWsInfo()

    val isOpen: Boolean get() = state.get() == State.OPEN

    //  Public API 

    @Synchronized
    fun connect() {
        if (state.get() in setOf(State.OPEN, State.CONNECTING)) {
            logger.debug("connect() called while already ${state.get()} for $serverId - ignoring.")
            return
        }
        if (wsInfo == null) wsInfo = fetchWsInfo()
        val info = wsInfo ?: run {
            logger.error("Cannot connect $serverId - failed to get WebSocket info.")
            return
        }

        state.set(State.CONNECTING)
        val request = Request.Builder()
            .url(info.socket)
            .header("Origin", info.origin)
            .build()
        ws = okClient.newWebSocket(request, Listener())
    }

    @Synchronized
    fun close() {
        when (state.get()) {
            State.OPEN -> {
                state.set(State.CLOSING)
                ws?.close(1000, "Client requested close")
            }
            else -> state.set(State.CLOSED)
        }
    }

    //  Internals 

    private fun authenticate() {
        val token = wsInfo?.token ?: return
        send("""{"event":"auth","args":["$token"]}""")
    }

    private fun send(payload: String) {
        if (state.get() != State.OPEN) return
        val sent = ws?.send(payload) ?: false
        if (!sent) logger.warn("send() failed for $serverId - payload: $payload")
    }

    private fun fetchWsInfo() = try {
        serverWebSocket.getWebSocketInfo(serverId).also {
            logger.debug("Fetched WebSocket info for $serverId.")
        }
    } catch (e: Exception) {
        logger.error("Failed to fetch WebSocket info for $serverId: ${e.message}")
        null
    }

    private fun handleMessage(raw: String) {
        data class Frame(val event: String?, val args: List<String>?)

        val frame = try {
            gson.fromJson(raw, Frame::class.java)
        } catch (e: JsonParseException) {
            logger.warn("Malformed WS frame for $serverId: $raw")
            return
        }

        when (frame.event?.lowercase()) {
            "status" -> {
                val arg = frame.args?.firstOrNull() ?: return
                handleStatus(arg)
            }
            "token expiring" -> {
                logger.debug("Token expiring for $serverId - refreshing.")
                wsInfo = fetchWsInfo()
                authenticate()
            }
            "auth success" -> logger.debug("Authenticated on WS for $serverId.")
            else           -> logger.debug("Unhandled WS event '${frame.event}' for $serverId.")
        }
    }

    private fun handleStatus(rawStatus: String) {
        val status = when (rawStatus.lowercase()) {
            "running"           -> ServerStatus.ONLINE
            "starting"          -> ServerStatus.STARTING
            "stopping"          -> ServerStatus.STOPPING
            "offline", "stopped" -> ServerStatus.OFFLINE
            else -> {
                logger.warn("Unknown status '$rawStatus' from $serverId.")
                return
            }
        }

        logger.info("WS status event for $serverId: $status")

        val event: ServerEvent = when (status) {
            ServerStatus.ONLINE   -> ServerOnlineEvent(serverId)
            ServerStatus.STARTING -> ServerStartingEvent(serverId)
            ServerStatus.STOPPING -> ServerStoppingEvent(serverId)
            ServerStatus.OFFLINE  -> ServerStoppedEvent(serverId)
        }
        onEvent(event)
    }

    //  OkHttp listener 

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            state.set(State.OPEN)
            logger.info("WebSocket opened for $serverId.")
            authenticate()
        }

        override fun onMessage(webSocket: WebSocket, text: String) = handleMessage(text)

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            state.set(State.CLOSING)
            logger.info("WebSocket closing for $serverId (code=$code, reason=$reason).")
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            state.set(State.CLOSED)
            logger.info("WebSocket closed for $serverId (code=$code, reason=$reason).")
            lifecycleListener.onClosed(serverId, code, reason)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            state.set(State.CLOSED)
            val httpCode = response?.code
            if (httpCode == 403) {
                logger.error("WebSocket 403 for $serverId - verify the client API key has permission to access this server and that the Wings daemon is reachable.")
            } else {
                logger.error("WebSocket failure for $serverId: ${t.message}")
                response?.let { logger.error("  → HTTP ${it.code} ${it.message}") }
            }
            lifecycleListener.onError(serverId, Exception(t), isPermanent = httpCode == 403)
        }
    }
}
