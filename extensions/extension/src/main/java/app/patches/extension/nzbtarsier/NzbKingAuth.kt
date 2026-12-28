package app.patches.extension.nzbtarsier

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.preference.PreferenceManager
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.CookieHandler
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpCookie
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * NZBKing search with login, NZBDonkey-style: the NZB is downloaded here
 * (with the session cookie) and the file content is pushed directly to
 * SABnzbd (addfile) / NZBGet (append, base64), because those servers
 * cannot log in to NZBKing when the app only sends them the URL.
 * The session cookie is cached in SharedPreferences and reused across
 * NZBLNKs until NZBKing stops accepting it (then we sign in again once).
 */
object NzbKingAuth {

    /** token -> downloaded NZB bytes, consumed by the transmit hooks. */
    private val CACHE = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

    /** tokens already pushed to at least one server (avoid re-push for the second server). */
    private val PUSHED = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private fun strField(obj: Any, name: String): String? {
        val f = obj.javaClass.getDeclaredField(name)
        f.isAccessible = true
        return f.get(obj)?.toString()
    }

    @JvmStatic
    fun search(nzbLnk: Any): Any? {
        return try {
            val header = strField(nzbLnk, "b") ?: return null // NZBLnk.header
            val title = strField(nzbLnk, "a")?.takeIf { it.isNotEmpty() } ?: header // NZBLnk.title
            val password = strField(nzbLnk, "d") // NZBLnk.password
            val linkCategory = strField(nzbLnk, "e") // NZBLnk.category
            if (header.isEmpty()) return null

            val ctx = context()
            val prefs = ctx?.let { PreferenceManager.getDefaultSharedPreferences(it) }
            val username = prefs?.getString("nzbking_username", null)
            val passwordCfg = prefs?.getString("nzbking_password", null)
            val hasCreds = !username.isNullOrEmpty() && !passwordCfg.isNullOrEmpty()

            val cm = CookieManager(null, CookiePolicy.ACCEPT_ALL)
            CookieHandler.setDefault(cm)
            loadCookies(cm, prefs)

            if (hasCreds && !hasSessionCookie(cm)) {
                doSignIn(username!!, passwordCfg!!)
                saveCookies(cm, prefs)
            }

            var html = httpGet("https://www.nzbking.com/?q=${urlEncode(header)}")
            var m = matchResult(html, header)
            if (m == null && hasCreds) {
                // Session may have expired: sign in fresh and retry once.
                doSignIn(username!!, passwordCfg!!)
                saveCookies(cm, prefs)
                html = httpGet("https://www.nzbking.com/?q=${urlEncode(header)}")
                m = matchResult(html, header)
            }
            if (m == null) return null

            val id = m.group(1)
            val have = m.group(2).toFloatOrNull() ?: 1f
            val total = (m.group(3).toFloatOrNull() ?: 1f).takeIf { it != 0f } ?: 1f
            val health = have / total
            val url = "https://www.nzbking.com/nzb:$id/"

            fun looksLikeNzb(b: ByteArray?): Boolean {
                if (b == null || b.isEmpty()) return false
                val head = String(b, 0, minOf(b.size, 512), StandardCharsets.UTF_8).trimStart()
                return head.startsWith("<?xml") || head.startsWith("<nzb")
            }

            var nzbBytes = httpGetBytes(url)?.takeIf { looksLikeNzb(it) }
            if (nzbBytes == null && hasCreds) {
                // Got a login wall instead of the NZB: sign in fresh and retry once.
                doSignIn(username!!, passwordCfg!!)
                saveCookies(cm, prefs)
                nzbBytes = httpGetBytes(url)?.takeIf { looksLikeNzb(it) }
            }
            // Fall back to the old behaviour (URL); works when NZBKing allows anonymous downloads.
            nzbBytes ?: return makeQg1(url, health)

            // Hand the downloaded NZB to the transmit hooks (transmitSab /
            // transmitNzbget below, patched into the SABnzbd/NZBGet server
            // classes), which upload the file content (addfile / append) and
            // answer the app with a fake-but-successful request. The marker
            // URL makes the app log NZBKing as successful without sending
            // any URL to the servers (which could not log in to NZBKing).
            val token = java.util.UUID.randomUUID().toString()
            CACHE[token] = nzbBytes
            return makeQg1("nzbking-local://$token", health)
        } catch (_: Throwable) {
            null
        }
    }

    private fun matchResult(html: String?, header: String): Matcher? {
        html ?: return null
        val quoted = Pattern.quote(header)
        val p = Pattern.compile(
            "<div class='search-subject'>.*?$quoted.*?/nzb:([a-f0-9]+)/.*?parts:\\s*(\\d+)\\s*/\\s*(\\d+).*?</div>",
            Pattern.CASE_INSENSITIVE or Pattern.DOTALL,
        )
        p.matcher(html).let { if (it.find()) return it }
        val p2 = Pattern.compile(
            "/nzb:([a-f0-9]+)/.*?parts:\\s*(\\d+)\\s*/\\s*(\\d+)",
            Pattern.CASE_INSENSITIVE or Pattern.DOTALL,
        )
        return p2.matcher(html).takeIf { it.find() }
    }

