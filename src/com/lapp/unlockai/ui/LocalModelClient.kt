package com.lapp.unlockai.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import org.json.JSONObject
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class LocalModelClient(context: Context) {

    enum class ConnectionState {
        DISCONNECTED,
        CONNECTING,
        CONNECTED,
        FAILED
    }

    interface Callback {
        fun onSuccess(reply: String, elapsedMs: Long)
        fun onError(message: String, elapsedMs: Long)
    }

    private data class PendingRequest(
        val mode: String,
        val promptTemplate: String,
        val userText: String,
        val adapter: String,
        val startMs: Long,
        val callback: Callback
    )

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val lock = Any()

    private data class TxCodes(
        val summarizeOnDevice: Int = TX_SUMMARIZE_ON_DEVICE,
        val observerOnNext: Int = OBS_TX_ON_NEXT,
        val observerOnError: Int = OBS_TX_ON_ERROR,
        val observerOnComplete: Int = OBS_TX_ON_COMPLETE
    )

    private var serviceBinder: IBinder? = null
    private var isBound = false
    private var connectionState = ConnectionState.DISCONNECTED
    private var stateListener: ((ConnectionState, String?) -> Unit)? = null
    private var pendingRequest: PendingRequest? = null
    private var activeErrorAbort: ((String) -> Unit)? = null
    private var bindTimeoutRunnable: Runnable? = null
    @Volatile
    private var cachedTxCodes: TxCodes? = null

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val reqToRun: PendingRequest?
            synchronized(lock) {
                cancelBindTimeoutLocked()
                serviceBinder = service
                connectionState = if (service != null) {
                    ConnectionState.CONNECTED
                } else {
                    ConnectionState.FAILED
                }
                reqToRun = if (service != null) pendingRequest.also { pendingRequest = null } else null
            }
            notifyState(
                if (service != null) ConnectionState.CONNECTED else ConnectionState.FAILED,
                if (service != null) null else "服务连接返回空对象"
            )
            if (reqToRun != null && service != null) {
                dispatchToBinder(service, reqToRun)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            handleServiceLost(
                newState = ConnectionState.DISCONNECTED,
                stateReason = "服务连接已断开",
                errorMsg = "三星语音摘要服务已断开连接，请重试（若仍失败可在系统应用管理中强行停止 SamsungIntelliVoiceServices 后重试）。"
            )
        }

        override fun onBindingDied(name: ComponentName?) {
            handleServiceLost(
                newState = ConnectionState.FAILED,
                stateReason = "三星语音桥接服务已重启或中止",
                errorMsg = "三星语音摘要服务已中止或重启，已解除等待，请重试。"
            )
        }
    }

    private fun handleServiceLost(
        newState: ConnectionState,
        stateReason: String,
        errorMsg: String
    ) {
        val pending: PendingRequest?
        val abort: ((String) -> Unit)?
        synchronized(lock) {
            cancelBindTimeoutLocked()
            serviceBinder = null
            connectionState = newState
            pending = pendingRequest
            pendingRequest = null
            abort = activeErrorAbort
            activeErrorAbort = null
            if (isBound) {
                try {
                    appContext.unbindService(serviceConnection)
                } catch (_: Throwable) {
                }
                isBound = false
            }
        }
        notifyState(newState, stateReason)
        if (pending != null) {
            val elapsed = SystemClock.elapsedRealtime() - pending.startMs
            mainHandler.post { pending.callback.onError(errorMsg, elapsed) }
        }
        abort?.invoke(errorMsg)
    }

    fun bind(onStateChanged: (ConnectionState, String?) -> Unit) {
        synchronized(lock) {
            stateListener = onStateChanged
            val current = serviceBinder
            if (current != null && current.isBinderAlive) {
                connectionState = ConnectionState.CONNECTED
                notifyState(ConnectionState.CONNECTED, null)
                return
            }
            if (connectionState == ConnectionState.CONNECTING) {
                notifyState(ConnectionState.CONNECTING, null)
                return
            }
            startBindLocked()
        }
    }

    fun unbind() {
        val hadPending: PendingRequest?
        val abort: ((String) -> Unit)?
        synchronized(lock) {
            cancelBindTimeoutLocked()
            hadPending = pendingRequest
            pendingRequest = null
            abort = activeErrorAbort
            activeErrorAbort = null
            stateListener = null
            serviceBinder = null
            connectionState = ConnectionState.DISCONNECTED
            if (isBound) {
                try {
                    appContext.unbindService(serviceConnection)
                } catch (_: Throwable) {
                }
                isBound = false
            }
        }
        if (hadPending != null) {
            val elapsed = SystemClock.elapsedRealtime() - hadPending.startMs
            mainHandler.post {
                hadPending.callback.onError("页面已关闭，取消等待模型响应。", elapsed)
            }
        }
        abort?.invoke("页面已关闭，取消等待模型响应。")
        executor.shutdownNow()
    }

    fun infer(
        mode: String,
        promptTemplate: String,
        userText: String,
        adapter: String = DEFAULT_ADAPTER,
        callback: Callback
    ) {
        val startMs = SystemClock.elapsedRealtime()
        val req = PendingRequest(mode, promptTemplate, userText, adapter, startMs, callback)

        val aliveBinder: IBinder?
        synchronized(lock) {
            val b = serviceBinder
            if (b != null && b.isBinderAlive) {
                aliveBinder = b
            } else {
                aliveBinder = null
                serviceBinder = null
                pendingRequest?.let { old ->
                    val oldElapsed = SystemClock.elapsedRealtime() - old.startMs
                    mainHandler.post { old.callback.onError("已被新的请求覆盖。", oldElapsed) }
                }
                pendingRequest = req
                startBindLocked()
            }
        }

        if (aliveBinder != null) {
            dispatchToBinder(aliveBinder, req)
        }
    }

    private fun startBindLocked() {
        connectionState = ConnectionState.CONNECTING
        notifyState(ConnectionState.CONNECTING, null)
        cancelBindTimeoutLocked()

        val intent = Intent(SERVICE_ACTION).apply {
            setPackage(SERVICE_PACKAGE)
        }
        val ok = try {
            appContext.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        } catch (t: Throwable) {
            connectionState = ConnectionState.FAILED
            val msg = "无法绑定三星外部摘要服务：${t.message ?: t.javaClass.simpleName}"
            notifyState(ConnectionState.FAILED, msg)
            failPendingLocked(msg)
            return
        }

        if (!ok) {
            connectionState = ConnectionState.FAILED
            val msg = "未能连上 SamsungIntelliVoiceServices，请检查系统服务是否被禁用。"
            notifyState(ConnectionState.FAILED, msg)
            failPendingLocked(msg)
            return
        }

        isBound = true
        val timeout = Runnable {
            val timedOutReq: PendingRequest?
            synchronized(lock) {
                if (serviceBinder != null && serviceBinder!!.isBinderAlive) {
                    return@Runnable
                }
                connectionState = ConnectionState.FAILED
                timedOutReq = pendingRequest
                pendingRequest = null
            }
            val msg = "连接三星摘要服务超时，请在应用管理中强行停止 SamsungIntelliVoiceServices 后重试。"
            notifyState(ConnectionState.FAILED, msg)
            if (timedOutReq != null) {
                val elapsed = SystemClock.elapsedRealtime() - timedOutReq.startMs
                timedOutReq.callback.onError(msg, elapsed)
            }
        }
        bindTimeoutRunnable = timeout
        mainHandler.postDelayed(timeout, BIND_TIMEOUT_MS)
    }

    private fun cancelBindTimeoutLocked() {
        bindTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        bindTimeoutRunnable = null
    }

    private fun failPendingLocked(reason: String) {
        val req = pendingRequest ?: return
        pendingRequest = null
        val elapsed = SystemClock.elapsedRealtime() - req.startMs
        mainHandler.post { req.callback.onError(reason, elapsed) }
    }

    private fun notifyState(state: ConnectionState, reason: String?) {
        val listener = synchronized(lock) { stateListener } ?: return
        mainHandler.post { listener.invoke(state, reason) }
    }

    private fun dispatchToBinder(binder: IBinder, req: PendingRequest) {
        executor.execute {
            val delivered = AtomicBoolean(false)
            val contentLock = Any()
            val contentBuf = StringBuilder()

            val timeoutRunnable = Runnable {
                if (delivered.compareAndSet(false, true)) {
                    synchronized(lock) { activeErrorAbort = null }
                    val elapsed = SystemClock.elapsedRealtime() - req.startMs
                    mainHandler.post {
                        req.callback.onError(
                            "端侧 1B 模型推理超时（超过 45 秒未返回），请缩短输入或稍后重试。",
                            elapsed
                        )
                    }
                }
            }
            mainHandler.postDelayed(timeoutRunnable, INFER_TIMEOUT_MS)

            fun deliverSuccess(text: String) {
                if (delivered.compareAndSet(false, true)) {
                    synchronized(lock) { activeErrorAbort = null }
                    mainHandler.removeCallbacks(timeoutRunnable)
                    val elapsed = SystemClock.elapsedRealtime() - req.startMs
                    mainHandler.post { req.callback.onSuccess(text, elapsed) }
                }
            }

            fun deliverError(msg: String) {
                if (delivered.compareAndSet(false, true)) {
                    synchronized(lock) { activeErrorAbort = null }
                    mainHandler.removeCallbacks(timeoutRunnable)
                    val elapsed = SystemClock.elapsedRealtime() - req.startMs
                    mainHandler.post { req.callback.onError(msg, elapsed) }
                }
            }

            val stillAlive = synchronized(lock) {
                if (serviceBinder !== binder) {
                    false
                } else {
                    activeErrorAbort = { reason -> deliverError(reason) }
                    true
                }
            }
            if (!stillAlive) {
                deliverError("服务连接已断开，请重试。")
                return@execute
            }

            val txCodes = resolveTransactionCodes()

            val observer = object : Binder() {
                override fun onTransact(
                    code: Int,
                    data: Parcel,
                    reply: Parcel?,
                    flags: Int
                ): Boolean {
                    when (code) {
                        txCodes.observerOnNext -> {
                            data.enforceInterface(OBSERVER_DESCRIPTOR)
                            val count = data.readInt()
                            if (count > 0) {
                                synchronized(contentLock) {
                                    for (i in 0 until count) {
                                        if (data.readInt() != 0) {
                                            val bundle = Bundle.CREATOR.createFromParcel(data)
                                            val chunk = bundle.getString("content")
                                            if (!chunk.isNullOrEmpty()) {
                                                contentBuf.append(chunk)
                                            }
                                        }
                                    }
                                }
                            }
                            reply?.writeNoException()
                            return true
                        }

                        txCodes.observerOnError -> {
                            data.enforceInterface(OBSERVER_DESCRIPTOR)
                            val errBundle = if (data.readInt() != 0) {
                                Bundle.CREATOR.createFromParcel(data)
                            } else {
                                null
                            }
                            reply?.writeNoException()
                            val errCode = errBundle?.getInt("error_code", -1) ?: -1
                            val errMsg = errBundle?.getString("error_message").orEmpty()
                            deliverError(formatFriendlyError(errCode, errMsg))
                            return true
                        }

                        txCodes.observerOnComplete -> {
                            data.enforceInterface(OBSERVER_DESCRIPTOR)
                            reply?.writeNoException()
                            val text = synchronized(contentLock) { contentBuf.toString().trim() }
                            if (text.isEmpty()) {
                                deliverError("1B 模型返回了空内容，请换一段文本或调整提示词后再试。")
                            } else {
                                deliverSuccess(text)
                            }
                            return true
                        }
                    }
                    return super.onTransact(code, data, reply, flags)
                }
            }

            val jsonPayload = JSONObject()
                .put("mode", req.mode)
                .put("promptTemplate", req.promptTemplate)
                .put("text", req.userText)
                .put("adapter", req.adapter)
                .toString()
            val taggedInput = PLAYGROUND_MARKER + jsonPayload

            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(SERVICE_DESCRIPTOR)
                val headers = linkedMapOf(
                    "request-type" to "ONDEVICE",
                    "package-name" to appContext.packageName
                )
                data.writeInt(headers.size)
                for ((k, v) in headers) {
                    data.writeString(k)
                    data.writeString(v)
                }
                data.writeString(taggedInput)
                data.writeString(TASK_TYPE_ACTION_POINT)
                data.writeStrongBinder(observer)
                data.writeInt(0)

                val ok = binder.transact(txCodes.summarizeOnDevice, data, reply, 0)
                if (!ok) {
                    deliverError("发送请求至三星摘要服务失败（transact 返回 false）。")
                    return@execute
                }
                reply.readException()
            } catch (t: Throwable) {
                deliverError("跨进程调用 1B 模型异常：${t.message ?: t.javaClass.simpleName}")
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }

    /**
     * 通过系统目标包加载 AIDL Stub/Proxy 并用虚拟 Recording IBinder 探测真实交易编号，
     * 即使系统版本更新后 R8 混淆了方法名或重排了交易号也能自动适配；失败时回退已知编号。
     */
    private fun resolveTransactionCodes(): TxCodes {
        cachedTxCodes?.let { return it }
        val resolved = try {
            val pkgCtx = appContext.createPackageContext(
                SERVICE_PACKAGE,
                Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY
            )
            val remoteCl = pkgCtx.classLoader
            val serviceIface = Class.forName(SERVICE_DESCRIPTOR, false, remoteCl)
            val serviceStub = Class.forName("$SERVICE_DESCRIPTOR\$Stub", false, remoteCl)
            val observerIface = Class.forName(OBSERVER_DESCRIPTOR, false, remoteCl)
            val observerStub = Class.forName("$OBSERVER_DESCRIPTOR\$Stub", false, remoteCl)

            val dummyObserverBinder = Binder()
            val dummyObserver = Proxy.newProxyInstance(
                remoteCl,
                arrayOf(observerIface)
            ) { _, method, _ ->
                if (method.name == "asBinder") dummyObserverBinder else null
            }

            val summarizeMatches: (java.lang.reflect.Method) -> Boolean = { m ->
                val p = m.parameterTypes
                p.size == 5 &&
                    Map::class.java.isAssignableFrom(p[0]) &&
                    p[1] == String::class.java &&
                    p[2] == String::class.java &&
                    observerIface.isAssignableFrom(p[3]) &&
                    Map::class.java.isAssignableFrom(p[4])
            }
            val summarizeMethod =
                serviceIface.methods.firstOrNull { it.name == "s1" && summarizeMatches(it) }
                    ?: serviceIface.methods.firstOrNull {
                        it.name == "summarizeOnDevice" && summarizeMatches(it)
                    }
                    ?: serviceIface.methods.firstOrNull(summarizeMatches)
            val txSummarize = summarizeMethod?.let { m ->
                probeProxyTransactCode(serviceStub, serviceIface) { proxy ->
                    m.invoke(proxy, HashMap<String, String>(), "", "", dummyObserver, HashMap<String, String>())
                }
            } ?: TX_SUMMARIZE_ON_DEVICE

            val onNextMatches: (java.lang.reflect.Method) -> Boolean = { m ->
                val p = m.parameterTypes
                p.size == 1 && List::class.java.isAssignableFrom(p[0])
            }
            val onNextMethod =
                observerIface.methods.firstOrNull { it.name == "onNext" && onNextMatches(it) }
                    ?: observerIface.methods.firstOrNull(onNextMatches)

            val onErrorMatches: (java.lang.reflect.Method) -> Boolean = { m ->
                val p = m.parameterTypes
                p.size == 1 && p[0] == Bundle::class.java
            }
            val onErrorMethod =
                observerIface.methods.firstOrNull { it.name == "onError" && onErrorMatches(it) }
                    ?: observerIface.methods.firstOrNull(onErrorMatches)

            val onCompleteMatches: (java.lang.reflect.Method) -> Boolean = { m ->
                m.parameterCount == 0 && m.returnType == Void.TYPE && m.name != "asBinder"
            }
            val onCompleteMethod =
                observerIface.declaredMethods.firstOrNull { it.name == "onComplete" && onCompleteMatches(it) }
                    ?: observerIface.declaredMethods.firstOrNull(onCompleteMatches)

            val txOnNext = onNextMethod?.let { m ->
                probeProxyTransactCode(observerStub, observerIface) { proxy ->
                    m.invoke(proxy, emptyList<Bundle>())
                }
            } ?: OBS_TX_ON_NEXT
            val txOnError = onErrorMethod?.let { m ->
                probeProxyTransactCode(observerStub, observerIface) { proxy ->
                    m.invoke(proxy, Bundle())
                }
            } ?: OBS_TX_ON_ERROR
            val txOnComplete = onCompleteMethod?.let { m ->
                probeProxyTransactCode(observerStub, observerIface) { proxy ->
                    m.invoke(proxy)
                }
            } ?: OBS_TX_ON_COMPLETE

            TxCodes(
                summarizeOnDevice = txSummarize,
                observerOnNext = txOnNext,
                observerOnError = txOnError,
                observerOnComplete = txOnComplete
            )
        } catch (_: Throwable) {
            TxCodes()
        }
        cachedTxCodes = resolved
        return resolved
    }

    private fun probeProxyTransactCode(
        stubCls: Class<*>,
        ifaceCls: Class<*>,
        invokeBlock: (Any) -> Unit
    ): Int? {
        return try {
            val asIfaceMethod = stubCls.declaredMethods.firstOrNull { m ->
                Modifier.isStatic(m.modifiers) &&
                    m.parameterCount == 1 &&
                    m.parameterTypes[0] == IBinder::class.java &&
                    ifaceCls.isAssignableFrom(m.returnType)
            } ?: return null

            var capturedCode: Int? = null
            val recordingBinder = Proxy.newProxyInstance(
                IBinder::class.java.classLoader,
                arrayOf(IBinder::class.java)
            ) { _, method, args ->
                when (method.name) {
                    "transact" -> {
                        capturedCode = args?.getOrNull(0) as? Int
                        val reply = args?.getOrNull(2) as? Parcel
                        reply?.writeNoException()
                        true
                    }
                    "queryLocalInterface" -> null
                    "getInterfaceDescriptor" -> ifaceCls.name
                    "pingBinder", "isBinderAlive" -> true
                    else -> null
                }
            } as IBinder

            val proxy = asIfaceMethod.invoke(null, recordingBinder) ?: return null
            invokeBlock(proxy)
            capturedCode
        } catch (_: Throwable) {
            null
        }
    }

    private fun formatFriendlyError(code: Int, rawMsg: String): String {
        val base = if (rawMsg.isNotBlank()) "错误码 $code：$rawMsg" else "错误码 $code"
        val lower = rawMsg.lowercase()
        val needsReloadHint = code == 9001 ||
            code == 400 ||
            code == 401 ||
            code == 403 ||
            lower.contains("unavailable") ||
            lower.contains("permission") ||
            lower.contains("auth") ||
            lower.contains("access") ||
            lower.contains("signature")
        return if (needsReloadHint) {
            "$base\n提示：请确认 LSPosed 中本模块已激活且作用域完整，并在系统应用管理中「强行停止」SamsungIntelliVoiceServices 与 AICoreCHN 后重试。"
        } else {
            base
        }
    }

    companion object {
        private const val SERVICE_ACTION =
            "android.intellivoiceservice.SummarizationServiceForExternal"
        private const val SERVICE_PACKAGE = "com.samsung.android.intellivoiceservice"
        private const val SERVICE_DESCRIPTOR =
            "com.samsung.android.sivs.ai.sdkcommon.language.ISummarizationService"
        private const val OBSERVER_DESCRIPTOR =
            "com.samsung.android.sivs.ai.sdkcommon.language.ILlmServiceObserver2"

        private const val TX_SUMMARIZE_ON_DEVICE = 8
        private const val OBS_TX_ON_NEXT = 1
        private const val OBS_TX_ON_ERROR = 2
        private const val OBS_TX_ON_COMPLETE = 3

        private const val TASK_TYPE_ACTION_POINT = "ActionPoint"
        private const val PLAYGROUND_MARKER = "__NOTI_PLAYGROUND__"
        private const val DEFAULT_ADAPTER = "default_adapter"

        private const val BIND_TIMEOUT_MS = 6_000L
        private const val INFER_TIMEOUT_MS = 45_000L
    }
}
