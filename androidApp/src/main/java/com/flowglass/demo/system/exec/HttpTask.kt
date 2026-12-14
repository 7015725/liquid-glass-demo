package com.flowglass.demo.system.exec

import com.flowglass.demo.system.log.DiagnosticChannel
import com.flowglass.demo.system.log.FlowLog
import com.flowglass.demo.system.log.HttpDirection
import com.flowglass.demo.system.log.HttpLogEntry
import kotlinx.coroutines.*
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.sync.Semaphore

internal object HttpTask {
    internal const val MAX_CONCURRENT_REQUESTS = 8
    private val workerThreads = AtomicInteger()
    private val cleanupThreads = AtomicInteger()
    private fun daemonThreads(prefix: String, counter: AtomicInteger) = ThreadFactory { task ->
        Thread(task, "$prefix-${counter.incrementAndGet()}").apply { isDaemon = true }
    }
    private val workerDispatcher = Executors.newFixedThreadPool(
        MAX_CONCURRENT_REQUESTS,
        daemonThreads("flowglass-http", workerThreads),
    ).asCoroutineDispatcher()
    private val cleanupDispatcher = Executors.newFixedThreadPool(
        MAX_CONCURRENT_REQUESTS,
        daemonThreads("flowglass-http-cleanup", cleanupThreads),
    ).asCoroutineDispatcher()
    private val workerScope = CoroutineScope(SupervisorJob() + workerDispatcher)
    private val cleanupScope = CoroutineScope(SupervisorJob() + cleanupDispatcher)
    private val requestSlots = Semaphore(MAX_CONCURRENT_REQUESTS)