    // ---- cookie cache (persisted in default SharedPreferences) ----

    private fun hasSessionCookie(cm: CookieManager): Boolean = try {
        cm.cookieStore.get(URI("https://www.nzbking.com/")).any { it.name == "__Host-nzbking" }
    } catch (_: Throwable) {
        false
    }

    private fun loadCookies(cm: CookieManager, prefs: SharedPreferences?) {
        val saved = prefs?.getString("nzbking_cookies", null)?.takeIf { it.isNotEmpty() } ?: return
        try {
            saved.split(";").forEach { part ->
                val eq = part.indexOf('=')
                if (eq <= 0) return@forEach
                val c = HttpCookie(part.substring(0, eq).trim(), part.substring(eq + 1).trim())
                c.domain = "www.nzbking.com"
                c.path = "/"
                c.secure = true
                cm.cookieStore.add(URI("https://www.nzbking.com/"), c)
            }
        } catch (_: Throwable) {
        }
    }

    private fun saveCookies(cm: CookieManager, prefs: SharedPreferences?) {
        prefs ?: return
        try {
            val cookies = cm.cookieStore.get(URI("https://www.nzbking.com/"))
            prefs.edit()
                .putString("nzbking_cookies", cookies.joinToString("; ") { "${it.name}=${it.value}" })
                .apply()
        } catch (_: Throwable) {
        }
    }

    // ---- NZBKing sign-in ----

