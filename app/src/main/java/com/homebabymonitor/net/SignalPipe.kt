package com.homebabymonitor.net

import com.homebabymonitor.core.SecureSignalCipher
import com.homebabymonitor.core.WireMessage
import com.homebabymonitor.core.WireProtocol
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Socket
import java.nio.charset.StandardCharsets

class SignalPipe(private val socket: Socket) : AutoCloseable {
    private val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
    private val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))
    @Volatile private var secure: SecureSignalCipher? = null

    @Synchronized fun enableSecure(code: String, challenge: String, isServer: Boolean) {
        check(secure == null) { "Already secured" }
        secure = SecureSignalCipher(code, challenge, isServer)
    }

    @Synchronized fun send(message: WireMessage): Boolean = try {
        val plain = WireProtocol.encode(message)
        val text = secure?.seal(plain) ?: plain
        if (text.length > WireProtocol.MAX_LINE) { close(); false } else {
            writer.write(text)
            writer.newLine()
            writer.flush()
            true
        }
    } catch (_: Exception) {
        close()
        false
    }

    fun read(): WireMessage? {
        val originalTimeout = socket.soTimeout
        val budgetMillis = if (originalTimeout > 0) originalTimeout else 14_000
        val deadline = System.nanoTime() + budgetMillis * 1_000_000L
        val line = StringBuilder()
        var carriageReturn = false
        try {
            while (line.length <= WireProtocol.MAX_LINE) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) return null
                if (!reader.ready()) {
                    socket.soTimeout = ((remaining + 999_999) / 1_000_000).toInt().coerceAtLeast(1)
                }
                val ch = reader.read()
                if (ch < 0) return null
                if (ch == '\n'.code) {
                    val text = secure?.open(line.toString()) ?: line.toString()
                    return WireProtocol.decode(text)
                }
                if (carriageReturn || ch !in 32..126 && ch != '\r'.code) return null
                if (ch == '\r'.code) carriageReturn = true
                else line.append(ch.toChar())
            }
            return null
        } finally {
            if (!socket.isClosed) runCatching { socket.soTimeout = originalTimeout }
        }
    }

    override fun close() { try { socket.close() } catch (_: Exception) {} }
}

