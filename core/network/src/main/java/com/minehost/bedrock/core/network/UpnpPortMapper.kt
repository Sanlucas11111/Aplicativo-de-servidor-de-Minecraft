package com.minehost.bedrock.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

data class UpnpResult(
    val success: Boolean,
    val externalIp: String? = null,
    val isCgnatOrDoubleNat: Boolean = false,
    val message: String
)

object UpnpPortMapper {

    suspend fun mapBedrockPort(localIp: String, port: Int): UpnpResult = withContext(Dispatchers.IO) {
        runCatching {
            val location = discoverControlLocation()
                ?: return@withContext UpnpResult(
                    success = false,
                    message = "Nenhum roteador com UPnP/IGD encontrado na rede Wi-Fi."
                )
            val serviceControlUrl = fetchControlUrl(location)
                ?: return@withContext UpnpResult(
                    success = false,
                    message = "Roteador encontrado, mas serviço WANIPConnection indisponível."
                )

            val udpOk = addPortMapping(serviceControlUrl, localIp, port, "UDP", "MineHost Bedrock UDP")
            val tcpOk = addPortMapping(serviceControlUrl, localIp, port, "TCP", "MineHost Bedrock TCP")
            val wanIp = getExternalIp(serviceControlUrl)
            val cgnat = wanIp != null && NetworkUtils.isPrivateOrCgnatIp(wanIp)

            if (udpOk || tcpOk) {
                val msg = buildString {
                    append("Porta $port mapeada via UPnP (UDP=${if (udpOk) "OK" else "Falhou"}, TCP=${if (tcpOk) "OK" else "Falhou"}). ")
                    if (cgnat) {
                        append("ATENÇÃO: O IP WAN do roteador ($wanIp) está atrás de CGNAT/NAT duplo da operadora — use Túnel FRP ou Playit.gg para amigos externos.")
                    } else if (wanIp != null) {
                        append("IP WAN público detectado: $wanIp:$port")
                    }
                }
                UpnpResult(success = true, externalIp = wanIp, isCgnatOrDoubleNat = cgnat, message = msg)
            } else {
                UpnpResult(success = false, externalIp = wanIp, isCgnatOrDoubleNat = cgnat, message = "Roteador recusou AddPortMapping para a porta $port.")
            }
        }.getOrElse { err ->
            UpnpResult(success = false, message = "Erro UPnP: ${err.message}")
        }
    }

    private fun discoverControlLocation(): String? {
        val search = "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: 239.255.255.250:1900\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: 2\r\n" +
            "ST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\n\r\n"
        val bytes = search.toByteArray()
        DatagramSocket().use { sock ->
            sock.soTimeout = 2500
            sock.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName("239.255.255.250"), 1900))
            val buf = ByteArray(4096)
            val resp = DatagramPacket(buf, buf.size)
            sock.receive(resp)
            val text = String(buf, 0, resp.length)
            return Regex("(?im)^LOCATION:\\s*(.+)$").find(text)?.groupValues?.get(1)?.trim()
        }
    }

    private fun fetchControlUrl(locationUrl: String): String? {
        val xml = URL(locationUrl).openConnection().apply {
            connectTimeout = 3000
            readTimeout = 3000
        }.getInputStream().bufferedReader().use { it.readText() }
        val serviceMatch = Regex("(?s)<serviceType>urn:schemas-upnp-org:service:WAN(?:IP|PPP)Connection:1</serviceType>.*?<controlURL>([^<]+)</controlURL>")
            .find(xml) ?: return null
        val rel = serviceMatch.groupValues[1].trim()
        return URL(URL(locationUrl), rel).toString()
    }

    private fun addPortMapping(controlUrl: String, internalIp: String, port: Int, proto: String, desc: String): Boolean {
        val soap = """
            <?xml version="1.0"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
              <s:Body>
                <u:AddPortMapping xmlns:u="urn:schemas-upnp-org:service:WANIPConnection:1">
                  <NewRemoteHost></NewRemoteHost>
                  <NewExternalPort>$port</NewExternalPort>
                  <NewProtocol>$proto</NewProtocol>
                  <NewInternalPort>$port</NewInternalPort>
                  <NewInternalClient>$internalIp</NewInternalClient>
                  <NewEnabled>1</NewEnabled>
                  <NewPortMappingDescription>$desc</NewPortMappingDescription>
                  <NewLeaseDuration>0</NewLeaseDuration>
                </u:AddPortMapping>
              </s:Body>
            </s:Envelope>
        """.trimIndent()
        val conn = (URL(controlUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 3000
            readTimeout = 3000
            setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            setRequestProperty("SOAPAction", "\"urn:schemas-upnp-org:service:WANIPConnection:1#AddPortMapping\"")
        }
        conn.outputStream.use { it.write(soap.toByteArray()) }
        return conn.responseCode in 200..299
    }

    private fun getExternalIp(controlUrl: String): String? {
        val soap = """
            <?xml version="1.0"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
              <s:Body>
                <u:GetExternalIPAddress xmlns:u="urn:schemas-upnp-org:service:WANIPConnection:1" />
              </s:Body>
            </s:Envelope>
        """.trimIndent()
        val conn = (URL(controlUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 3000
            readTimeout = 3000
            setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            setRequestProperty("SOAPAction", "\"urn:schemas-upnp-org:service:WANIPConnection:1#GetExternalIPAddress\"")
        }
        conn.outputStream.use { it.write(soap.toByteArray()) }
        if (conn.responseCode !in 200..299) return null
        val resp = conn.inputStream.bufferedReader().use { it.readText() }
        return Regex("<NewExternalIPAddress>([^<]+)</NewExternalIPAddress>").find(resp)?.groupValues?.get(1)?.trim()
    }
}
