package app.guijia

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.Closeable
import java.io.IOException
import java.net.*
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.*
import okhttp3.*
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal const val PORT = 48621
private const val BLOCK = 4 * 1024 * 1024

internal class Notice(message: String, val reason: Outcome = Outcome.OTHER) : IOException(message)

internal class SourceChanged : IOException()

internal fun ByteArray.hex(): String =
    joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

internal fun wifi(c: Context): Network {
    val manager = c.getSystemService(ConnectivityManager::class.java)
    return manager.allNetworks.firstOrNull {
        manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    } ?: throw Notice("等待连接家庭 Wi-Fi", Outcome.WIFI)
}

internal data class Peer(
    val ip: String,
    val pin: String,
    val token: String = "",
    val name: String = "",
    val id: String = "",
) {
    fun encode() =
        JSONObject()
            .put("ip", ip)
            .put("pin", pin)
            .put("token", token)
            .put("name", name)
            .put("id", id)
            .toString()

    companion object {
        fun read(obj: JSONObject): Peer {
            val ip = obj.getString("ip")
            val pin = obj.getString("pin")
            if (!localIP(ip) || !pin.matches(Regex("[a-f0-9]{64}"))) throw Notice("无效的局域网地址")
            return Peer(ip, pin, obj.optString("token"), obj.optString("name"), obj.optString("id"))
        }
    }
}

internal fun pair(c: Context, raw: String): Peer {
    val q = runCatching { JSONObject(raw) }.getOrElse { throw Notice("请扫描归家电脑端二维码") }
    if (q.optString("app") != "guijia1" || !q.optString("code").matches(Regex("[a-f0-9]{48}")))
        throw Notice("二维码格式不正确")
    val peer = Peer.read(q).copy(token = "")
    Link(wifi(c), peer).use {
        val result = it.withDiscovery {
            it.post(
                "pair",
                JSONObject().put("Code", q.getString("code")).put("Name", android.os.Build.MODEL),
            )
        }
        return peer.copy(
            token = result.getString("token"),
            name = result.getString("computer"),
            id = result.getString("id"),
        )
    }
}

internal class Pinned(private val pin: String) : X509TrustManager {
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
        throw CertificateException()
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val cert = chain.firstOrNull() ?: throw CertificateException()
        cert.checkValidity()
        if (MessageDigest.getInstance("SHA-256").digest(cert.encoded).hex() != pin)
            throw CertificateException("配对证书不符")
    }
}

internal class Link(private val network: Network, private val peer: Peer) : Closeable {
    private val round = java.util.UUID.randomUUID().toString()
    @Volatile private var closed = false
    private var ip = peer.ip
    private val trust = Pinned(peer.pin)
    private val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
    private val client =
        OkHttpClient.Builder()
            .socketFactory(network.socketFactory)
            .proxy(Proxy.NO_PROXY)
            .sslSocketFactory(ssl.socketFactory, trust)
            // The QR binds the exact leaf certificate, even when the LAN address changes.
            .hostnameVerifier { host, session ->
                host == ip &&
                    localIP(host) &&
                    MessageDigest.getInstance("SHA-256")
                        .digest(session.peerCertificates.first().encoded)
                        .hex() == peer.pin
            }
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()

    override fun close() {
        closed = true
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }

    private fun send(path: String, body: RequestBody): JSONObject {
        val req = Request.Builder().url("https://" + ip + ":" + PORT + "/v1/" + path).post(body)
        if (peer.token.isNotEmpty()) req.header("Authorization", "Bearer " + peer.token)
        req.header("X-Guijia-Run", round)
        val request = req.build()
        for (attempt in 0..3) {
            if (closed) throw IOException("stopped")
            val call = client.newCall(request)
            if (path == "finish") call.timeout().timeout(4, TimeUnit.SECONDS)
            call.execute().use {
                if (it.code != 429 || attempt == 3 || path == "finish") {
                    val response = JSONObject(it.body!!.string())
                    if (!it.isSuccessful) {
                        val reason=receiverFailure(it.code)
                        val message=when {
                            path=="pair" && it.code==403 -> "二维码无效或已过期，请重新扫码"
                            path=="android" && it.code==404 -> "电脑端尚未提供更新，请确认电脑版本和安装包。"
                            else -> reason.label
                        }
                        throw Notice(message,reason)
                    }
                    return response
                }
            }
            // Only retry an explicit refusal before the server accepted any bytes.
            Thread.sleep((350L shl attempt) + kotlin.random.Random.nextLong(200))
        }
        throw Notice("电脑繁忙，稍后重试", Outcome.RECEIVER_BUSY)
    }

