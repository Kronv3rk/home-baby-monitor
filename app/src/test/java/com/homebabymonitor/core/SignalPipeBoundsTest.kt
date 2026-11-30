package com.homebabymonitor.core

import com.homebabymonitor.net.SignalPipe
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class SignalPipeBoundsTest {
    @Test fun carriageReturnInsideMessageIsRejected() {
        ServerSocket(0).use { server ->
            Socket("127.0.0.1", server.localPort).use { client ->
                server.accept().use { socket ->
                    socket.soTimeout = 500
                    client.getOutputStream().write("PI\rNG\n".toByteArray())
                    assertNull(SignalPipe(socket).read())
                }
            }
        }
    }

    @Test fun crlfRemainsCompatible() {
        ServerSocket(0).use { server ->
            Socket("127.0.0.1", server.localPort).use { client ->
                server.accept().use { socket ->
                    socket.soTimeout = 500
                    client.getOutputStream().write("PING\r\n".toByteArray())
                    assertEquals(WireMessage.Ping, SignalPipe(socket).read())
                }
            }
        }
    }

    @Test fun slowSenderCannotKeepFrameOpenIndefinitely() {
        ServerSocket(0).use { server ->
            Socket("127.0.0.1", server.localPort).use { client ->
                server.accept().use { socket ->
                    socket.soTimeout = 200
                    val writer = thread(isDaemon = true) {
                        runCatching {
                            repeat(50) {
                                client.getOutputStream().write('A'.code)
                                Thread.sleep(25)
                            }
                            client.getOutputStream().write('\n'.code)
                        }
                    }
                    val start = System.nanoTime()
                    runCatching { SignalPipe(socket).read() }
                    val elapsed = (System.nanoTime() - start) / 1_000_000
                    client.close()
                    writer.join(1000)
                    assertTrue("Frame stayed open for $elapsed ms", elapsed < 900)
                    assertEquals(200, socket.soTimeout)
                }
            }
        }
    }
}
