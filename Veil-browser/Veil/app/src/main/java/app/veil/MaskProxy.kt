package app.veil

import org.json.JSONObject
import java.io.*
import java.net.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/** On-device proxy: encrypted DNS + splits the TLS ClientHello so the site name is harder to filter. */
object MaskProxy {
    private val pool = Executors.newCachedThreadPool()
    private val dns = ConcurrentHashMap<String, Pair<String, Long>>()
    private var server: ServerSocket? = null

    fun start(): Int {
        server?.let { return it.localPort }
        val s = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        server = s
        pool.execute { while (!s.isClosed) runCatching { val c = s.accept(); pool.execute { handle(c) } } }
        return s.localPort
    }

    private fun resolve(host: String): String {
        if (host.matches(Regex("[0-9.]+")) || ':' in host) return host
        dns[host]?.let { if (it.second > System.currentTimeMillis()) return it.first }
        for ((name, type) in listOf("A" to 1, "AAAA" to 28)) {
            val c = URL("https://1.1.1.1/dns-query?name=$host&type=$name").openConnection() as HttpsURLConnection
            c.setRequestProperty("accept", "application/dns-json")
            c.connectTimeout = 5000; c.readTimeout = 5000
            val answers = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optJSONArray("Answer") ?: continue
            for (i in 0 until answers.length()) {
                val a = answers.getJSONObject(i)
                if (a.getInt("type") == type) return a.getString("data").also {
                    dns[host] = it to System.currentTimeMillis() + 300_000
                }
            }
        }
        throw IOException("No address for $host") // never fall back to plain DNS
    }

    private fun line(i: InputStream): String {
        val b = StringBuilder()
        while (true) {
            val c = i.read()
            if (c < 0 || c == '\n'.code || b.length > 8192) return b.toString().trim()
            b.append(c.toChar())
        }
    }

    private fun handle(client: Socket) {
        var remote: Socket? = null
        try {
            val input = DataInputStream(client.getInputStream())
            val request = line(input).split(" ")
            while (line(input).isNotEmpty()) Unit
            if (request.size < 2 || request[0] != "CONNECT") return
            val host = request[1].substringBeforeLast(':').trim('[', ']')
            val port = request[1].substringAfterLast(':').toInt()
            val r = Socket()
            remote = r
            r.connect(InetSocketAddress(resolve(host), port), 10_000)
            r.tcpNoDelay = true
            client.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
            val out = r.getOutputStream()
            sendHello(input, out)
            pool.execute { runCatching { r.getInputStream().copyTo(client.getOutputStream()) }; client.close(); r.close() }
            input.copyTo(out)
        } catch (_: Exception) {
        } finally {
            client.close(); remote?.close()
        }
    }

    /** Re-frames the first TLS record as several small records. */
    private fun sendHello(input: DataInputStream, out: OutputStream) {
        val head = ByteArray(5).also { input.readFully(it) }
        val size = ((head[3].toInt() and 255) shl 8) or (head[4].toInt() and 255)
        if (head[0].toInt() != 22 || size > 16384) { out.write(head); return }
        val body = ByteArray(size).also { input.readFully(it) }
        var at = 0
        while (at < size) {
            val n = minOf(if (at < 200) 40 else size, size - at)
            out.write(byteArrayOf(head[0], head[1], head[2], (n shr 8).toByte(), n.toByte()) + body.copyOfRange(at, at + n))
            out.flush()
            at += n
        }
    }
}
