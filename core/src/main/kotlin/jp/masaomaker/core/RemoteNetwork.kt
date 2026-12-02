package jp.masaomaker.core

import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.Proxy
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/** Import transport is independent of WebView, cookies, credentials, system proxies and executable engines. */
object RemoteUrlPolicy {
    fun parse(value: String): HttpUrl {
        require(value.length <= 4096 && value.none { it.isISOControl() } && '\\' !in value) { "URLが不正です" }
        val url = value.trim().toHttpUrlOrNull() ?: error("http / https のURLを入力してください")
        require(url.scheme in setOf("http", "https") && url.username.isEmpty() && url.password.isEmpty()) { "認証情報付きURLは使用できません" }
        require('@' !in value.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')) { "認証情報付きURLは使用できません" }
        require(url.host != "localhost" && !url.host.endsWith(".localhost") && !url.host.endsWith(".local")) { "ローカルアドレスは取得できません" }
        if (url.host.contains(':') || url.host.matches(Regex("[0-9.]+"))) require(isPublic(InetAddress.getByName(url.host))) { "公開インターネット以外のアドレスは取得できません" }
        return url.newBuilder().fragment(null).build()
    }
    fun isHttps(value: String) = parse(value).isHttps
    fun resolve(base: String, reference: String): String {
        require(reference.length <= 4096 && reference.none { it.isISOControl() } && '\\' !in reference)
        val resolved = parse(base).resolve(reference) ?: error("参照URLが不正です")
        return parse(resolved.toString()).toString()
    }
    fun isPublic(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) return false
        val b = address.address.map { it.toInt() and 255 }
        if (b.size == 4) return !(b[0] == 0 || b[0] == 10 || b[0] == 127 || b[0] >= 224 ||
            b[0] == 169 && b[1] == 254 || b[0] == 172 && b[1] in 16..31 || b[0] == 192 && b[1] == 168 ||
            (b[0] == 168 && b[1] == 63 && b[2] == 129 && b[3] == 16) || (b[0] == 192 && b[1] == 88 && b[2] == 99) || b[0] == 100 && b[1] in 64..127 || b[0] == 192 && b[1] == 0 || b[0] == 198 && b[1] in 18..19 ||
            b[0] == 192 && b[1] == 0 && b[2] == 2 || b[0] == 198 && b[1] == 51 && b[2] == 100 || b[0] == 203 && b[1] == 0 && b[2] == 113)
        // Only globally routed IPv6 unicast. Excludes mapped IPv4, ULA, link-local, documentation, 6to4, Teredo, NAT64.
        return b.size == 16 && b[0] in 0x20..0x3f && !(b[0] == 0x20 && b[1] == 0x01 &&
            (b[2] == 0x0d && b[3] == 0xb8 || b[2] < 2)) && !(b[0] == 0x20 && b[1] == 0x02) && !(b[0] == 0x3f && b[1] == 0xff && b[2] < 16)
    }
}

class ImportCancellation {
    @Volatile private var cancelled = false
    private val active = AtomicReference<Call?>()
    private val started = System.nanoTime()
    fun cancel() { cancelled = true; active.get()?.cancel() }
    fun check() {
        if (cancelled || Thread.currentThread().isInterrupted) throw CancellationException("取込を中止しました")
        require(System.nanoTime() - started <= 120_000_000_000L) { "取込全体の時間制限（120秒）を超えました" }
    }
    internal fun attach(call: Call?) { active.set(call); if (cancelled) call?.cancel() }
}

