package me.gamingtwist.nexusController

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.ObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * Talks to the Pterodactyl client API.
 *
 * Implements both [ServerApi] (start/stop/status) and [ServerWebSocket]
 * (websocket credential fetch) so the plugin only needs one HTTP client.
 */
class PterodactylApiClient(
    private val panelUrl: String,
    private val apiKey: String,
) : ServerApi, ServerWebSocket {

    private val http   = HttpClient.newHttpClient()
    private val mapper = ObjectMapper()

    //  Helpers 

    private fun requestBuilder(path: String): HttpRequest.Builder =
        HttpRequest.newBuilder()
            .uri(URI.create("$panelUrl$path"))
            .header("Authorization", "Bearer $apiKey")
            .header("Accept",        "application/json")
            .header("Content-Type",  "application/json")

    private fun powerSignal(id: String, signal: String): Boolean {
        val body = """{"signal":"$signal"}"""
        val req  = requestBuilder("/api/client/servers/$id/power")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofString())
        // Pterodactyl returns 204 No Content on success
        return resp.statusCode() in 200..204
    }

    //  ServerApi 

    override fun startServer(id: String): Boolean = powerSignal(id, "start")
    override fun stopServer(id: String):  Boolean = powerSignal(id, "stop")

    override fun getStatus(id: String): ServerStatus {
        val req  = requestBuilder("/api/client/servers/$id/resources").GET().build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofString())

        check(resp.statusCode() == 200) {
            "getStatus($id) returned HTTP ${resp.statusCode()}: ${resp.body()}"
        }

        val dto = mapper.readValue(resp.body(), ResourcesResponse::class.java)
        return when (dto.attributes.currentState) {
            "running"  -> ServerStatus.ONLINE
            "starting" -> ServerStatus.STARTING
            "stopping" -> ServerStatus.STOPPING
            else       -> ServerStatus.OFFLINE
        }
    }

    //  ServerWebSocket 

    override fun getWebSocketInfo(id: String): WebSocketInfo {
        val req  = requestBuilder("/api/client/servers/$id/websocket").GET().build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofString())

        check(resp.statusCode() == 200) {
            "getWebSocketInfo($id) returned HTTP ${resp.statusCode()}: ${resp.body()}"
        }

        val root = mapper.readTree(resp.body())
        val data = checkNotNull(root.get("data")) { "Response missing 'data' field: ${resp.body()}" }

        val socket = data.get("socket")?.asText().orEmpty()
        val token  = data.get("token")?.asText().orEmpty()

        check(socket.isNotBlank()) { "WebSocket socket URL is blank for $id" }
        check(token.isNotBlank())  { "WebSocket token is blank for $id" }

        return WebSocketInfo(socket, token, panelUrl)
    }

    //  DTOs 

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class ResourcesResponse @JsonCreator constructor(
        @JsonProperty("attributes") val attributes: ResourceAttributes,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class ResourceAttributes @JsonCreator constructor(
        @JsonProperty("current_state") val currentState: String,
    )
}
