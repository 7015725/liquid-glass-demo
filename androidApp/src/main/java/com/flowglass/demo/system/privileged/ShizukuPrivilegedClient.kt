package com.flowglass.demo.system.privileged

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import java.io.DataInputStream
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

internal enum class ShizukuBackendState {
    NOT_INSTALLED,
    NOT_RUNNING,
    UNAUTHORIZED,
    CONNECTED,
}

/** Test seam around the static Shizuku API + package probing. */
internal interface ShizukuHost {
    fun isInstalled(): Boolean
    fun isBinderAlive(): Boolean
    fun isPermissionGranted(): Boolean
    fun bind(serviceClass: Class<*>, connection: ServiceConnection): Boolean
    fun unbind(connection: ServiceConnection)
    fun addBinderDeadListener(listener: () -> Unit)
    fun requestPermission(permissionCode: Int) {}
    fun close() {}
}

internal class RealShizukuHost(private val appContext: Context?) : ShizukuHost {
    private val serviceArgs = AtomicReference<Shizuku.UserServiceArgs?>(null)
    private var deadListener: Shizuku.OnBinderDeadListener? = null

    override fun isInstalled(): Boolean {
        val context = appContext ?: return false
        return runCatching {
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        }.getOrDefault(false)
    }

    override fun isBinderAlive(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    override fun isPermissionGranted(): Boolean = runCatching {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    override fun bind(serviceClass: Class<*>, connection: ServiceConnection): Boolean {
        val context = appContext ?: return false
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
        }.getOrDefault(1)
        val debuggable = runCatching {
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        }.getOrDefault(false)
        val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, serviceClass.name))
            .daemon(false)
            .tag(SERVICE_TAG)
            .processNameSuffix("privileged")
            .debuggable(debuggable)
            .version(version)
        serviceArgs.set(args)
        return runCatching {
            Shizuku.bindUserService(args, connection)
            true
        }.getOrDefault(false)
    }

    override fun unbind(connection: ServiceConnection) {
        val args = serviceArgs.get() ?: return
        runCatching { Shizuku.unbindUserService(args, connection, true) }
    }

    override fun addBinderDeadListener(listener: () -> Unit) {
        val wrapper = Shizuku.OnBinderDeadListener { listener() }
        deadListener = wrapper
        runCatching { Shizuku.addBinderDeadListener(wrapper) }
    }

    override fun requestPermission(permissionCode: Int) {
        runCatching { Shizuku.requestPermission(permissionCode) }
    }

    override fun close() {
        deadListener?.let { listener ->
            runCatching { Shizuku.removeBinderDeadListener(listener) }
        }
        deadListener = null
    }

    companion object {
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        const val SERVICE_TAG = "flowglass_privileged_user_service"
    }
}

/**
 * [PrivilegedBackend] backed by a Shizuku UserService process (`shell` uid 2000 or root).
 * Handles permission/binder gating, UserService binding, binder-death cleanup, per-call timeouts
 * and a consecutive-failure circuit breaker, mirroring [AppProcessPrivilegedClient] semantics.
 */