data class RemoteResource(val requestedUrl: String, val finalUrl: String, val bytes: ByteArray, val contentType: String?, val redirects: List<String> = emptyList()) {
    val sha256 get() = ProjectArchive.sha256(bytes.inputStream())
}
fun interface ImportTransport { fun fetch(url: String, limit: Int, cancellation: ImportCancellation): RemoteResource }
class PublicImportTransport internal constructor(private val resolver: Dns, private val addressPolicy: (InetAddress) -> Boolean,
    private val timeoutMs: Long) : ImportTransport {
    constructor() : this(Dns.SYSTEM, RemoteUrlPolicy::isPublic, 10_000)
    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).cookieJar(CookieJar.NO_COOKIES)
        .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE).followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(timeoutMs, TimeUnit.MILLISECONDS).readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .callTimeout(timeoutMs * 2, TimeUnit.MILLISECONDS)
        .dns(object : Dns { override fun lookup(hostname: String): List<InetAddress> = resolver.lookup(hostname).also { addresses ->
            require(addresses.isNotEmpty() && addresses.all(addressPolicy)) { "公開インターネット以外のアドレスは取得できません" }
        } }).build()
    private fun resolvePinned(host: String, cancellation: ImportCancellation): List<InetAddress> {
        val task = dnsWorkers.submit<List<InetAddress>> { resolver.lookup(host) }
        val deadline = System.nanoTime() + minOf(timeoutMs, 5000) * 1_000_000
        try {
            while (true) {
                cancellation.check(); val remaining = deadline - System.nanoTime(); require(remaining > 0) { "DNS取得が時間制限を超えました" }
                try { return task.get(minOf(remaining, 100_000_000), TimeUnit.NANOSECONDS) } catch (_: TimeoutException) { /* Recheck cancellation between short waits. */ }
            }
        } finally { if (!task.isDone) task.cancel(true) }
    }
    companion object {
        private val dnsWorkers = ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, ArrayBlockingQueue(2), { task -> Thread(task, "MasaoImportDNS").apply { isDaemon = true } })
    }
    override fun fetch(url: String, limit: Int, cancellation: ImportCancellation): RemoteResource {
        var current = RemoteUrlPolicy.parse(url); val redirects = mutableListOf<String>()
        repeat(6) { hop ->
            cancellation.check()
            // Explicit lookup also covers literal IPs (OkHttp does not invoke Dns for numeric hosts).
            val pinned = resolvePinned(current.host, cancellation)
            require(pinned.isNotEmpty() && pinned.all(addressPolicy)) { "公開インターネット以外のアドレスは取得できません" }
            val host = current.host
            val pinnedClient = client.newBuilder().dns(object : Dns { override fun lookup(hostname: String): List<InetAddress> { require(hostname == host); return pinned } }).build()
            val call = pinnedClient.newCall(Request.Builder().url(current).header("User-Agent", "MasaoMaker/0.7 URLImport")
                .header("Accept", "text/html,application/json,text/javascript,*/*;q=0.5").build())
            cancellation.attach(call)
            try {
                call.execute().use { response ->
                    if (response.code in setOf(301, 302, 303, 307, 308)) {
                        require(hop < 5) { "リダイレクトが5回を超えました" }
                        val location = response.header("Location") ?: error("リダイレクト先がありません")
                        val next = RemoteUrlPolicy.parse(RemoteUrlPolicy.resolve(current.toString(), location))
                        require(!(current.isHttps && !next.isHttps)) { "HTTPSからHTTPへのリダイレクトは取得できません" }
                        redirects += next.toString(); current = next
                    } else {
                        require(response.isSuccessful) { "HTTP ${response.code}: 取得できませんでした" }
                        val body = response.body ?: error("応答本文がありません")
                        require(body.contentLength() < 0 || body.contentLength() <= limit) { "取得サイズが上限を超えます" }
                        val output = ByteArrayOutputStream(); val buffer = ByteArray(8192)
                        body.byteStream().use { input -> while (true) {
                            cancellation.check(); val count = input.read(buffer); if (count < 0) break
                            require(output.size().toLong() + count <= limit) { "展開後の取得サイズが上限を超えました" }; output.write(buffer, 0, count)
                        } }
                        return RemoteResource(url, current.toString(), output.toByteArray(), response.header("Content-Type"), redirects)
                    }
                }
            } finally { cancellation.attach(null) }
        }
        error("リダイレクト上限です")
    }
}

data class DecodedImportText(val text: String, val charset: String, val warnings: List<String>)
object ImportCharset {
    fun decode(bytes: ByteArray, contentType: String? = null, html: Boolean = true): DecodedImportText {
        var offset = 0
        val bom = when {
            bytes.size >= 3 && bytes.take(3).map { it.toInt() and 255 } == listOf(239,187,191) -> "UTF-8".also { offset = 3 }
            bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() -> "UTF-16LE".also { offset = 2 }
            bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte() -> "UTF-16BE".also { offset = 2 }
            else -> null
        }
        val http = Regex("charset\\s*=\\s*[\"']?([^;\\s\"']+)", RegexOption.IGNORE_CASE).find(contentType.orEmpty())?.groupValues?.get(1)
        val head = bytes.take(8192).toByteArray().toString(Charsets.ISO_8859_1)
        val meta = if (html) Regex("<meta\\b[^>]*charset\\s*=\\s*[\"']?([^\\s;\"'/>]+)", RegexOption.IGNORE_CASE).find(head)?.groupValues?.get(1) else null
        val warnings = mutableListOf<String>()
        fun charset(name: String): Charset? = runCatching { Charset.forName(if (name.equals("shift_jis", true) || name.equals("sjis", true)) "windows-31j" else name) }.getOrNull()
        val declared = bom ?: http ?: meta
        val explicit = declared?.let(::charset)
        if (declared != null && explicit == null) warnings += "未対応のcharset: $declared。安全な候補で復号しました"
        val candidates = if (explicit != null) listOf(explicit) else listOf(Charsets.UTF_8, Charset.forName("windows-31j"), Charset.forName("EUC-JP"))
        for (cs in candidates) {
            val text = runCatching { cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString() }.getOrNull()
            if (text != null) {
                if (explicit == null && cs != Charsets.UTF_8) warnings += "charset未指定のため ${cs.name()} と推定しました"
                return DecodedImportText(text, cs.name(), warnings)
            }
        }
        val cs = candidates.first(); warnings += "文字の復号で置換文字が発生しました。日本語設定を確認してください"
        return DecodedImportText(cs.decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString(), cs.name(), warnings)
    }
}



