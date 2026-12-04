package com.dnsleak.test.service

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.Random
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

enum class DnsProto(val label: String) {
    DOH("DoH"),
    DOT("DoT")
}

enum class CheckStatus {
    PENDING,
    CHECKING,
    OK,
    FAIL
}

data class DnsCheckEntry(
    val target: String,
    val label: String,
    val proto: DnsProto,
    var status: CheckStatus = CheckStatus.PENDING,
    var latencyMs: Long? = null,
    var detail: String = ""
)

object DnsAvailabilityChecker {

    private val random = Random()

    fun loadServers(context: Context, proto: DnsProto): List<DnsCheckEntry> {
        val fileName = if (proto == DnsProto.DOH) "doh_servers.txt" else "dot_servers.txt"
        return try {
            val text = context.assets.open(fileName).bufferedReader().use { it.readText() }
            parseServerList(text, proto)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun parseServerList(text: String, proto: DnsProto): List<DnsCheckEntry> {
        val list = mutableListOf<DnsCheckEntry>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val hashIdx = line.indexOf('#')
            if (hashIdx >= 0) {
                val target = line.substring(0, hashIdx).trim()
                val label = line.substring(hashIdx + 1).trim()
                if (target.isNotEmpty()) {
                    list.add(DnsCheckEntry(target = target, label = label, proto = proto))
                }
            } else {
                list.add(DnsCheckEntry(target = line, label = "", proto = proto))
            }
        }
        return list
    }

    /**
     * Builds a minimal RFC 1035 A-record DNS query packet with a random transaction ID.
     */
    fun buildDnsQuery(domain: String, fixedTxId: Int? = null): Pair<Int, ByteArray> {
        val txId = fixedTxId ?: (random.nextInt(0xFFFF) and 0xFFFF)
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)

        dos.writeShort(txId)
        dos.writeShort(0x0100) // Standard query, recursion desired
        dos.writeShort(1)      // QDCOUNT = 1
        dos.writeShort(0)      // ANCOUNT = 0
        dos.writeShort(0)      // NSCOUNT = 0
        dos.writeShort(0)      // ARCOUNT = 0

        for (label in domain.trim().trimEnd('.').split('.')) {
            if (label.isEmpty()) continue
            val bytes = label.toByteArray(Charsets.US_ASCII)
            dos.writeByte(bytes.size)
            dos.write(bytes)
        }
        dos.writeByte(0)       // Root null terminator
        dos.writeShort(1)      // QTYPE = A
        dos.writeShort(1)      // QCLASS = IN
        dos.flush()

        return txId to baos.toByteArray()
    }

    /**
     * Validates an RFC 1035 DNS wire response. Returns null if valid, or error description.
     */
    fun validateDnsResponse(expectedTxId: Int, data: ByteArray): String? {
        if (data.size < 12) return "Короткий ответ (${data.size}B)"
        val respTxId = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
        if (respTxId != (expectedTxId and 0xFFFF)) return "Несовпадение TXID"
        val rcode = data[3].toInt() and 0x0F
        if (rcode != 0) return "DNS RCODE=$rcode"
        return null
    }

    /**
     * RFC 8484 POST DoH query.
     */
    fun checkDoh(urlStr: String, domain: String, timeoutMs: Int = 5000): Triple<Boolean, Long, String> {
        val (txId, packet) = buildDnsQuery(domain)
        val start = System.nanoTime()
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlStr)
            conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("Content-Type", "application/dns-message")
            conn.setRequestProperty("Accept", "application/dns-message")
            conn.setRequestProperty("User-Agent", "dns-checker/1.0")
            conn.setFixedLengthStreamingMode(packet.size)

            conn.outputStream.use { it.write(packet) }

            val code = conn.responseCode
            val ms = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
            if (code != 200) {
                val msg = if (code == 505) "HTTP 505 (нужен HTTP/2)" else "HTTP $code"
                return Triple(false, ms, msg)
            }
            val body = conn.inputStream.use { it.readBytes() }
            val err = validateDnsResponse(txId, body)
            if (err != null) {
                Triple(false, ms, err)
            } else {
                Triple(true, ms, "OK")
            }
        } catch (e: Exception) {
            val ms = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
            Triple(false, ms, e.localizedMessage ?: "Ошибка DoH")
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * RFC 7858 DoT query over TLS:853.
     */
    fun checkDot(target: String, domain: String, timeoutMs: Int = 5000): Triple<Boolean, Long, String> {
        val colonIdx = target.lastIndexOf(':')
        val host: String
        val port: Int
        if (colonIdx > 0 && !target.endsWith("]")) {
            host = target.substring(0, colonIdx)
            port = target.substring(colonIdx + 1).toIntOrNull() ?: 853
        } else {
            host = target
            port = 853
        }

        val (txId, packet) = buildDnsQuery(domain)
        val start = System.nanoTime()
        var sslSocket: SSLSocket? = null
        return try {
            val rawSocket = Socket()
            rawSocket.connect(InetSocketAddress(host, port), timeoutMs)
            rawSocket.soTimeout = timeoutMs

            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            sslSocket = factory.createSocket(rawSocket, host, port, true) as SSLSocket
            sslSocket.soTimeout = timeoutMs
            sslSocket.startHandshake()

            val dos = DataOutputStream(sslSocket.outputStream)
            dos.writeShort(packet.size)
            dos.write(packet)
            dos.flush()

            val dis = DataInputStream(sslSocket.inputStream)
            val respLen = dis.readUnsignedShort()
            if (respLen <= 0 || respLen > 65535) {
                val ms = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
                return Triple(false, ms, "Некорректная длина ответа")
            }
            val body = ByteArray(respLen)
            dis.readFully(body)

            val ms = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
            val err = validateDnsResponse(txId, body)
            if (err != null) {
                Triple(false, ms, err)
            } else {
                Triple(true, ms, "OK")
            }
        } catch (e: Exception) {
            val ms = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
            Triple(false, ms, e.localizedMessage ?: "Ошибка DoT")
        } finally {
            try { sslSocket?.close() } catch (_: Exception) {}
        }
    }
}