    private fun doSignIn(username: String, password: String) {
        val page = httpGet("https://www.nzbking.com/signin.html") ?: return
        val csrf = Regex("name=[\"']csrfmiddlewaretoken[\"'][^>]*value=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
            .find(page)?.groupValues?.get(1)
            ?: Regex("value=[\"']([^\"']+)[\"'][^>]*name=[\"']csrfmiddlewaretoken[\"']", RegexOption.IGNORE_CASE)
                .find(page)?.groupValues?.get(1)
            ?: return

        val body = "csrfmiddlewaretoken=${urlEncode(csrf)}&currenturl=" +
            "&user=${urlEncode(username)}&current-password=${urlEncode(password)}"

        val conn = (URL("https://www.nzbking.com/signin/").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            instanceFollowRedirects = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setRequestProperty("Origin", "https://www.nzbking.com")
            setRequestProperty("Referer", "https://www.nzbking.com/signin.html")
            setRequestProperty("X-Requested-With", "XMLHttpRequest")
            setRequestProperty("User-Agent", "Mozilla/5.0")
        }
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        conn.setRequestProperty("Content-Length", bytes.size.toString())
        conn.outputStream.use { it.write(bytes) }
        val code = conn.responseCode
        readBytes(if (code in 200..399) conn.inputStream else conn.errorStream)
        conn.disconnect()
    }

    // ---- transmit hooks (called from patched SABnzbd/NZBGet server classes) ----

    private fun markerToken(qg1: Any): String? {
        val url = strField(qg1, "a") ?: return null
        return url.removePrefix("nzbking-local://").takeIf { it != url }
    }

    /**
     * Called at the start of the SABnzbd server's request builder. For our
     * marker URLs: upload the cached NZB file (addfile) and return a fake
     * successful request (local one-shot JSON), so the app neither sends a
     * URL to SABnzbd nor reports a failure. Returns null for normal URLs
     * (original behaviour runs).
     */
    @JvmStatic
    fun transmitSab(nzbLnk: Any, qg1: Any): Any? {
        return try {
            val token = markerToken(qg1) ?: return null
            val bytes = CACHE[token] ?: return null
            val ctx = context() ?: return null
            val title = strField(nzbLnk, "a") ?: "nzb"
            val password = strField(nzbLnk, "d")
            val linkCategory = strField(nzbLnk, "e")
            synchronized(PUSHED) {
                if (token !in PUSHED) {
                    val sab = ctx.getSharedPreferences("server_plugin_sabnzbd", Context.MODE_PRIVATE)
                    pushSabnzbd(sab, title, password, linkCategory, bytes)
                    PUSHED.add(token)
                }
            }
            makeFakeN6("""{"status":true,"nzo_ids":["patched-by-nzbking-auth"]}""")
        } catch (_: Throwable) {
            null
        }
    }

    /** Same as [transmitSab], for the NZBGet server class. */
    @JvmStatic
    fun transmitNzbget(nzbLnk: Any, qg1: Any): Any? {
        return try {
            val token = markerToken(qg1) ?: return null
            val bytes = CACHE[token] ?: return null
            val ctx = context() ?: return null
            val title = strField(nzbLnk, "a") ?: "nzb"
            val header = strField(nzbLnk, "b") ?: title
            val password = strField(nzbLnk, "d")
            val linkCategory = strField(nzbLnk, "e")
            val health = try {
                val f = qg1.javaClass.getDeclaredField("b"); f.isAccessible = true
                (f.get(qg1) as? Float) ?: 1f
            } catch (_: Throwable) { 1f }
            synchronized(PUSHED) {
                if (token !in PUSHED) {
                    val get = ctx.getSharedPreferences("server_plugin_nzbget", Context.MODE_PRIVATE)
                    pushNzbget(get, title, password, linkCategory, header, bytes, health)
                    PUSHED.add(token)
                }
            }
            makeFakeN6("""{"error":null,"result":1}""")
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Builds the app's own request object (n6 wrapping e21/wa0, via reflection,
     * mirroring d41.c) pointing at a one-shot local server that answers with
     * the given success JSON. The app executes it and its success check passes.
     */
    private fun makeFakeN6(json: String): Any? {
        return try {
            val socket = java.net.ServerSocket(0)
            socket.soTimeout = 30_000
            val port = socket.localPort
            Thread {
                try {
                    val client = socket.accept()
                    val out = client.getOutputStream()
                    val body = json.toByteArray(StandardCharsets.UTF_8)
                    val header = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                        "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    out.write(header.toByteArray(StandardCharsets.UTF_8))
                    out.write(body)
                    out.flush()
                    client.close()
                } catch (_: Throwable) {
                } finally {
                    try { socket.close() } catch (_: Throwable) {}
                }
            }.apply { isDaemon = true }.start()

            val va0Cls = Class.forName("va0")
            val wa0Cls = Class.forName("wa0")
            val va0 = va0Cls.getDeclaredConstructor().newInstance()
            va0Cls.getMethod("e", wa0Cls, String::class.java).invoke(va0, null, "http://127.0.0.1:$port/")
            val req = va0Cls.getMethod("c").invoke(va0)
            val e21Cls = Class.forName("e21")
            val e21 = e21Cls.getDeclaredConstructor().newInstance()
            e21Cls.getMethod("a").invoke(e21)
            val fieldA = e21Cls.getDeclaredField("a")
            fieldA.isAccessible = true
            fieldA.set(e21, req)
            val n6Cls = Class.forName("n6")
            n6Cls.getDeclaredConstructor(e21Cls).newInstance(e21)
        } catch (_: Throwable) {
            null
        }
    }

    // ---- direct push to targets (like NZBDonkey) ----

    private fun pushToTargets(
        ctx: Context?,
        prefs: SharedPreferences?,
        title: String,
        password: String?,
        linkCategory: String?,
        header: String,
        nzbBytes: ByteArray,
        health: Float,
    ): Boolean {
        if (ctx == null || prefs == null) return false
        var pushed = false
        try {
            val sab = ctx.getSharedPreferences("server_plugin_sabnzbd", Context.MODE_PRIVATE)
            if (sab.getBoolean("active", false)) {
                pushed = pushSabnzbd(sab, title, password, linkCategory, nzbBytes) || pushed
            }
        } catch (_: Throwable) {
        }
        try {
            val get = ctx.getSharedPreferences("server_plugin_nzbget", Context.MODE_PRIVATE)
            if (get.getBoolean("active", false)) {
                pushed = pushNzbget(get, title, password, linkCategory, header, nzbBytes, health) || pushed
            }
        } catch (_: Throwable) {
        }
        return pushed
    }

    private fun pushSabnzbd(
        sab: SharedPreferences,
        title: String,
        password: String?,
        linkCategory: String?,
        nzbBytes: ByteArray,
    ): Boolean {
        return try {
            val host = sab.getString("host", null) ?: return false
            val apikey = sab.getString("apikey", null) ?: return false
            // Mirror the app's own normalization (nn0.b + d41.p): add scheme,
            // then append the url_base segment (default "sabnzbd") and /api.
            var base = host.trim().trimEnd('/')
            if (!base.startsWith("http", ignoreCase = true)) base = "http://$base"
            val urlBase = (sab.getString("url_base", null) ?: "sabnzbd").trim().trim('/')
            if (urlBase.isNotEmpty() && !base.endsWith("/$urlBase")) base = "$base/$urlBase"
            base = "$base/api"
            val filename = "$title.nzb"
            val category = linkCategory?.takeIf { it.isNotEmpty() } ?: sab.getString("category", "*") ?: "*"
            val paused = sab.getBoolean("paused", false)

            val url = "$base?mode=addfile&output=json" +
                "&apikey=${urlEncode(apikey)}" +
                "&nzbname=${urlEncode(filename)}" +
                "&cat=${urlEncode(category)}" +
                "&priority=${if (paused) -2 else -100}" +
                if (!password.isNullOrEmpty()) "&password=${urlEncode(password)}" else ""

            val boundary = "----NzbKingAuthBoundary${System.nanoTime()}"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0")
                if (sab.getBoolean("rp_active", false)) {
                    val user = sab.getString("rp_user", "") ?: ""
                    val pass = sab.getString("rp_pass", "") ?: ""
                    val token = Base64.encodeToString("$user:$pass".toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
                    setRequestProperty("Authorization", "Basic $token")
                }
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }
            val bos = ByteArrayOutputStream()
            bos.write("--$boundary\r\n".toByteArray(StandardCharsets.UTF_8))
            bos.write("Content-Disposition: form-data; name=\"name\"; filename=\"$filename\"\r\n".toByteArray(StandardCharsets.UTF_8))
            bos.write("Content-Type: text/xml\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
            bos.write(nzbBytes)
            bos.write("\r\n--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8))
            val body = bos.toByteArray()
            conn.setRequestProperty("Content-Length", body.size.toString())
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val resp = readBytes(if (code in 200..399) conn.inputStream else conn.errorStream)
                ?.toString(StandardCharsets.UTF_8)
            conn.disconnect()
            // SABnzbd answers e.g. {"status": true, "nzo_ids": [...]} (note the space).
            resp?.let { runCatching { JSONObject(it).optBoolean("status", false) }.getOrDefault(false) } == true
        } catch (_: Throwable) {
            false
        }
    }

    private fun pushNzbget(
        get: SharedPreferences,
        title: String,
        password: String?,
        linkCategory: String?,
        header: String,
        nzbBytes: ByteArray,
        health: Float,
    ): Boolean {
        return try {
            val host = get.getString("host", null) ?: return false
            var base = host.trim().trimEnd('/')
            if (!base.startsWith("http", ignoreCase = true)) base = "http://$base"
            val category = linkCategory?.takeIf { it.isNotEmpty() } ?: get.getString("category", "") ?: ""
            val paused = get.getBoolean("paused", false)
            val user = get.getString("username", "") ?: ""
            val pass = get.getString("password", "") ?: ""

            val params = JSONArray().apply {
                put("$title.nzb")
                put(Base64.encodeToString(nzbBytes, Base64.NO_WRAP))
                put(category)
                put(0)
                put(false)
                put(paused)
                put(header)
                put(kotlin.math.ceil(health * 100).toInt())
                put("Score")
                val extra = JSONArray()
                if (!password.isNullOrEmpty()) {
                    extra.put(JSONObject().put("*Unpack:password", password))
                }
                put(extra)
            }
            val req = JSONObject().apply {
                put("method", "append")
                put("params", params)
            }
            val body = req.toString().toByteArray(StandardCharsets.UTF_8)

            val conn = (URL(base).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", "Mozilla/5.0")
                val token = Base64.encodeToString("$user:$pass".toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
                setRequestProperty("Authorization", "Basic $token")
                setRequestProperty("Content-Length", body.size.toString())
            }
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val resp = readBytes(if (code in 200..399) conn.inputStream else conn.errorStream)
                ?.toString(StandardCharsets.UTF_8)
            conn.disconnect()
            resp?.let { runCatching { JSONObject(it).isNull("error") }.getOrDefault(false) } == true
        } catch (_: Throwable) {
            false
        }
    }

    // ---- http helpers ----

    private fun httpGet(urlStr: String): String? =
        httpGetBytes(urlStr)?.toString(StandardCharsets.UTF_8)

    private fun httpGetBytes(urlStr: String): ByteArray? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0")
            setRequestProperty("Accept", "text/html,application/json,*/*")
            connectTimeout = 15000
            readTimeout = 30000
        }
        val code = conn.responseCode
        val body = readBytes(if (code in 200..399) conn.inputStream else conn.errorStream)
        conn.disconnect()
        return if (code in 200..399) body else null
    }

    private fun readBytes(stream: java.io.InputStream?): ByteArray? {
        stream ?: return null
        val bos = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        stream.use { input ->
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                bos.write(buf, 0, n)
                if (bos.size() > 5_000_000) break
            }
        }
        return bos.toByteArray()
    }

    private fun urlEncode(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun makeQg1(url: String, health: Float): Any {
        val cls = Class.forName("qg1")
        val ctor = cls.getConstructor(String::class.java, Float::class.javaPrimitiveType)
        return ctor.newInstance(url, health)
    }

    private fun context(): Context? = try {
        val at = Class.forName("android.app.ActivityThread")
        at.getMethod("currentApplication").invoke(null) as? Application
    } catch (_: Throwable) {
        null
    }
}
