package io.lawallet.wallet.testing

import com.whl.quickjs.android.QuickJSLoader
import com.whl.quickjs.wrapper.JSCallFunction
import com.whl.quickjs.wrapper.JSObject
import com.whl.quickjs.wrapper.QuickJSContext
import com.whl.quickjs.wrapper.QuickJSException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine

/** One function a plugin exports: gets the arguments the app passed, returns JSON (null: `undefined`). */
typealias JsFun = suspend FakeJsHost.(JsonArray) -> JsonElement?

/** `throw { code, message }` in a plugin, or what a rejected host call gives it. */
class JsError(val code: String?, message: String) : Exception(message)

/**
 * QuickJS for JVM tests. The engine's library has no desktop build, so its native calls are shadowed and a plugin is
 * written in Kotlin; everything on our side (JsPlugin, PluginHost, the registry) and the wrapper's own thread and
 * lifecycle checks are real. The prelude's JS, the memory limit and modules only run on a device (androidTest
 * `JsPluginTest`). Use: `@Config(shadows = [ShadowQuickJs::class, ShadowQuickJsLoader::class])` and [bundle].
 */
object FakeQuickJs {
    private val seq = AtomicInteger()
    internal val bundles = ConcurrentHashMap<String, Map<String, JsFun>>()
    /** Every engine started, in order. */
    val engines = CopyOnWriteArrayList<ShadowQuickJs>()
    val running get() = engines.count { !it.destroyed }

    /** The source of a plugin that exports these functions. Any other text is a bundle that doesn't parse. */
    fun bundle(vararg exports: Pair<String, JsFun>): String = "// test bundle ${seq.incrementAndGet()}".also { bundles[it] = mapOf(*exports) }

    fun reset() { bundles.clear(); engines.clear() }
}

/** The `host` a plugin gets (docs/plugin-api.md), over the same callbacks and wire format as JsPlugin's prelude. */
class FakeJsHost internal constructor(private val engine: ShadowQuickJs) {
    fun storeGet(key: String) = engine.sync("store.get", key)
    fun storeSet(key: String, value: String?) { engine.sync("store.set", key, value) }
    fun secretGet(key: String) = engine.sync("secrets.get", key)
    fun secretSet(key: String, value: String?) { engine.sync("secrets.set", key, value) }
    fun uuid() = engine.sync("uuid")!!
    suspend fun fetch(url: String, init: JsonObject = JsonObject(emptyMap())) = engine.async("fetch", JsonPrimitive(url), init).jsonObject
    suspend fun webLogin(url: String, extract: String = "null") = engine.async("webLogin", JsonPrimitive(url), JsonPrimitive(extract)).jsonPrimitive.content
    suspend fun prompt(options: JsonObject = JsonObject(emptyMap())) = engine.async("prompt", options).jsonObject
    /** A host function by name, for one that doesn't exist. */
    suspend fun call(name: String) = engine.async(name)
}

@Implements(QuickJSLoader::class)
class ShadowQuickJsLoader {
    companion object { @JvmStatic @Implementation fun init() = Unit }
}

/** The wrapper's native methods. Values cross as in the real one: strings, ints and booleans. */
@Implements(QuickJSContext::class)
class ShadowQuickJs {
    @RealObject private lateinit var real: QuickJSContext
    private val host = FakeJsHost(this)
    private val callbacks = HashMap<String, JSCallFunction>()
    private val pending = HashMap<Int, Continuation<String>>()
    private val seq = AtomicInteger()
    private var exports: Map<String, JsFun>? = null
    @Volatile var destroyed = false
        private set
    var memoryLimit = 0
        private set
    var stackLimit = 0
        private set
    /** The limits were set when the plugin's own code first ran. */
    var limitedBeforeCode = false
        private set

    @Implementation fun createRuntime(): Long = 1L.also { FakeQuickJs.engines += this }
    @Implementation fun createContext(runtime: Long): Long = 1L
    @Implementation fun setMemoryLimit(runtime: Long, size: Int) { memoryLimit = size }
    @Implementation fun setMaxStackSize(runtime: Long, size: Int) { stackLimit = size }
    @Implementation fun getGlobalObject(context: Long): JSObject = real.creator.newObject(real, 1L)
    @Implementation fun destroyContext(context: Long) { destroyed = true }
    @Implementation fun setProperty(context: Long, obj: Long, name: String, value: Any?) { callbacks[name] = value as JSCallFunction }
    @Implementation fun getProperty(context: Long, obj: Long, name: String): Any? =
        FUNCTIONS.indexOf(name).takeIf { it >= 0 }?.let { real.creator.newFunction(real, it + 10L, 0, 0) }

    @Implementation fun evaluate(context: Long, script: String, file: String): Any? = null
    @Implementation fun evaluateModule(context: Long, script: String, file: String): Any? {
        limitedBeforeCode = memoryLimit > 0 && stackLimit > 0
        exports = FakeQuickJs.bundles[real.moduleLoader.getModuleStringCode("plugin")] ?: throw QuickJSException("SyntaxError: unexpected token", true)
        return null
    }

    @Implementation fun call(context: Long, func: Long, thisObj: Long, thisTag: Int, args: Array<Any?>): Any? {
        when (FUNCTIONS[(func - 10).toInt()]) {
            "__invoke" -> invoke(args[0] as Int, args[1] as String, args[2] as String)
            "__resolve" -> pending.remove(args[0] as Int)?.let { p -> if (args[1] as Boolean) p.resume(args[2] as String) else p.resumeWithException(error(args[2] as String)) }
        }
        return null
    }

    /** Runs on the caller's (the plugin's) thread, and so does everything after a host call answers. */
    private fun invoke(id: Int, fn: String, args: String) {
        val block: suspend () -> JsonElement? = {
            val f = exports?.get(fn) ?: throw JsError("NOT_IMPLEMENTED", fn)
            host.f(Json.parseToJsonElement(args).jsonArray)
        }
        block.startCoroutine(Continuation(EmptyCoroutineContext) { r ->
            r.fold({ callbacks["__done"]!!.call(id, true, (it ?: JsonNull).toString()) }, { e ->
                callbacks["__done"]!!.call(id, false, buildJsonObject { put("code", (e as? JsError)?.code ?: "INTERNAL"); put("message", e.message) }.toString())
            })
        })
    }

    internal fun sync(name: String, vararg args: String?): String? {
        val r = callbacks["__host_sync"]!!.call(name, buildJsonArray { args.forEach { add(JsonPrimitive(it)) } }.toString()) as String? ?: return null
        if (r.startsWith("!")) throw error(r.drop(1))
        return Json.parseToJsonElement(r).jsonPrimitive.content
    }

    internal suspend fun async(name: String, vararg args: JsonElement): JsonElement = Json.parseToJsonElement(suspendCoroutine { k ->
        val id = seq.incrementAndGet()
        pending[id] = k
        callbacks["__host_async"]!!.call(id, name, JsonArray(args.toList()).toString())
    })

    private fun error(json: String) = Json.parseToJsonElement(json).jsonObject.let { JsError(it["code"]?.jsonPrimitive?.contentOrNull, it["message"]?.jsonPrimitive?.contentOrNull.orEmpty()) }

    private companion object { val FUNCTIONS = listOf("__invoke", "__resolve", "format") }
}