internal class ShizukuPrivilegedClient(
    private val host: ShizukuHost,
    private val serviceFactory: (IBinder) -> IPrivilegedUserService = { IPrivilegedUserService.Stub.asInterface(it) },
    private val serviceClass: Class<*> = ShizukuPrivilegedUserService::class.java,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val bindTimeoutMs: Long = 4_000L,
    private val cooldownMs: Long = 60_000L,
    private val maxConsecutiveFailures: Int = 2,
) : PrivilegedBackend {

    private val mutex = Mutex()
    @Volatile private var service: IPrivilegedUserService? = null
    @Volatile private var connecting: CompletableDeferred<IPrivilegedUserService?>? = null
    private var consecutiveFailures = 0
    private var cooldownUntilMs = 0L

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val ready = binder?.takeIf { runCatching { it.pingBinder() }.getOrDefault(false) }
                ?.let { runCatching { serviceFactory(it) }.getOrNull() }
            if (ready != null) service = ready
            connecting?.complete(ready)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            connecting?.complete(null)
        }
    }

    init {
        runCatching { host.addBinderDeadListener { onBinderDead() } }
    }

    fun state(): ShizukuBackendState {
        if (host.isBinderAlive()) {
            return if (host.isPermissionGranted()) ShizukuBackendState.CONNECTED else ShizukuBackendState.UNAUTHORIZED
        }
        return if (host.isInstalled()) ShizukuBackendState.NOT_RUNNING else ShizukuBackendState.NOT_INSTALLED
    }

    fun isReady(): Boolean = state() == ShizukuBackendState.CONNECTED

    fun requestPermission(code: Int = 1001) {
        host.requestPermission(code)
    }

    private fun onBinderDead() {
        service = null
        connecting?.complete(null)
    }

    private suspend fun <T> withService(
        timeoutMs: Long,
        forceRetry: Boolean,
        block: (IPrivilegedUserService) -> PrivilegedResult<T>,
    ): PrivilegedResult<T> = mutex.withLock {
        val connected = when (val ensured = ensureServiceLocked(forceRetry, timeoutMs)) {
            is PrivilegedResult.Ok -> ensured.value
            is PrivilegedResult.Unsupported -> return@withLock ensured
            is PrivilegedResult.Failed -> return@withLock ensured
        }
        try {
            val result = block(connected)
            if (result is PrivilegedResult.Ok) {
                consecutiveFailures = 0
                cooldownUntilMs = 0L
            }
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            invalidateServiceLocked()
            recordFailure()
            PrivilegedResult.Failed("Shizuku 调用失败：${error.message ?: error.javaClass.simpleName}")
        }
    }

    private suspend fun ensureServiceLocked(
        forceRetry: Boolean,
        timeoutMs: Long,
    ): PrivilegedResult<IPrivilegedUserService> {
        if (!host.isBinderAlive()) {
            return PrivilegedResult.Unsupported(
                if (host.isInstalled()) "Shizuku 服务未启动" else "未安装 Shizuku",
            )
        }
        if (!host.isPermissionGranted()) {
            return PrivilegedResult.Unsupported("Shizuku 未授权")
        }
        val existing = service
        if (existing != null && runCatching { existing.asBinder().pingBinder() }.getOrDefault(false)) {
            return PrivilegedResult.Ok(existing)
        }
        val now = clockMs()
        if (!forceRetry && now < cooldownUntilMs) {
            return PrivilegedResult.Failed("Shizuku 通道熔断冷却中，请稍后重试")
        }
        if (forceRetry) {
            consecutiveFailures = 0
            cooldownUntilMs = 0L
        }

        val deferred = CompletableDeferred<IPrivilegedUserService?>()
        connecting?.complete(null)
        connecting = deferred
        val bound = runCatching { host.bind(serviceClass, connection) }.getOrDefault(false)
        if (!bound) {
            connecting = null
            recordFailure()
            return PrivilegedResult.Failed("Shizuku bindUserService 失败")
        }
        val connected = withTimeoutOrNull(timeoutMs.coerceAtLeast(200L)) { deferred.await() }
        connecting = null
        if (connected == null) {
            runCatching { host.unbind(connection) }
            recordFailure()
            return PrivilegedResult.Failed("Shizuku UserService 连接超时（${timeoutMs}ms）")
        }
        service = connected
        consecutiveFailures = 0
        cooldownUntilMs = 0L
        return PrivilegedResult.Ok(connected)
    }

    private fun invalidateServiceLocked() {
        service = null
        runCatching { host.unbind(connection) }
    }

    private fun recordFailure() {
        consecutiveFailures++
        if (consecutiveFailures >= maxConsecutiveFailures) {
            cooldownUntilMs = clockMs() + cooldownMs
        }
    }

    override suspend fun ping(forceRetry: Boolean, timeoutMs: Long): PrivilegedResult<DaemonInfo> =
        withService(timeoutMs, forceRetry) { svc ->
            val info = ShizukuWire.decodeDaemonInfo(svc.ping())
                ?: return@withService PrivilegedResult.Failed("Shizuku 握手数据无效")
            PrivilegedResult.Ok(info)
        }

    override suspend fun captureScreen(
        format: CaptureFormat,
        region: CaptureRegion?,
        timeoutMs: Long,
    ): PrivilegedResult<CapturedFrame> = captureScreen(CaptureSpec(format, region), timeoutMs)

    override suspend fun captureScreen(
        spec: CaptureSpec,
        timeoutMs: Long,
    ): PrivilegedResult<CapturedFrame> = withService(timeoutMs, forceRetry = false) { svc ->
        val region = spec.region
        val scaleDiv = if (spec.scaleDiv in setOf(1, 2, 4)) spec.scaleDiv else 1
        val maxAgeMs = spec.maxAgeMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val pfd = svc.captureScreen(
            spec.format.wireCode,
            if (region != null) 1 else 0,
            region?.left ?: 0,
            region?.top ?: 0,
            region?.right ?: 0,
            region?.bottom ?: 0,
            scaleDiv,
            maxAgeMs,
        )
        val stream = runCatching { ParcelFileDescriptor.AutoCloseInputStream(pfd) }.getOrNull()
            ?: return@withService PrivilegedResult.Failed("Shizuku 截屏未返回可读管道")
        DataInputStream(stream).use { input ->
            ShizukuWire.readCapture(input)
        }
    }

    override suspend fun tap(x: Float, y: Float, durationMs: Long, timeoutMs: Long): PrivilegedResult<Unit> =
        withService(timeoutMs, false) { svc ->
            svc.tap(x, y, durationMs.coerceIn(10L, 10_000L))
            PrivilegedResult.Ok(Unit)
        }

    override suspend fun swipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long,
        timeoutMs: Long,
    ): PrivilegedResult<Unit> = withService(timeoutMs, false) { svc ->
        svc.swipe(startX, startY, endX, endY, durationMs.coerceIn(50L, 10_000L))
        PrivilegedResult.Ok(Unit)
    }

    override suspend fun injectKey(
        mode: KeyInjectMode,
        keyCode: Int,
        secondKeyCode: Int,
        timeoutMs: Long,
    ): PrivilegedResult<Unit> = withService(timeoutMs, false) { svc ->
        svc.injectKey(mode.wireCode, keyCode, secondKeyCode)
        PrivilegedResult.Ok(Unit)
    }

    override suspend fun getClipboard(timeoutMs: Long): PrivilegedResult<String?> =
        withService(timeoutMs, false) { svc ->
            PrivilegedResult.Ok(svc.clipboard)
        }

    override suspend fun setClipboard(text: String, timeoutMs: Long): PrivilegedResult<Unit> =
        withService(timeoutMs, false) { svc ->
            svc.setClipboard(text)
            PrivilegedResult.Ok(Unit)
        }

    override suspend fun getTopActivity(timeoutMs: Long): PrivilegedResult<TopActivityInfo?> =
        withService(timeoutMs, false) { svc ->
            PrivilegedResult.Ok(ShizukuWire.decodeTopActivity(svc.topActivity))
        }

    override suspend fun forceStopPackage(
        packageName: String,
        userId: Int,
        timeoutMs: Long,
    ): PrivilegedResult<Unit> = withService(timeoutMs, false) { svc ->
        if (svc.forceStopPackage(packageName, userId)) {
            PrivilegedResult.Ok(Unit)
        } else {
            PrivilegedResult.Failed("Shizuku forceStopPackage 返回失败：$packageName@$userId")
        }
    }

    override suspend fun close() {
        mutex.withLock {
            val current = service
            service = null
            if (current != null) {
                runCatching { current.destroy() }
            }
            runCatching { host.unbind(connection) }
            runCatching { host.close() }
        }
    }
}
