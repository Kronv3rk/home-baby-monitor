package com.homebabymonitor.net

import com.homebabymonitor.core.PairingCode
import com.homebabymonitor.core.WireMessage
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

class ParentConnector(
    private val ipOverride: String,
    private val pin: String,
    private val onConnected: (SignalPipe, String) -> Unit,
    private val onMessage: (WireMessage) -> Unit,
    private val onDisconnected: () -> Unit,
    private val onStatus: (String) -> Unit,
    private val onPairingFailed: () -> Unit = {},
    private val localBindIp: () -> String? = { null },
    private val onBusy: () -> Unit = {},
    private val discoverCandidate: (Set<String>) -> String? = { discoverBaby(excludedIps = it) }
) {
    private val running = AtomicBoolean(false)
    @Volatile private var activePipe: SignalPipe? = null
    private var thread: Thread? = null
    // Owned by the connection loop; never trust an address without fresh authentication.
    private var authenticatedIp: String? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        thread = Thread(::connectionLoop, "parent-connect-loop").also {
            it.isDaemon = true
            it.start()
        }
    }

    private fun connectionLoop() {
        val attempted = linkedSetOf<String>()
        val manualIp = ipOverride.trim()
        while (running.get()) {
            try {
                val sourceIp = localBindIp()
                if (!running.get()) break
                val preferred = authenticatedIp ?: manualIp
                val initialManual = authenticatedIp == null && manualIp.isNotBlank()
                val target = when {
                    initialManual -> manualIp
                    preferred.isNotBlank() && preferred !in attempted -> preferred
                    else -> {
                        onStatus("Ищем камеру в домашней сети…")
                        discoverCandidate(attempted.toSet())
                    }
                }
                if (!running.get()) break
                if (target.isNullOrBlank()) {
                    attempted.clear()
                } else {
                    if (attempted.size >= 32) attempted.clear()
                    attempted.add(target)
                    connect(target, sourceIp) {
                        authenticatedIp = target
                        attempted.clear()
                    }
                }
            } catch (_: Exception) {
                if (running.get()) onStatus("Связь потеряна. Переподключаемся…")
            } finally {
                activePipe = null
            }
            try {
                Thread.sleep(1_500)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private fun connect(ip: String, sourceIp: String?, authenticated: () -> Unit) {
        var connected = false
        try {
            onStatus("Подключаемся к $ip…")
            Socket().use { socket ->
                if (sourceIp != null) socket.bind(InetSocketAddress(sourceIp, 0))
                socket.connect(InetSocketAddress(ip, LocalPorts.SIGNAL), 2_700)
                socket.tcpNoDelay = true
                socket.soTimeout = 5_000
                val pipe = SignalPipe(socket)
                activePipe = pipe

                val clientNonce = PairingCode.newChallenge()
                if (!pipe.send(WireMessage.Hello(clientNonce)))
                    throw IOException("Не удалось отправить начальный запрос")
                val serverNonce = (pipe.read() as? WireMessage.Challenge)?.value
                    ?: throw IOException("Камера не ответила на запрос подключения")
                pipe.enableSecure(pin, "$clientNonce.$serverNonce", isServer = false)
                if (!pipe.send(WireMessage.Proof))
                    throw IOException("Не удалось подтвердить соединение")
                when (runCatching { pipe.read() }.getOrNull()) {
                    WireMessage.Accept -> Unit
                    WireMessage.Busy -> {
                        onStatus("Камера уже подключена к другому телефону")
                        if (authenticatedIp == null) {
                            onBusy()
                            running.set(false)
                        }
                        return
                    }
                    else -> {
                        if (authenticatedIp == null && ipOverride.isNotBlank()) {
                            onStatus("Код подключения не подошёл")
                            onPairingFailed()
                            running.set(false)
                        }
                        return
                    }
                }
                if (!running.get()) return
                authenticated()
                socket.soTimeout = 14_000
                connected = true
                onConnected(pipe, ip)
                while (running.get()) {
                    val message = pipe.read() ?: break
                    if (message != WireMessage.Proof &&
                        message !is WireMessage.Challenge &&
                        message !is WireMessage.Hello
                    ) onMessage(message)
                }
            }
        } finally {
            if (connected) onDisconnected()
        }
    }

    fun forceReconnect() {
        activePipe?.close()
    }

    fun stop() {
        running.set(false)
        activePipe?.close()
        thread?.interrupt()
    }
}
