package com.minehost.bedrock.core.network

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

class BedrockConnectionVerifierTest {

    @Test
    fun probeReceivesValidRakNetPongFromLocalSocket() = runBlocking {
        val magic = byteArrayOf(
            0x00, 0xFF.toByte(), 0xFF.toByte(), 0x00,
            0xFE.toByte(), 0xFE.toByte(), 0xFE.toByte(), 0xFE.toByte(),
            0xFD.toByte(), 0xFD.toByte(), 0xFD.toByte(), 0xFD.toByte(),
            0x12, 0x34, 0x56, 0x78
        )
        val serverSock = DatagramSocket(0)
        val port = serverSock.localPort
        val t = thread(isDaemon = true) {
            serverSock.use { sock ->
                val buf = ByteArray(1024)
                val pkt = DatagramPacket(buf, buf.size)
                sock.receive(pkt)
                val motd = "MCPE;MineHost Test;900;1.26.70;0;6;12345;Sub;Survival;1;$port;$port;"
                    .toByteArray(Charsets.UTF_8)
                val out = ByteBuffer.allocate(35 + motd.size).order(ByteOrder.BIG_ENDIAN)
                out.put(0x1C)
                out.putLong(System.currentTimeMillis())
                out.putLong(0x1988776655443322L)
                out.put(magic)
                out.putShort(motd.size.toShort())
                out.put(motd)
                val resp = out.array()
                sock.send(DatagramPacket(resp, resp.size, pkt.address, pkt.port))
            }
        }

        val res = BedrockConnectionVerifier.probe("127.0.0.1", port, timeoutMs = 2000)
        t.join(1000)
        assertTrue(res.reachable)
        assertTrue(res.motd?.contains("MineHost Test") == true)
        assertEquals("127.0.0.1:$port", res.target)
    }
}
