package com.dostup.app.probe

import com.dostup.app.awg.Obfuscation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.amnezia.awg.crypto.KeyPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

class EndpointScannerTest {
    private val loopback = InetAddress.getByName("127.0.0.1")

    // Two local endpoints. The second replies only when the early attempt has failed.
    private fun scan(acceptFirst: Boolean) = runBlocking {
        val scanner = EndpointScanner(HandshakeProbe(KeyPair().privateKey.bytes, KeyPair().publicKey.bytes))
        DatagramSocket(0, loopback).use { first ->
            DatagramSocket(0, loopback).use { second ->
                val routes = listOf(first, second).map { "127.0.0.1:${it.localPort}" to Obfuscation.STUN.params() }
                val responder = launch(Dispatchers.IO) { reply(first) }
                var tried = false
                val hits = scanner.scanUntil(routes) { early ->
                    assertEquals(routes.first().first, early.single().endpoint)
                    tried = true
                    if (!acceptFirst) reply(second)
                    acceptFirst
                }
                responder.join()
                assertTrue(tried)
                if (acceptFirst) assertNull(hits)
                else assertEquals(routes.map { it.first }.toSet(), hits!!.map { it.endpoint }.toSet())
            }
        }
    }

    @Test fun acceptedHitEndsScanWithASilentPeer() = scan(true)

    @Test fun rejectedHitPreservesLaterReplies() = scan(false)

    private fun reply(socket: DatagramSocket) {
        socket.soTimeout = 3000
        val request = DatagramPacket(ByteArray(2048), 2048)
        do {
            request.length = request.data.size
            socket.receive(request)
        } while (request.length != WgHandshake.INITIATION_SIZE || request.data[0] != 1.toByte())
        val response = ByteArray(WgHandshake.RESPONSE_SIZE)
        response[0] = 2
        request.data.copyInto(response, destinationOffset = 8, startIndex = 4, endIndex = 8)
        socket.send(DatagramPacket(response, response.size, request.socketAddress))
    }
}
