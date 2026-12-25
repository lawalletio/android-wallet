package io.lawallet.wallet.testing

import io.lawallet.wallet.core.plugin.PluginManifest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Where tests publish plugins ([FakeQuickJs.bundle] for the code): plain `manifest.json` URLs, a GitHub repository, or
 * the dev server debug builds list. [http] sends GitHub's hosts and the dev server's port here.
 */
class FakePluginServer : Closeable {
    private val server = MockWebServer()
    /** Path → what it answers. Anything else is a 404. */
    val files = ConcurrentHashMap<String, () -> MockResponse>()
    val paths = CopyOnWriteArrayList<String>()
    val host get() = server.hostName
    /** False: nothing listens on the dev server's port. */
    @Volatile var devServer = false
    @Volatile var offline = false

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                paths += path
                return files[path]?.invoke() ?: MockResponse().setResponseCode(404)
            }
        }
        server.start()
    }

    fun url(path: String) = server.url(path).toString()
    fun put(path: String, body: ByteArray) { files[path] = { MockResponse().setBody(Buffer().write(body)) } }
    fun put(path: String, body: String) = put(path, body.toByteArray())

    /** Puts [m] with its [code] (and icon) under `/[dir]/`; returns its manifest's URL. */
    fun publish(m: PluginManifest, code: String, dir: String = m.id): String {
        put("/$dir/manifest.json", Json.encodeToString(PluginManifest.serializer(), m))
        put("/$dir/${m.main}", code)
        m.icon?.let { put("/$dir/$it", "icon of $dir") }
        return url("/$dir/manifest.json")
    }

    /** Commits these plugins (`plugins/<name>`) to `github.com/[repo]` as [sha], its HEAD; returns the repository's URL. */
    fun commit(repo: String, sha: String, vararg plugins: Triple<String, PluginManifest, String>): String {
        plugins.forEach { (name, m, code) -> publish(m, code, "$repo/$sha/plugins/$name") }
        put("/repos/$repo/commits/HEAD", """{"sha":"$sha"}""")
        put("/repos/$repo/git/trees/$sha", """{"tree":[${plugins.joinToString { """{"path":"plugins/${it.first}/manifest.json"}""" }}]}""")
        return "https://github.com/$repo"
    }

    /** Lists these published folders on the dev server. */
    fun develop(vararg dirs: String) {
        devServer = true
        put("/index.json", """{"plugins":[${dirs.joinToString { JsonPrimitive("$it/manifest.json").toString() }}]}""")
    }

    /** [TestContainer.localOnlyHttp], with GitHub and the dev server answered from here. */
    fun http(): OkHttpClient = TestContainer.localOnlyHttp().newBuilder().apply {
        interceptors().add(0) { chain ->
            val u = chain.request().url
            val dev = u.port == DEV_PORT
            if (offline && u.port == server.port || dev && !devServer) throw java.net.ConnectException("offline")
            if (!dev && u.host !in GITHUB) return@add chain.proceed(chain.request())
            chain.proceed(chain.request().newBuilder().url(u.newBuilder().scheme("http").host(server.hostName).port(server.port).build()).build())
        }
    }.build()

    override fun close() { runCatching { server.shutdown() } }

    private companion object {
        val GITHUB = setOf("api.github.com", "raw.githubusercontent.com")
        /** scripts/plugins-dev.py (`BuildConfig.PLUGINS_DEV_URL`): a real one may be running on the developer's machine. */
        const val DEV_PORT = 8787
    }
}
