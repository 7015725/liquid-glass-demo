package com.flowglass.demo.system.trigger

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.flowglass.demo.system.log.DiagnosticChannel
import com.flowglass.demo.system.log.FlowLog
import com.flowglass.demo.system.log.HttpDirection
import com.flowglass.demo.system.log.HttpLogEntry
import com.flowglass.engine.trigger.DEFAULT_HTTP_TRIGGER_PORT
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerSource
import com.flowglass.engine.trigger.TriggerTypes
import com.flowglass.engine.trigger.httpListenerPort
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Small loopback-first HTTP listener for the HTTP request trigger. It is deliberately not a
 * general-purpose web server: one request per connection, a 64 KiB body cap and a per-client
 * request budget keep a LAN exposure from becoming an unbounded parser. The entry is open by
 * design; access control is the user's bind choice, not a token.
 */
internal class HttpTriggerServer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val emit: (TriggerEvent) -> Unit,
    private val rules: () -> List<TriggerRule>,
    private val onFailure: (String, Throwable?) -> Unit = { _, _ -> },
) {
    private data class Config(val port: Int, val lan: Boolean)
    private class Running(
        val socket: ServerSocket,
        val job: Job,
    )

    private val syncLock = Any()
    private val servers = ConcurrentHashMap<Int, Running>()
    private val concurrency = Semaphore(MAX_CONCURRENT_CONNECTIONS)
    private val rate = mutableMapOf<String, ArrayDeque<Long>>()

    fun sync() = synchronized(syncLock) {
        val configs = linkedMapOf<Int, Config>()
        for (rule in rules()) {
            for (trigger in rule.triggers) {
                if (!trigger.enabled || trigger.typeId != TriggerTypes.HTTP_REQUEST) continue
                // Preserve the listener fallback; a malformed explicit port cannot match a rule.
                val port = trigger.httpListenerPort() ?: DEFAULT_HTTP_TRIGGER_PORT
                val lan = trigger.params["bind"]?.toString()?.trim('"') == "lan"
                val current = configs[port]
                configs[port] = if (current == null) {
                    Config(port, lan)
                } else {
                    current.copy(lan = current.lan || lan)
                }
            }
        }

        for ((port, running) in servers.toList()) {
            val next = configs[port]
            if (next == null) {
                close(running)
                servers.remove(port)
            } else if (next.lan != running.socket.inetAddress.isAnyLocalAddress) {
                close(running)
                servers.remove(port)
                start(next)
            }
        }
        for ((port, config) in configs) {
            if (!servers.containsKey(port)) start(config)
        }
    }

    fun stop() = synchronized(syncLock) {
        servers.values.toList().forEach(::close)
        servers.clear()
        synchronized(rate) { rate.clear() }
    }

    private fun start(config: Config) {
        if (config.lan && Build.VERSION.SDK_INT >= 37 &&
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "LAN bind rejected: ACCESS_LOCAL_NETWORK not granted")
            onFailure("HTTP 触发器未获本地网络权限，无法绑定局域网端口", null)
            return
        }
        val socket = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(
                    InetSocketAddress(
                        if (config.lan) InetAddress.getByName("0.0.0.0")
                        else InetAddress.getByName("127.0.0.1"),
                        config.port,
                    ),
                    16,
                )
                soTimeout = ACCEPT_TIMEOUT_MS
            }
        } catch (error: Throwable) {
            Log.w(TAG, "cannot bind HTTP trigger port ${config.port}: ${error.message}")
            onFailure("HTTP 触发器端口 ${config.port} 绑定失败", error)
            return
        }
        val running = Running(
            socket = socket,
            job = scope.launch(Dispatchers.IO) { acceptLoop(socket, config.port) },
        )
        servers[config.port] = running
    }

    private fun close(running: Running) {
        running.job.cancel()
        runCatching { running.socket.close() }
    }

    private fun acceptLoop(socket: ServerSocket, port: Int) {
        while (scope.isActive && !socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: IOException) {
                continue
            }
            if (!concurrency.tryAcquire()) {
                Log.w(TAG, "HTTP connection rejected: concurrency limit reached on port $port")
                runCatching { client.close() }
                continue
            }
            scope.launch(Dispatchers.IO) {
                try {
                    client.use { serve(it, port) }
                } catch (error: Throwable) {
                    Log.w(TAG, "HTTP request failed: ${error.message}")
                } finally {
                    concurrency.release()
                }
            }
        }
    }

    private fun serve(client: Socket, port: Int) {
        val startedNanos = System.nanoTime()
        client.soTimeout = READ_TIMEOUT_MS
        val input = BufferedInputStream(client.getInputStream())
        val output = BufferedOutputStream(client.getOutputStream())
        val remote = client.inetAddress?.hostAddress ?: "local"
        val fallbackUrl = "http://127.0.0.1:${client.localPort}/"
        if (servers[port] == null) {
            respond(output, 503, "listener stopped")
            recordInboundHttp(
                method = "UNKNOWN",
                url = fallbackUrl,
                statusCode = 503,
                startedNanos = startedNanos,
                responseBody = "listener stopped",
                error = "listener stopped (remote=$remote)",
            )
            return
        }
        if (!allowClient(remote)) {
            respond(output, 429, "too many requests")
            recordInboundHttp(
                method = "UNKNOWN",
                url = fallbackUrl,
                statusCode = 429,
                startedNanos = startedNanos,
                responseBody = "too many requests",
                error = "too many requests (remote=$remote)",
            )
            return
        }
        val request = readRequest(input)
        if (request == null) {
            respond(output, 400, "bad request")
            recordInboundHttp(
                method = "UNKNOWN",
                url = fallbackUrl,
                statusCode = 400,
                startedNanos = startedNanos,
                responseBody = "bad request",
                error = "bad request (remote=$remote)",
            )
            return
        }
        val hostHeader = request.headers["host"]?.takeIf { it.isNotBlank() } ?: "127.0.0.1:${client.localPort}"
        val target = if (request.query.isEmpty()) request.path else "${request.path}?${request.query}"
        val requestUrl = "http://$hostHeader$target"
        if (request.method !in ALLOWED_METHODS) {
            respond(output, 405, "method not allowed")
            recordInboundHttp(
                method = request.method,
                url = requestUrl,
                statusCode = 405,
                startedNanos = startedNanos,
                requestHeaders = request.headers,
                requestBody = request.body.ifEmpty { null },
                responseBody = "method not allowed",
            )
            return
        }
        emit(request.toEvent(client.localPort, client.inetAddress?.hostAddress.orEmpty()))
        respond(output, 202, "accepted")
        recordInboundHttp(
            method = request.method,
            url = requestUrl,
            statusCode = 202,
            startedNanos = startedNanos,
            requestHeaders = request.headers,
            requestBody = request.body.ifEmpty { null },
            responseBody = "accepted",
        )
    }

    private fun recordInboundHttp(
        method: String,
        url: String,
        statusCode: Int?,
        startedNanos: Long,
        requestHeaders: Map<String, String> = emptyMap(),
        requestBody: String? = null,
        responseBody: String? = null,
        error: String? = null,
    ) {
        if (!FlowLog.isChannelEnabled(DiagnosticChannel.HTTP)) return
        val includeDetails = FlowLog.storeOrNull()?.settings?.httpLogIncludeBodyAndHeaders == true
        val durationMs = ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0L)
        FlowLog.http(
            HttpLogEntry(
                direction = HttpDirection.INBOUND,
                method = method,
                url = url,
                statusCode = statusCode,
                durationMs = durationMs,
                requestHeaders = if (includeDetails) requestHeaders else emptyMap(),
                requestBody = if (includeDetails) requestBody else null,
                responseBody = if (includeDetails) responseBody else null,
                error = error,
            ),
        )
    }

    private fun allowClient(key: String): Boolean {
        val now = System.nanoTime()
        val windowNanos = RATE_WINDOW_MS * 1_000_000L
        synchronized(rate) {
            if (rate.size >= MAX_RATE_KEYS && key !in rate) {
                val iter = rate.entries.iterator()
                while (iter.hasNext()) {
                    val window = iter.next().value
                    while (window.isNotEmpty() && now - window.first() >= windowNanos) window.removeFirst()
                    if (window.isEmpty()) iter.remove()
                }
                if (rate.size >= MAX_RATE_KEYS) {
                    rate.entries.minByOrNull { it.value.lastOrNull() ?: 0L }?.key?.let { rate.remove(it) }
                }
            }
            val window = rate.getOrPut(key) { ArrayDeque() }
            while (window.isNotEmpty() && now - window.first() >= windowNanos) window.removeFirst()
            if (window.size >= RATE_MAX) return false
            window.addLast(now)
            return true
        }
    }

    internal data class Request(
        val method: String,
        val path: String,
        val query: String,
        val body: String,
        val headers: Map<String, String> = emptyMap(),
    ) {
        fun toEvent(localPort: Int, remoteAddress: String) = TriggerEvent(
            kind = TriggerKinds.HTTP_REQUEST,
            source = TriggerSource.HTTP,
            atEpochMs = System.currentTimeMillis(),
            httpLocalPort = localPort,
            data = mapOf(
                "http.method" to method,
                "http.path" to path,
                "http.query" to query,
                "http.body" to body,
                "http.remote" to remoteAddress,
            ),
        )
    }

    private fun readRequest(input: BufferedInputStream): Request? {
        val requestLine = readLine(input, MAX_LINE_BYTES) ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        val target = parts[1]
        val query = target.substringAfter('?', "")
        val path = target.substringBefore('?')
        if (path.length > MAX_LINE_BYTES) return null

        val headers = mutableMapOf<String, String>()
        var total = requestLine.length
        while (true) {
            val line = readLine(input, MAX_LINE_BYTES) ?: return null
            if (line.isEmpty()) break
            total += line.length
            if (total > MAX_HEADER_BYTES) return null
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }

        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength < 0 || contentLength > MAX_BODY_BYTES) return null
        val bodyBytes = ByteArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val read = input.read(bodyBytes, offset, contentLength - offset)
            if (read <= 0) return null
            offset += read
        }
        val body = String(bodyBytes, StandardCharsets.UTF_8)
        return Request(method, path, query, body, headers)
    }

    private fun readLine(input: BufferedInputStream, max: Int): String? {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            val value = input.read()
            if (value < 0) return if (bytes.size() == 0) null else bytes.toString("UTF-8")
            if (value == '\n'.code) break
            if (value != '\r'.code) bytes.write(value)
            if (bytes.size() > max) return null
        }
        return bytes.toString("UTF-8")
    }

    private fun respond(output: BufferedOutputStream, status: Int, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val reason = when (status) {
            202 -> "Accepted"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            405 -> "Method Not Allowed"
            413 -> "Payload Too Large"
            429 -> "Too Many Requests"
            503 -> "Service Unavailable"
            else -> "OK"
        }
        val head = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(head.toByteArray(StandardCharsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    private companion object {
        const val TAG = "FlowHttpTrigger"

        const val ACCEPT_TIMEOUT_MS = 1_000
        const val READ_TIMEOUT_MS = 3_000
        const val MAX_LINE_BYTES = 8 * 1024
        const val MAX_HEADER_BYTES = 16 * 1024
        const val MAX_BODY_BYTES = 64 * 1024
        const val RATE_MAX = 60
        const val RATE_WINDOW_MS = 60_000L
        const val MAX_CONCURRENT_CONNECTIONS = 8
        const val MAX_RATE_KEYS = 256
        val ALLOWED_METHODS = setOf("GET", "POST", "PUT")
    }
}