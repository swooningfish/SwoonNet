package com.xrmx.swoonnet.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.UUID

data class OnvifCamera(val ip: String, val name: String?, val hardware: String?, val xaddr: String?)

/** Finds IP cameras with an ONVIF WS-Discovery probe (answered by most network cameras and NVRs). */
object CameraFinder {
    suspend fun onvif(timeoutMs: Long = 4000): Map<String, OnvifCamera> = withContext(Dispatchers.IO) {
        val out = HashMap<String, OnvifCamera>()
        try {
            DatagramSocket().use { s ->
                s.soTimeout = 300
                val group = InetAddress.getByName("239.255.255.250")
                fun probe(type: String) {
                    val msg = """<?xml version="1.0" encoding="UTF-8"?><e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope" xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:dn="http://www.onvif.org/ver10/network/wsdl" xmlns:tds="http://www.onvif.org/ver10/device/wsdl"><e:Header><w:MessageID>uuid:${UUID.randomUUID()}</w:MessageID><w:To e:mustUnderstand="true">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To><w:Action e:mustUnderstand="true">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action></e:Header><e:Body><d:Probe><d:Types>$type</d:Types></d:Probe></e:Body></e:Envelope>""".toByteArray()
                    try { s.send(DatagramPacket(msg, msg.size, group, 3702)) } catch (_: Exception) {}
                }
                probe("dn:NetworkVideoTransmitter"); probe("tds:Device")
                val buf = ByteArray(16_384)
                val start = System.currentTimeMillis()
                var resent = false
                while (System.currentTimeMillis() - start < timeoutMs) {
                    ensureActive()
                    val p = DatagramPacket(buf, buf.size)
                    try { s.receive(p) } catch (e: SocketTimeoutException) {
                        if (!resent && System.currentTimeMillis() - start > 1500) { resent = true; probe("dn:NetworkVideoTransmitter") }
                        continue
                    }
                    val ip = (p.address as? Inet4Address)?.hostAddress ?: continue
                    val xml = String(p.data, 0, p.length)
                    if (!xml.contains("ProbeMatch", true)) continue
                    val scopes = Regex("<[^>]*Scopes[^>]*>([^<]*)<").find(xml)?.groupValues?.get(1) ?: ""
                    fun scope(k: String) = Regex("onvif://www.onvif.org/$k/(\\S+)").find(scopes)?.groupValues?.get(1)
                        ?.let { java.net.URLDecoder.decode(it, "UTF-8") }
                    val types = Regex("<[^>]*Types[^>]*>([^<]*)<").find(xml)?.groupValues?.get(1) ?: ""
                    val isVideo = types.contains("NetworkVideoTransmitter") || scopes.contains("video_encoder") ||
                        scopes.contains("Network_Video") || scopes.contains("/type/video", true) || scopes.contains("NVT", true)
                    if (!isVideo && !scopes.contains("onvif")) continue
                    out[ip] = OnvifCamera(
                        ip, scope("name"), scope("hardware"),
                        Regex("<[^>]*XAddrs[^>]*>([^<]*)<").find(xml)?.groupValues?.get(1)?.split(' ')?.firstOrNull(),
                    )
                }
            }
        } catch (_: Exception) {
        }
        out
    }
}
