package com.discom.relaycoordinator.ota

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.discom.relaycoordinator.data.FaultType
import com.discom.relaycoordinator.data.HighSetResult
import com.discom.relaycoordinator.data.RelayRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

data class JsTccCurve(
    val id: Long,
    val isDashed: Boolean,
    val maxPhysBase: Double?,
    val points: List<Pair<Double, Double>>
)

/**
 * Sandboxed offline WebView JS evaluator executing `ota/relay_engine.js`.
 *
 * Security & Play Store compliance:
 * - Zero @JavascriptInterface native bridges
 * - blockNetworkLoads = true, allowFileAccess = false, allowContentAccess = false
 * - Runs completely offline inside an isolated memory HTML container
 */
class OtaJsEvaluator(context: Context) {

    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private var webView: WebView? = null
    private var ready: Boolean = false

    suspend fun loadEngine(jsSource: String): Boolean = mutex.withLock {
        withContext(Dispatchers.Main) {
            runCatching {
                ready = false
                val wv = ensureWebView()
                val html = buildHtmlWrapper(jsSource)
                val loaded = withTimeoutOrNull(4_000L) {
                    suspendCancellableCoroutine<Boolean> { cont ->
                        wv.webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (cont.isActive) cont.resume(true)
                            }
                        }
                        wv.loadDataWithBaseURL(
                            "https://ota.local/",
                            html,
                            "text/html",
                            "UTF-8",
                            null
                        )
                    }
                } ?: false

                if (!loaded) return@runCatching false

                val pingRaw = evalJsLocked("JSON.stringify(window.RelayOtaEngine ? window.RelayOtaEngine.dispatch('ping', {}) : {ok:false})")
                val ok = pingRaw?.let { JSONObject(it).optBoolean("ok", false) } ?: false
                ready = ok
                ok
            }.getOrDefault(false)
        }
    }

    suspend fun isEngineReady(): Boolean = mutex.withLock { ready }

    suspend fun runAudit(
        records: List<RelayRecord>,
        ssUpstreamMap: Map<String, String>,
        marginSec: Double,
        config: OtaRelayConfig
    ): List<RelayRecord>? = mutex.withLock {
        if (!ready || records.isEmpty()) return@withLock null
        withContext(Dispatchers.Main) {
            runCatching {
                val payload = JSONObject().apply {
                    put("records", JSONArray().apply { records.forEach { put(it.toJson()) } })
                    put("ssUpstreamMap", JSONObject(ssUpstreamMap))
                    put("marginSec", marginSec)
                    put("config", configJsonObject(config))
                }
                val raw = evalJsLocked(
                    "JSON.stringify(window.RelayOtaEngine.dispatch('audit', ${payload}))"
                ) ?: return@runCatching null
                val arr = JSONArray(raw)
                (0 until arr.length()).map { i -> arr.getJSONObject(i).toRelayRecord() }
            }.getOrNull()
        }
    }

    suspend fun calculateHighSet(
        upRow: RelayRecord,
        downRow: RelayRecord,
        faultType: FaultType,
        marginSec: Double,
        config: OtaRelayConfig
    ): HighSetResult? = mutex.withLock {
        if (!ready) return@withLock null
        withContext(Dispatchers.Main) {
            runCatching {
                val payload = JSONObject().apply {
                    put("upRow", upRow.toJson())
                    put("downRow", downRow.toJson())
                    put("faultType", faultType.key)
                    put("marginSec", marginSec)
                    put("config", configJsonObject(config))
                }
                val raw = evalJsLocked(
                    "JSON.stringify(window.RelayOtaEngine.dispatch('highSet', ${payload}))"
                ) ?: return@runCatching null
                val o = JSONObject(raw)
                HighSetResult(
                    finalLimitA = o.optDoubleOrNull("finalLimitA"),
                    mathLimitA = o.optDoubleOrNull("mathLimitA"),
                    ceilingLimitA = o.optDoubleOrNull("ceilingLimitA"),
                    physicalCeilingA = o.optDoubleOrNull("physicalCeilingA"),
                    transRatio = o.optDouble("transRatio", 1.0),
                    message = o.optString("message", "")
                )
            }.getOrNull()
        }
    }

    suspend fun evaluateTccPlot(
        relays: List<RelayRecord>,
        baseVoltageKv: Double,
        faultType: FaultType,
        sampleCurrents: DoubleArray,
        showMpptcl: Boolean,
        config: OtaRelayConfig
    ): List<JsTccCurve>? = mutex.withLock {
        if (!ready) return@withLock null
        withContext(Dispatchers.Main) {
            runCatching {
                val payload = JSONObject().apply {
                    put("relays", JSONArray().apply { relays.forEach { put(it.toJson()) } })
                    put("baseVoltageKv", baseVoltageKv)
                    put("faultType", faultType.key)
                    put("sampleCurrents", JSONArray().apply { sampleCurrents.forEach { put(it) } })
                    put("showMpptcl", showMpptcl)
                    put("config", configJsonObject(config))
                }
                val raw = evalJsLocked(
                    "JSON.stringify(window.RelayOtaEngine.dispatch('tccPlot', ${payload}))"
                ) ?: return@runCatching null
                val arr = JSONArray(raw)
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    val ptsArr = o.getJSONArray("points")
                    val pts = ArrayList<Pair<Double, Double>>(ptsArr.length())
                    for (j in 0 until ptsArr.length()) {
                        val p = ptsArr.getJSONArray(j)
                        pts.add(p.getDouble(0) to p.getDouble(1))
                    }
                    JsTccCurve(
                        id = o.optLong("id", -1L),
                        isDashed = o.optBoolean("isDashed", false),
                        maxPhysBase = o.optDoubleOrNull("maxPhysBase"),
                        points = pts
                    )
                }
            }.getOrNull()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebView(): WebView {
        webView?.let { return it }
        return WebView(appContext).apply {
            settings.apply {
                javaScriptEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                blockNetworkLoads = true
                blockNetworkImage = true
                cacheMode = WebSettings.LOAD_NO_CACHE
                domStorageEnabled = false
            }
            webView = this
        }
    }

    private suspend fun evalJsLocked(script: String): String? {
        val wv = webView ?: return null
        val resultLiteral = withTimeoutOrNull(3_000L) {
            suspendCancellableCoroutine<String?> { cont ->
                wv.evaluateJavascript(script) { value ->
                    if (cont.isActive) cont.resume(value)
                }
            }
        } ?: return null

        if (resultLiteral == "null" || resultLiteral == "undefined") return null
        // WebView evaluateJavascript returns a JSON-encoded string literal when JS returns a string
        return runCatching {
            JSONObject("{\"v\":$resultLiteral}").optString("v", resultLiteral)
        }.getOrDefault(resultLiteral)
    }

    private fun buildHtmlWrapper(jsSource: String): String {
        val safeJs = jsSource.replace("</script>", "<\\/script>", ignoreCase = true)
        return "<!doctype html><html><head><meta charset='utf-8'><script>$safeJs</script></head><body></body></html>"
    }

    private fun configJsonObject(config: OtaRelayConfig): JSONObject {
        return runCatching {
            if (config.rawJson.isNotBlank() && config.rawJson != "{}") JSONObject(config.rawJson)
            else JSONObject()
        }.getOrElse { JSONObject() }
    }

    private fun JSONObject.putNullable(key: String, value: Double?) {
        if (value == null || value.isNaN()) put(key, JSONObject.NULL) else put(key, value)
    }

    private fun JSONObject.optDoubleOrNull(key: String): Double? {
        if (!has(key) || isNull(key)) return null
        val v = optDouble(key, Double.NaN)
        return if (v.isNaN()) null else v
    }

    private fun RelayRecord.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("division", division)
        put("substation", substation)
        put("feeder", feeder)
        put("voltage", voltage)
        putNullable("ctA", ctA)
        put("curve", curve)
        putNullable("ptrMva", ptrMva)
        putNullable("ptrZPct", ptrZPct)
        putNullable("ptrNgrOhms", ptrNgrOhms)
        putNullable("maxNgrEfA", maxNgrEfA)
        putNullable("ocPickupA", ocPickupA)
        putNullable("ocTms", ocTms)
        putNullable("ocInstA", ocInstA)
        putNullable("efPickupA", efPickupA)
        putNullable("efTms", efTms)
        putNullable("efInstA", efInstA)
        put("hierarchy", hierarchy)
        put("parentRelay", parentRelay)
        put("upstreamRef", upstreamRef)
        put("ocHsCheck100ms", ocHsCheck100ms)
        putNullable("recOcHsLimitA", recOcHsLimitA)
        put("ocTmsCheck", ocTmsCheck)
        put("efHsCheck100ms", efHsCheck100ms)
        putNullable("recEfHsLimitA", recEfHsLimitA)
        put("efTmsCheck", efTmsCheck)
        put("auditNote", auditNote)
    }

    private fun JSONObject.toRelayRecord(): RelayRecord = RelayRecord(
        id = optLong("id", 0L),
        division = optString("division", "General"),
        substation = optString("substation", ""),
        feeder = optString("feeder", ""),
        voltage = optString("voltage", "11 kV"),
        ctA = optDoubleOrNull("ctA"),
        curve = optString("curve", "1.3 Sec curve"),
        ptrMva = optDoubleOrNull("ptrMva"),
        ptrZPct = optDoubleOrNull("ptrZPct"),
        ptrNgrOhms = optDoubleOrNull("ptrNgrOhms"),
        maxNgrEfA = optDoubleOrNull("maxNgrEfA"),
        ocPickupA = optDoubleOrNull("ocPickupA"),
        ocTms = optDoubleOrNull("ocTms"),
        ocInstA = optDoubleOrNull("ocInstA"),
        efPickupA = optDoubleOrNull("efPickupA"),
        efTms = optDoubleOrNull("efTms"),
        efInstA = optDoubleOrNull("efInstA"),
        hierarchy = optString("hierarchy", ""),
        parentRelay = optString("parentRelay", ""),
        upstreamRef = optString("upstreamRef", "Root / Source"),
        ocHsCheck100ms = optString("ocHsCheck100ms", "N/A"),
        recOcHsLimitA = optDoubleOrNull("recOcHsLimitA"),
        ocTmsCheck = optString("ocTmsCheck", "PASS"),
        efHsCheck100ms = optString("efHsCheck100ms", "N/A"),
        recEfHsLimitA = optDoubleOrNull("recEfHsLimitA"),
        efTmsCheck = optString("efTmsCheck", "PASS"),
        auditNote = optString("auditNote", "")
    )
}