    suspend fun run(
        spec: HttpRequestSpec,
        timeoutMs: Long = 15_000,
        connectionFactory: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    ): TaskOutcome {
        currentCoroutineContext().ensureActive()
        if (!requestSlots.tryAcquire()) {
            recordHttp(
                method = spec.method,
                url = spec.url,
                startedAt = System.nanoTime(),
                error = "HTTP 请求过多，请稍后重试",
            )
            return TaskOutcome(StepStatus.FAILURE, "HTTP 请求过多，请稍后重试")
        }
        val startedAt = System.nanoTime()
        var workerOwnsSlot = false
        try {
            return withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine { continuation ->
                    val active = AtomicReference<HttpURLConnection?>()
                    // The bounded blocking worker is detached from the caller so cancellation
                    // never waits for platform socket shutdown. Cleanup has its own bounded pool:
                    // saturated reads cannot starve disconnect() calls.
                    val worker = workerScope.launch(start = CoroutineStart.LAZY) {
                        try {
                            val result = request(spec, timeoutMs, startedAt, active, connectionFactory)
                            continuation.resumeWith(Result.success(result))
                        } catch (_: CancellationException) {
                            // Caller cancellation already completed the continuation.
                        } catch (error: Exception) {
                            continuation.resumeWith(Result.failure(error))
                        } finally {
                            active.getAndSet(null)?.let(::disconnectAsync)
                        }
                    }
                    workerOwnsSlot = true
                    worker.invokeOnCompletion { requestSlots.release() }
                    continuation.invokeOnCancellation {
                        val connection = active.getAndSet(null)
                        worker.cancel()
                        connection?.let(::disconnectAsync)
                    }
                    worker.start()
                }
            } ?: run {
                recordHttp(
                    method = spec.method,
                    url = spec.url,
                    startedAt = startedAt,
                    error = "HTTP 请求超时",
                )
                TaskOutcome(StepStatus.FAILURE, "HTTP 请求超时")
            }
        } finally {
            // A cancellation already present before the worker is created still releases the slot.
            if (!workerOwnsSlot) requestSlots.release()
        }
    }

    private fun disconnectAsync(connection: HttpURLConnection) {
        cleanupScope.launch { runCatching { connection.disconnect() } }
    }

    private suspend fun request(
        spec: HttpRequestSpec,
        timeoutMs: Long,
        startedAt: Long,
        active: AtomicReference<HttpURLConnection?>,
        connectionFactory: (URL) -> HttpURLConnection,
    ): TaskOutcome {
        var url = spec.url
        var method = spec.method
        var requestBody = spec.body
        var redirects = 0
        val visited = mutableSetOf<String>()
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                // URL.equals/hashCode may resolve DNS. A fragment is not sent to the server.
                val key = "$method ${url.toURI().normalize().toString().substringBefore('#')}"
                if (!visited.add(key)) {
                    recordHttp(method = method, url = url, startedAt = startedAt, error = "HTTP 重定向循环")
                    return TaskOutcome(StepStatus.FAILURE, "HTTP 重定向循环")
                }
                val connection = connectionFactory(url)
                active.set(connection)
                try {
                    currentCoroutineContext().ensureActive()
                    val remaining = timeoutMs - (System.nanoTime() - startedAt) / 1_000_000
                    if (remaining <= 0) throw SocketTimeoutException()
                    connection.connectTimeout = remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    connection.readTimeout = connection.connectTimeout
                    connection.instanceFollowRedirects = false
                    connection.requestMethod = method
                    connection.setRequestProperty("Accept-Encoding", "identity")
                    val reqHeaders = if (shouldCaptureHttpDetails()) {
                        buildMap {
                            put("Accept-Encoding", "identity")
                            if (requestBody != null) put("Content-Type", "text/plain; charset=UTF-8")
                        }
                    } else {
                        emptyMap()
                    }
                    requestBody?.let { body ->
                        val bytes = body.toByteArray(StandardCharsets.UTF_8)
                        require(bytes.size <= 1_048_576) { "参数格式不正确：期望 GET url / POST url 内容（内容最多 1 MiB）" }
                        connection.doOutput = true
                        connection.setRequestProperty("Content-Type", "text/plain; charset=UTF-8")
                        connection.setFixedLengthStreamingMode(bytes.size)
                        connection.outputStream.use { it.write(bytes) }
                    }
                    val status = connection.responseCode
                    if (status in listOf(301, 302, 303, 307, 308)) {
                        if (redirects == 5) {
                            recordHttp(
                                method = method,
                                url = url,
                                startedAt = startedAt,
                                statusCode = status,
                                error = "HTTP 重定向超过 5 次",
                            )
                            return TaskOutcome(StepStatus.FAILURE, "HTTP 重定向超过 5 次")
                        }
                        redirects++
                        val location = connection.getHeaderField("Location")?.trim()
                        if (location.isNullOrEmpty()) {
                            recordHttp(
                                method = method,
                                url = url,
                                startedAt = startedAt,
                                statusCode = status,
                                error = "HTTP 重定向缺少 Location",
                            )
                            return TaskOutcome(StepStatus.FAILURE, "HTTP 重定向缺少 Location")
                        }
                        val next = try { URL(url, location).also { it.toURI() } } catch (_: Exception) {
                            recordHttp(
                                method = method,
                                url = url,
                                startedAt = startedAt,
                                statusCode = status,
                                error = "HTTP 重定向地址无效",
                            )
                            return TaskOutcome(StepStatus.FAILURE, "HTTP 重定向地址无效")
                        }
                        if (next.protocol !in listOf("http", "https") || next.host.isBlank()) {
                            recordHttp(
                                method = method,
                                url = url,
                                startedAt = startedAt,
                                statusCode = status,
                                error = "HTTP 重定向仅支持有效的 http(s) 地址",
                            )
                            return TaskOutcome(StepStatus.FAILURE, "HTTP 重定向仅支持有效的 http(s) 地址")
                        }
                        if (url.protocol == "https" && next.protocol == "http") {
                            // Following this would send the request in clear text without the user asking for it.
                            recordHttp(
                                method = method,
                                url = url,
                                startedAt = startedAt,
                                statusCode = status,
                                error = "HTTPS 重定向不允许降级为 HTTP",
                            )
                            return TaskOutcome(StepStatus.FAILURE, "HTTPS 重定向不允许降级为 HTTP")
                        }
                        url = next
                        if (method == "POST" && status in listOf(301, 302, 303)) {
                            method = "GET"
                            requestBody = null
                        }
                        continue
                    }
                    val respHeaders = if (shouldCaptureHttpDetails()) {
                        extractResponseHeaders(connection)
                    } else {
                        emptyMap()
                    }
                    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                    val body = stream?.reader(StandardCharsets.UTF_8)?.use { reader ->
                        val chars = CharArray(200)
                        var count = 0
                        while (count < chars.size) {
                            currentCoroutineContext().ensureActive()
                            val read = reader.read(chars, count, chars.size - count)
                            if (read < 0) break
                            count += read
                        }
                        String(chars, 0, count)
                    }.orEmpty()
                    recordHttp(
                        method = method,
                        url = url,
                        startedAt = startedAt,
                        statusCode = status,
                        requestHeaders = reqHeaders,
                        responseHeaders = respHeaders,
                        requestBody = requestBody,
                        responseBody = body,
                    )
                    return TaskOutcome(
                        if (status in 200..299) StepStatus.SUCCESS else StepStatus.FAILURE,
                        "HTTP $status\n$body",
                        mapOf("http.body" to body, "http.status" to status),
                    )
                } finally {
                    active.compareAndSet(connection, null)
                    connection.disconnect()
                }
            }
        } catch (_: SocketTimeoutException) {
            recordHttp(method = method, url = url, startedAt = startedAt, error = "HTTP 请求超时")
            return TaskOutcome(StepStatus.FAILURE, "HTTP 请求超时")
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            recordHttp(
                method = method,
                url = url,
                startedAt = startedAt,
                error = error.message ?: error.javaClass.simpleName,
            )
            throw error
        }
    }

    private fun shouldCaptureHttpDetails(): Boolean =
        FlowLog.isChannelEnabled(DiagnosticChannel.HTTP) &&
            FlowLog.storeOrNull()?.settings?.httpLogIncludeBodyAndHeaders == true

    private fun recordHttp(
        method: String,
        url: URL,
        startedAt: Long,
        statusCode: Int? = null,
        requestHeaders: Map<String, String> = emptyMap(),
        responseHeaders: Map<String, String> = emptyMap(),
        requestBody: String? = null,
        responseBody: String? = null,
        error: String? = null,
    ) {
        if (!FlowLog.isChannelEnabled(DiagnosticChannel.HTTP)) return
        val includeDetails = FlowLog.storeOrNull()?.settings?.httpLogIncludeBodyAndHeaders == true
        val durationMs = ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(0L)
        FlowLog.http(
            HttpLogEntry(
                direction = HttpDirection.OUTBOUND,
                method = method,
                url = url.toString(),
                statusCode = statusCode,
                durationMs = durationMs,
                requestHeaders = if (includeDetails) requestHeaders else emptyMap(),
                responseHeaders = if (includeDetails) responseHeaders else emptyMap(),
                requestBody = if (includeDetails) requestBody else null,
                responseBody = if (includeDetails) responseBody else null,
                error = error,
            ),
        )
    }

    private fun extractResponseHeaders(connection: HttpURLConnection): Map<String, String> =
        runCatching {
            val raw = connection.headerFields ?: return emptyMap()
            buildMap {
                for ((key, values) in raw) {
                    if (!key.isNullOrBlank() && !values.isNullOrEmpty()) {
                        put(key, values.filterNotNull().joinToString(", "))
                    }
                }
            }
        }.getOrDefault(emptyMap())
}
