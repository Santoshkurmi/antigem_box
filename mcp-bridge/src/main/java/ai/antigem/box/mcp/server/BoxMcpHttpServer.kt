package ai.antigem.box.mcp.server

import android.util.Log
import ai.antigem.box.xposed.XposedLogBus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class McpServerState(
    val running: Boolean = false,
    val bindHost: String = "127.0.0.1",
    val port: Int = BoxMcpHttpServer.DEFAULT_PORT,
    val authToken: String = "",
    val sseClients: Int = 0,
    val lastError: String? = null,
    val startedByCompanion: Boolean = false,
    val companionClient: String? = null,
)

/**
 * Lightweight, zero-dependency HTTP/1.1 MCP server running inside the AntiGem Box host process.
 *
 * Supports:
 * - Streamable HTTP MCP: `POST /mcp` (JSON-RPC 2.0)
 * - Legacy SSE MCP: `GET /sse` + `POST /messages?sessionId=...`
 * - Health & introspection: `GET /health`, `GET /tools`
 */
object BoxMcpHttpServer {
    const val DEFAULT_PORT = 8790
    private const val TAG = "BoxMcpServer"

    private val _state = MutableStateFlow(McpServerState())
    val state: StateFlow<McpServerState> = _state.asStateFlow()

    private val running = AtomicBoolean(false)
    @Volatile private var serverSocket: ServerSocket? = null
    private val acceptExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mcp-accept").apply { isDaemon = true }
    }
    private val workerPool = Executors.newCachedThreadPool { r ->
        Thread(r, "mcp-worker").apply { isDaemon = true }
    }

    private class SseSession(
        val id: String,
        val socket: Socket,
        val out: OutputStream,
    ) {
        private val writeLock = Any()

        fun sendEvent(event: String, data: String): Boolean = synchronized(writeLock) {
            return@synchronized runCatching {
                val payload = "event: $event\ndata: $data\n\n".toByteArray(StandardCharsets.UTF_8)
                out.write(payload)
                out.flush()
                true
            }.getOrDefault(false)
        }

        fun close() {
            runCatching { socket.close() }
        }
    }

    private val sseSessions = ConcurrentHashMap<String, SseSession>()

    @Synchronized
    fun start(
        port: Int = DEFAULT_PORT,
        lanMode: Boolean = false,
        authToken: String = "",
        startedByCompanion: Boolean = false,
        companionClient: String? = null,
        allowPortFallback: Boolean = false,
    ): Boolean {
        if (running.get()) {
            if (companionClient != null && _state.value.companionClient != companionClient) {
                _state.value = _state.value.copy(companionClient = companionClient)
            }
            return true
        }
        val bindHost = if (lanMode) "0.0.0.0" else "127.0.0.1"
        val bindAddr = InetAddress.getByName(bindHost)
        val portsToTry = if (allowPortFallback) (port..(port + 8)).toList() + listOf(0) else listOf(port)
        var lastErr: Throwable? = null
        for (candidate in portsToTry) {
            try {
                val sock = ServerSocket(candidate, 32, bindAddr)
                val actualPort = sock.localPort
                serverSocket = sock
                running.set(true)
                _state.value = McpServerState(
                    running = true,
                    bindHost = bindHost,
                    port = actualPort,
                    authToken = authToken,
                    sseClients = 0,
                    lastError = null,
                    startedByCompanion = startedByCompanion,
                    companionClient = companionClient,
                )
                XposedLogBus.info(
                    TAG,
                    "MCP HTTP/SSE Server listening on http://$bindHost:$actualPort/mcp" +
                        if (startedByCompanion) " (companion: ${companionClient ?: "AntiGem"})" else "",
                )
                acceptExecutor.execute { acceptLoop(sock, authToken) }
                return true
            } catch (t: Throwable) {
                lastErr = t
            }
        }
        val msg = "${lastErr?.javaClass?.simpleName ?: "IOException"}: ${lastErr?.message}"
        Log.e(TAG, "Failed to start MCP server", lastErr)
        XposedLogBus.error(TAG, "Failed to start MCP server on $bindHost:$port: $msg")
        _state.value = _state.value.copy(running = false, lastError = msg)
        return false
    }

    @Synchronized
    fun setCompanionClient(clientPkg: String?) {
        if (_state.value.companionClient != clientPkg) {
            _state.value = _state.value.copy(companionClient = clientPkg)
        }
    }

    @Synchronized
    fun stopIfStartedByCompanion() {
        val current = _state.value
        if (current.running && current.startedByCompanion) {
            stop()
        } else {
            setCompanionClient(null)
        }
    }

    @Synchronized
    fun stop() {
        if (!running.getAndSet(false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null
        for ((_, session) in sseSessions) {
            session.close()
        }
        sseSessions.clear()
        _state.value = _state.value.copy(
            running = false,
            sseClients = 0,
            startedByCompanion = false,
            companionClient = null,
        )
        XposedLogBus.info(TAG, "MCP Server stopped")
    }

    private fun acceptLoop(sock: ServerSocket, authToken: String) {
        while (running.get() && !sock.isClosed) {
            try {
                val client = sock.accept()
                workerPool.execute { handleClient(client, authToken) }
            } catch (t: Throwable) {
                if (running.get()) {
                    Log.w(TAG, "Accept error: ${t.message}")
                }
            }
        }
    }

    private fun handleClient(socket: Socket, authToken: String) {
        var keepOpenForSse = false
        try {
            socket.soTimeout = 30_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                writeResponse(output, 400, "Bad Request", "text/plain", "Malformed request")
                return
            }
            val method = parts[0].uppercase()
            val rawTarget = parts[1]
            val path = rawTarget.substringBefore('?')
            val query = parseQuery(rawTarget.substringAfter('?', ""))

            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }

            if (method == "OPTIONS") {
                writeCorsPreflight(output)
                return
            }

            // Enforce Bearer token when configured (required for LAN mode)
            if (authToken.isNotBlank() && path != "/health") {
                val authHeader = headers["authorization"].orEmpty()
                val queryToken = query["token"].orEmpty()
                val okAuth = authHeader == "Bearer $authToken" || queryToken == authToken
                if (!okAuth) {
                    writeResponse(output, 401, "Unauthorized", "application/json", """{"error":"Missing or invalid Bearer token"}""")
                    return
                }
            }

            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 64 * 1024 * 1024) ?: 0
            val bodyBytes = if (contentLength > 0) readExact(input, contentLength) else ByteArray(0)
            val bodyStr = String(bodyBytes, StandardCharsets.UTF_8)

            when {
                method == "GET" && path == "/health" -> {
                    val health = JSONObject().apply {
                        put("status", "ok")
                        put("server", BoxMcpToolRouter.SERVER_NAME)
                        put("version", BoxMcpToolRouter.SERVER_VERSION)
                        put("protocol", BoxMcpToolRouter.PROTOCOL_VERSION)
                        put("tools", BoxMcpToolRouter.toolsSchema().length())
                    }
                    writeResponse(output, 200, "OK", "application/json", health.toString(2))
                }

                method == "GET" && path == "/tools" -> {
                    writeResponse(output, 200, "OK", "application/json", BoxMcpToolRouter.toolsSchema().toString(2))
                }

                method == "POST" && (path == "/mcp" || path == "/") -> {
                    val req = runCatching { JSONObject(bodyStr) }.getOrNull()
                    if (req == null) {
                        writeResponse(output, 400, "Bad Request", "application/json", """{"jsonrpc":"2.0","error":{"code":-32700,"message":"Invalid JSON"}}""")
                        return
                    }
                    val resp = BoxMcpToolRouter.handleJsonRpc(req)
                    if (resp == null) {
                        writeResponse(output, 202, "Accepted", "application/json", "")
                    } else {
                        val sessionId = headers["mcp-session-id"] ?: UUID.randomUUID().toString()
                        writeResponse(
                            out = output,
                            status = 200,
                            reason = "OK",
                            contentType = "application/json",
                            body = resp.toString(),
                            extraHeaders = mapOf("Mcp-Session-Id" to sessionId),
                        )
                    }
                }

                method == "GET" && path == "/sse" -> {
                    keepOpenForSse = true
                    socket.soTimeout = 0
                    val sessionId = UUID.randomUUID().toString()
                    val header = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: text/event-stream; charset=utf-8\r\n")
                        append("Cache-Control: no-cache\r\n")
                        append("Connection: keep-alive\r\n")
                        append("Access-Control-Allow-Origin: *\r\n")
                        append("\r\n")
                    }
                    output.write(header.toByteArray(StandardCharsets.UTF_8))
                    output.flush()

                    val session = SseSession(sessionId, socket, output)
                    sseSessions[sessionId] = session
                    updateSseCount()

                    val endpoint = if (authToken.isNotBlank()) {
                        "/messages?sessionId=$sessionId&token=$authToken"
                    } else {
                        "/messages?sessionId=$sessionId"
                    }
                    session.sendEvent("endpoint", endpoint)

                    // Keep connection open with periodic SSE ping comments until client disconnects
                    while (running.get() && !socket.isClosed) {
                        Thread.sleep(15_000)
                        val alive = runCatching {
                            output.write(": ping\n\n".toByteArray(StandardCharsets.UTF_8))
                            output.flush()
                            true
                        }.getOrDefault(false)
                        if (!alive) break
                    }
                    sseSessions.remove(sessionId)
                    updateSseCount()
                    session.close()
                }

                method == "POST" && path == "/messages" -> {
                    val sessionId = query["sessionId"].orEmpty()
                    val session = sseSessions[sessionId]
                    val req = runCatching { JSONObject(bodyStr) }.getOrNull()
                    if (req == null) {
                        writeResponse(output, 400, "Bad Request", "application/json", """{"error":"Invalid JSON"}""")
                        return
                    }
                    val resp = BoxMcpToolRouter.handleJsonRpc(req)
                    if (resp != null && session != null) {
                        session.sendEvent("message", resp.toString())
                    }
                    writeResponse(output, 202, "Accepted", "application/json", """{"status":"accepted"}""")
                }

                else -> writeResponse(output, 404, "Not Found", "application/json", """{"error":"Not found: $method $path"}""")
            }
        } catch (t: Throwable) {
            if (running.get()) {
                Log.d(TAG, "Client closed/error: ${t.message}")
            }
        } finally {
            if (!keepOpenForSse) {
                runCatching { socket.close() }
            }
        }
    }

    private fun updateSseCount() {
        _state.value = _state.value.copy(sseClients = sseSessions.size)
    }

    private fun readLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString(StandardCharsets.UTF_8.name())
            }
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, StandardCharsets.UTF_8)
            }
            baos.write(b)
            prev = b
        }
    }

    private fun readExact(input: BufferedInputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(buf, offset, length - offset)
            if (n <= 0) break
            offset += n
        }
        return if (offset == length) buf else buf.copyOf(offset)
    }

    private fun parseQuery(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return raw.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else {
                val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                k to v
            }
        }.toMap()
    }

    private fun writeCorsPreflight(out: OutputStream) {
        val resp = buildString {
            append("HTTP/1.1 204 No Content\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type, Authorization, Mcp-Session-Id\r\n")
            append("Content-Length: 0\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(resp.toByteArray(StandardCharsets.UTF_8))
        out.flush()
    }

    private fun writeResponse(
        out: OutputStream,
        status: Int,
        reason: String,
        contentType: String,
        body: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $contentType; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Expose-Headers: Mcp-Session-Id\r\n")
            extraHeaders.forEach { (k, v) -> append("$k: $v\r\n") }
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(StandardCharsets.UTF_8))
        if (bytes.isNotEmpty()) out.write(bytes)
        out.flush()
    }
}
