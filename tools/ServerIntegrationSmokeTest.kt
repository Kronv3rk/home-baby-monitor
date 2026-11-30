import com.homebabymonitor.core.PairingCode
import com.homebabymonitor.core.WireMessage
import com.homebabymonitor.net.BabySignalServer
import com.homebabymonitor.net.ParentConnector
import com.homebabymonitor.net.SignalPipe
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private fun connect(): Socket {
    repeat(100) {
        try {
            return Socket().apply { connect(InetSocketAddress("127.0.0.1", 43182), 150) ; soTimeout = 2500 }
        } catch (_: Exception) { Thread.sleep(15) }
    }
    error("BabySignalServer did not bind")
}

fun main() {
    val code = PairingCode.generate()
    val accepted = CountDownLatch(1)
    val forwarded = CountDownLatch(1)
    val disconnected = CountDownLatch(1)
    val errors = mutableListOf<String>()
    val baby = BabySignalServer("127.0.0.1", code, { _, _ -> accepted.countDown() }, {
        if (it == WireMessage.Ping) forwarded.countDown()
    }, { disconnected.countDown() }, { synchronized(errors) { errors.add(it) } })
    baby.start()
    try {
        connect().use { socket ->
            val pipe = SignalPipe(socket)
            val hello = PairingCode.newChallenge()
            check(pipe.send(WireMessage.Hello(hello)))
            val challenge = (pipe.read() as WireMessage.Challenge).value
            pipe.enableSecure(PairingCode.generate(), "$hello.$challenge", false)
            check(pipe.send(WireMessage.Proof))
            check(runCatching { pipe.read() }.getOrNull() != WireMessage.Accept) { "Wrong secret must be rejected" }
        }
        connect().use { socket ->
            val pipe = SignalPipe(socket)
            val hello = PairingCode.newChallenge()
            check(pipe.send(WireMessage.Hello(hello)))
            val challenge = (pipe.read() as WireMessage.Challenge).value
            pipe.enableSecure(code, "$hello.$challenge", false)
            check(pipe.send(WireMessage.Proof))
            check(pipe.read() == WireMessage.Accept) { "Correct PIN must be accepted" }
            check(accepted.await(2, TimeUnit.SECONDS))
            check(pipe.send(WireMessage.Ping))
            check(forwarded.await(2, TimeUnit.SECONDS))
        }
        check(disconnected.await(2, TimeUnit.SECONDS))
        check(errors.isEmpty()) { "Signal server crashed: $errors" }

        val parentAccepted = CountDownLatch(1)
        val parent = ParentConnector("127.0.0.1", code,
            { _, _ -> parentAccepted.countDown() }, {}, {}, {})
        parent.start()
        check(parentAccepted.await(4, TimeUnit.SECONDS)) { "Parent connector did not authenticate" }
        parent.stop()

        val pairingFailed = CountDownLatch(1)
        val unexpectedDisconnect = AtomicInteger(0)
        val wrongParent = ParentConnector(
            "127.0.0.1", PairingCode.generate(),
            { _, _ -> error("Wrong code must never connect") },
            {}, { unexpectedDisconnect.incrementAndGet() }, {},
            { pairingFailed.countDown() }
        )
        wrongParent.start()
        check(pairingFailed.await(6, TimeUnit.SECONDS)) { "Wrong code was not rejected" }
        wrongParent.stop()
        check(unexpectedDisconnect.get() == 0) { "Unauthenticated client triggered session loss" }

        // A client that connects but sends nothing must not block a different
        // device from completing a legitimate authentication.
        Socket().use { idle ->
            idle.connect(InetSocketAddress("127.0.0.1", 43182), 1000)
            Thread.sleep(150)
            val authenticatedDuringIdle = CountDownLatch(1)
            val legitimate = ParentConnector("127.0.0.1", code,
                { _, _ -> authenticatedDuringIdle.countDown() }, {}, {}, {})
            legitimate.start()
            try {
                check(authenticatedDuringIdle.await(2500, TimeUnit.MILLISECONDS)) {
                    "Unauthenticated idle socket blocked legitimate pairing"
                }
            } finally { legitimate.stop() }
        }

        // Rejected attempts from a different LAN address must not lock out
        // the legitimate parent's address.
        repeat(5) {
            Socket().use { wrongSocket ->
                wrongSocket.bind(InetSocketAddress("127.0.0.2", 0))
                wrongSocket.connect(InetSocketAddress("127.0.0.1", 43182), 1000)
                wrongSocket.soTimeout = 3000
                val wire = SignalPipe(wrongSocket)
                val hello = PairingCode.newChallenge()
                check(wire.send(WireMessage.Hello(hello)))
                val challenge = (wire.read() as WireMessage.Challenge).value
                wire.enableSecure(PairingCode.generate(), "$hello.$challenge", false)
                check(wire.send(WireMessage.Proof))
                check(runCatching { wire.read() }.getOrNull() != WireMessage.Accept)
            }
        }
        val stillAllowed = CountDownLatch(1)
        val legitimateAfterFailures = ParentConnector("127.0.0.1", code,
            { _, _ -> stillAllowed.countDown() }, {}, {}, {})
        legitimateAfterFailures.start()
        try {
            check(stillAllowed.await(4000, TimeUnit.MILLISECONDS)) {
                "Failed authentication from 127.0.0.2 locked out 127.0.0.1"
            }
        } finally { legitimateAfterFailures.stop() }

        // Someone who has seen a QR code must not silently replace a currently
        // connected parent on a *different* local address.
        val firstConnected = CountDownLatch(1)
        val firstLost = AtomicInteger(0)
        val firstParent = ParentConnector("127.0.0.1", code,
            { _, _ -> firstConnected.countDown() }, {}, { firstLost.incrementAndGet() }, {})
        firstParent.start()
        try {
            check(firstConnected.await(3, TimeUnit.SECONDS))
            val intruderConnected = CountDownLatch(1)
            val intruderRejectedAsBusy = CountDownLatch(1)
            val intruder = ParentConnector("127.0.0.1", code,
                { _, _ -> intruderConnected.countDown() }, {}, {}, {},
                localBindIp = { "127.0.0.3" },
                onBusy = { intruderRejectedAsBusy.countDown() })
            intruder.start()
            try {
                check(intruderRejectedAsBusy.await(2000, TimeUnit.MILLISECONDS)) {
                    "New parent was not told the camera was already paired"
                }
                check(!intruderConnected.await(500, TimeUnit.MILLISECONDS)) {
                    "A second LAN address replaced an active parent with a reused pairing code"
                }
                check(firstLost.get() == 0) { "Existing parent was kicked off by another address" }
            } finally { intruder.stop() }
        } finally { firstParent.stop() }

    } finally { baby.stop() }
    // Restarting the listener must allow the same pairing secret to authenticate again.
    val restartedAccepted = CountDownLatch(1)
    val restarted = BabySignalServer("127.0.0.1", code, { _, _ -> restartedAccepted.countDown() }, {}, {}, {})
    restarted.start()
    try {
        val returning = ParentConnector("127.0.0.1", code, { _, _ -> }, {}, {}, {})
        returning.start()
        try {
            check(restartedAccepted.await(5, TimeUnit.SECONDS)) { "Listener restart prevented reconnection with existing code" }
        } finally { returning.stop() }
    } finally { restarted.stop() }
    // After an established session, a wrong camera at the old address must not end monitoring.
    val first = CountDownLatch(1)
    val restored = CountDownLatch(1)
    val rejected = AtomicInteger(0)
    val connections = AtomicInteger(0)
    val original = BabySignalServer("127.0.0.1", code, { _, _ -> }, {}, {}, {})
    val other = BabySignalServer("127.0.0.1", PairingCode.generate(), { _, _ -> error("Wrong camera authenticated") }, {}, {}, {})
    val replacement = BabySignalServer("127.0.0.1", code, { _, _ -> }, {}, {}, {})
    val roaming = ParentConnector("127.0.0.1", code,
        { _, _ -> if (connections.incrementAndGet() == 1) first.countDown() else restored.countDown() },
        {}, {}, {}, { rejected.incrementAndGet() })
    original.start()
    roaming.start()
    try {
        check(first.await(5, TimeUnit.SECONDS)) { "Initial pairing failed" }
        original.stop()
        other.start()
        Thread.sleep(3500)
        check(rejected.get() == 0) { "A wrong camera ended an already authenticated monitoring session" }
        other.stop()
        replacement.start()
        check(restored.await(8, TimeUnit.SECONDS)) { "Original camera did not reconnect" }
    } finally { roaming.stop(); original.stop(); other.stop(); replacement.stop() }
    // The address is only a hint: the original secret must authenticate a newly discovered endpoint.
    val initialPair = CountDownLatch(1)
    val migratedPair = CountDownLatch(1)
    val wrongEndpointAttempts = AtomicInteger(0)
    val failedPairings = AtomicInteger(0)
    val oldAddress = "127.0.0.1"
    val unrelatedAddress = "127.0.0.2"
    val newAddress = "127.0.0.3"
    val oldListener = BabySignalServer(oldAddress, code, { _, _ -> }, {}, {}, {})
    val unrelated = BabySignalServer(unrelatedAddress, PairingCode.generate(),
        { _, _ -> error("Unrelated endpoint authenticated") }, {}, {}, {})
    val newListener = BabySignalServer(newAddress, code, { _, _ -> }, {}, {}, {})
    val moving = ParentConnector(oldAddress, code, { _, address ->
        when (address) {
            oldAddress -> initialPair.countDown()
            newAddress -> migratedPair.countDown()
            else -> error("Connected to an unrelated endpoint")
        }
    }, {}, {}, {}, { failedPairings.incrementAndGet() },
        discoverCandidate = { excluded ->
            if (unrelatedAddress !in excluded) {
                wrongEndpointAttempts.incrementAndGet()
                unrelatedAddress
            } else if (newAddress !in excluded) newAddress else null
        })
    oldListener.start()
    moving.start()
    try {
        check(initialPair.await(5, TimeUnit.SECONDS)) { "Initial endpoint not paired" }
        oldListener.stop()
        unrelated.start()
        newListener.start()
        check(migratedPair.await(15, TimeUnit.SECONDS)) { "Camera address change did not recover" }
        check(wrongEndpointAttempts.get() > 0) { "Unrelated candidate was not exercised" }
        check(failedPairings.get() == 0) { "Discovery candidate terminated the established session" }
    } finally { moving.stop(); oldListener.stop(); unrelated.stop(); newListener.stop() }
    println("ServerIntegrationSmokeTest: ALL PASSED")
}
