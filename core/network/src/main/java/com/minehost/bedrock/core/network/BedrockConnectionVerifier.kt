package com.minehost.bedrock.core.network

import com.minehost.bedrock.core.model.ConnectionProbeResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

object BedrockConnectionVerifier {

    private val RAKNET_MAGIC = byteArrayOf(
        0x00, 0xFF.toByte(), 0xFF.toByte(), 0x00,
        0xFE.toByte(), 0xFE.toByte(), 0xFE.toByte(), 0xFE.toByte(),
        0xFD.toByte(), 0xFD.toByte(), 0xFD.toByte(), 0xFD.toByte(),
        0x12, 0x34, 0x56, 0x78
    )

    suspend fun probe(host: String, port: Int, timeoutMs: Int = 2500): ConnectionProbeResult =
        withContext(Dispatchers.IO) {
            val targetLabel = "$host:$port"
            val startNs = System.nanoTime()
            runCatching {
                val addr = InetAddress.getByName(host)
                DatagramSocket().use { sock ->
                    sock.soTimeout = timeoutMs
                    val pingBuf = ByteBuffer.allocate(1 + 8 + 16 + 8).order(ByteOrder.BIG_ENDIAN)
                    pingBuf.put(0x01)
                    pingBuf.putLong(System.currentTimeMillis())
                    pingBuf.put(RAKNET_MAGIC)
                    pingBuf.putLong(0x1122334455667788L)
                    val reqBytes = pingBuf.array()
                    sock.send(DatagramPacket(reqBytes, reqBytes.size, addr, port))

                    val respBuf = ByteArray(4096)
                    val respPkt = DatagramPacket(respBuf, respBuf.size)
                    sock.receive(respPkt)
                    val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)

                    val len = respPkt.length
                    if (len < 35 || respBuf[0] != 0x1C.toByte()) {
                        return@runCatching ConnectionProbeResult(
                            reachable = false,
                            target = targetLabel,
                            latencyMs = latencyMs,
                            error = "Resposta inesperada (packetId=0x${(respBuf[0].toInt() and 0xFF).toString(16)})"
                        )
                    }
                    val strLen = ((respBuf[33].toInt() and 0xFF) shl 8) or (respBuf[34].toInt() and 0xFF)
                    val actualLen = strLen.coerceAtMost(len - 35).coerceAtLeast(0)
                    val motd = String(respBuf, 35, actualLen, Charsets.UTF_8)
                    ConnectionProbeResult(
                        reachable = true,
                        target = targetLabel,
                        latencyMs = latencyMs,
                        motd = motd
                    )
                }
            }.getOrElse { err ->
                val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                ConnectionProbeResult(
                    reachable = false,
                    target = targetLabel,
                    latencyMs = latencyMs,
                    error = err.message ?: err.javaClass.simpleName
                )
            }
        }
}