    fun post(path: String, json: JSONObject) = send(path, json.toString().toRequestBody())

    fun availableUpdate(): UpdateInfo {
        val meta = withDiscovery { post("android", JSONObject()) }
        return UpdateInfo(meta.getInt("Code"),meta.getString("Version"),
            meta.getLong("Size"),meta.getString("Hash")).also { it.validate() }
    }

    fun downloadApk(info: UpdateInfo, target: java.io.File) {
        val request=Request.Builder().url("https://"+ip+":"+PORT+"/v1/android/apk")
            .header("Authorization","Bearer "+peer.token)
            .post("".toRequestBody()).build()
        val call=client.newCall(request)
        call.timeout().timeout(100,TimeUnit.SECONDS)
        call.execute().use { response ->
            val body=response.body
            if (!response.isSuccessful || body==null || body.contentLength()!=info.size)
                throw Notice("电脑上的安装包不可用或已更新，请重新检查")
            target.outputStream().use { output -> verifiedCopy(info,body.byteStream(),output) }
        }
    }

    fun connect(): Peer {
        withDiscovery { post("status", JSONObject()) }
        return peer.copy(ip = ip)
    }

    fun finish(moved: Int, freed: Long) {
        post("finish", JSONObject().put("Moved", moved).put("Freed", freed))
    }

    fun withDiscovery(action: () -> JSONObject): JSONObject {
        try {
            return action()
        } catch (e: Notice) {
            throw e
        } catch (e: IOException) {
            if (closed) throw e
            val socket = DatagramSocket()
            socket.use {
                network.bindSocket(socket)
                socket.broadcast = true
                socket.soTimeout = 1700
                val request = ("GJ1 " + peer.pin).toByteArray()
                socket.send(
                    DatagramPacket(
                        request,
                        request.size,
                        InetAddress.getByName("255.255.255.255"),
                        PORT,
                    )
                )
                val reply = DatagramPacket(ByteArray(16), 16)
                socket.receive(reply)
                val next = reply.address.hostAddress ?: throw e
                if (!localIP(next) || String(reply.data, 0, reply.length) != "GJ1") throw e
                ip = next
            }
            return action()
        }
    }

    private val buf by lazy { ByteArray(BLOCK) }

    fun upload(
        c: Context,
        item: Item,
        hash: String,
        background: Boolean,
        check: () -> Unit,
        progress: (Long) -> Unit,
    ) {
        val info = item.meta(hash)
        val initial = post("start", info)
        if (initial.optBoolean("Verified") && initial.optString("Hash") == hash) return
        var pos = initial.getLong("Offset")
        if (pos !in 0..item.size) throw Notice("续传位置有变化")
        item.open(c).use { input ->
            var skipped = 0L
            while (skipped < pos) {
                check()
                val n = input.skip(pos - skipped)
                if (n > 0) skipped += n
                else if (input.read() >= 0) skipped++ else throw SourceChanged()
            }
            while (pos < item.size) {
                check()
                val began = android.os.SystemClock.elapsedRealtime()
                val count = minOf(buf.size.toLong(), item.size - pos).toInt()
                var read = 0
                while (read < count) {
                    val n = input.read(buf, read, count - read)
                    if (n <= 0) throw SourceChanged()
                    read += n
                }
                val result =
                    send("block?hash=" + hash + "&offset=" + pos, buf.toRequestBody(null, 0, count))
                pos += count
                if (result.getLong("Offset") != pos) throw Notice("请重新校验传输进度", Outcome.CONFLICT)
                progress(pos)
                if (background) {
                    // Pace each block, without buffering another frame or spinning the CPU.
                    val remaining =
                        count * 1000L / (12L * 1024 * 1024) -
                            (android.os.SystemClock.elapsedRealtime() - began)
                    if (remaining > 0) Thread.sleep(remaining)
                }
            }
        }
        check()
        val result = post("commit?hash=" + hash, JSONObject())
        if (!result.optBoolean("Verified") || result.optString("Hash") != hash)
            throw Notice("校验失败，原件已保留", Outcome.CONFLICT)
    }

    fun proof(item: Item, hash: String): Boolean {
        val r = post("proof", item.meta(hash))
        return r.optBoolean("Verified") && r.optString("Hash") == hash
    }
}
