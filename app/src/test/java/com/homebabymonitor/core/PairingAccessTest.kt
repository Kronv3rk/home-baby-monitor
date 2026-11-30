package com.homebabymonitor.core

import com.homebabymonitor.net.BabySignalServer
import com.homebabymonitor.net.SignalPipe
import java.net.Socket
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class PairingAccessTest {
    private fun connect(code: String): Pair<SignalPipe, WireMessage?> {
        repeat(100) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress("127.0.0.1", 43182), 100)
            } catch (e: java.net.ConnectException) {
                socket.close()
                Thread.sleep(20)
                return@repeat
            }
            try { return authenticate(socket, code) }
            catch (e: Exception) { socket.close(); throw e }
        }
        error("Listener unavailable")
    }

    private fun authenticate(socket: Socket, code: String): Pair<SignalPipe, WireMessage?> {
        socket.soTimeout = 2000
        val pipe = SignalPipe(socket)
        val nonce = PairingCode.newChallenge()
        check(pipe.send(WireMessage.Hello(nonce)))
        val challenge = (pipe.read() as WireMessage.Challenge).value
        pipe.enableSecure(code, "$nonce.$challenge", false)
        check(pipe.send(WireMessage.Proof))
        return pipe to runCatching { pipe.read() }.getOrNull()
    }

    @Test fun sameAddressCannotReplaceActiveAuthenticatedParent() {
        val code = PairingCode.generate()
        val accepted = AtomicInteger()
        val ready = CountDownLatch(1)
        val server = BabySignalServer("127.0.0.1", code, { _, _ ->
            accepted.incrementAndGet(); ready.countDown()
        }, {}, {}, {}, clock = { System.nanoTime() / 1_000_000 })
        server.start()
        try {
            val (first, answer) = connect(code)
            first.use {
                assertEquals(WireMessage.Accept, answer)
                assertTrue(ready.await(2, TimeUnit.SECONDS))
                val (second, response) = connect(code)
                second.use { assertEquals(WireMessage.Busy, response) }
                assertEquals(1, accepted.get())
                assertTrue(first.send(WireMessage.Ping))
            }
        } finally { server.stop() }
    }

    @Test fun rotatingListenerClosesOldSessionAndRejectsOldCode() {
        val oldCode = PairingCode.generate()
        val newCode = PairingCode.generate()
        val ready = CountDownLatch(1)
        val original = BabySignalServer("127.0.0.1", oldCode, { _, _ -> ready.countDown() }, {}, {}, {}, clock = { System.nanoTime() / 1_000_000 })
        val replacement = BabySignalServer("127.0.0.1", newCode, { _, _ -> }, {}, {}, {}, clock = { System.nanoTime() / 1_000_000 })
        original.start()
        try {
            val (old, answer) = connect(oldCode)
            old.use {
                assertEquals(WireMessage.Accept, answer)
                assertTrue(ready.await(2, TimeUnit.SECONDS))
                original.stop()
                assertNull(runCatching { old.read() }.getOrNull())
                replacement.start()
                val (revoked, rejected) = connect(oldCode)
                revoked.use { assertNotEquals(WireMessage.Accept, rejected) }
                val (fresh, accepted) = connect(newCode)
                fresh.use { assertEquals(WireMessage.Accept, accepted) }
            }
        } finally { original.stop(); replacement.stop() }
    }
}
