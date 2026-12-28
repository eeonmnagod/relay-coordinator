package com.discom.relaycoordinator.ota

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed class OtaCheckOutcome {
    data class Updated(val status: OtaStatus) : OtaCheckOutcome()
    data class AlreadyLatest(val status: OtaStatus) : OtaCheckOutcome()
    data class Failed(val reason: String, val status: OtaStatus) : OtaCheckOutcome()
}

/**
 * Offline-first OTA Bundle Manager:
 * - Always seeds from APK `assets/ota/` (works 100% offline from first launch).
 * - Checks `manifest.json` over HTTPS when online, verifies SHA-256 digests + JS smoke test,
 *   and atomically caches the latest bundle in `filesDir/ota/` without needing an APK update.
 */
class OtaManager(
    context: Context,
    val jsEvaluator: OtaJsEvaluator = OtaJsEvaluator(context.applicationContext)
) {
    private val appContext = context.applicationContext
    private val otaDir = File(appContext.filesDir, "ota")
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var manifestUrl: String
        get() = prefs.getString(KEY_MANIFEST_URL, OtaStatus.DEFAULT_MANIFEST_URL)
            ?: OtaStatus.DEFAULT_MANIFEST_URL
        set(value) = prefs.edit().putString(KEY_MANIFEST_URL, value.trim()).apply()

    private var lastCheckedLabel: String
        get() = prefs.getString(KEY_LAST_CHECKED, "Not checked yet") ?: "Not checked yet"
        set(value) = prefs.edit().putString(KEY_LAST_CHECKED, value).apply()

    @Volatile
    var currentStatus: OtaStatus = OtaStatus(manifestUrl = manifestUrl, lastCheckedLabel = lastCheckedLabel)
        private set

    suspend fun initializeOfflineBundle(): OtaStatus = withContext(Dispatchers.IO) {
        val cachedManifestFile = File(otaDir, "manifest.json")
        val cachedConfigFile = File(otaDir, "relay_config.json")
        val cachedEngineFile = File(otaDir, "relay_engine.js")

        if (cachedManifestFile.exists() && cachedConfigFile.exists() && cachedEngineFile.exists()) {
            val loaded = runCatching {
                val manifest = OtaManifest.fromJson(cachedManifestFile.readText(Charsets.UTF_8))
                val configText = cachedConfigFile.readText(Charsets.UTF_8)
                val engineText = cachedEngineFile.readText(Charsets.UTF_8)

                val cfgOk = manifest.configSha256.isBlank() || sha256(configText) == manifest.configSha256
                val engOk = manifest.engineSha256.isBlank() || sha256(engineText) == manifest.engineSha256
                require(cfgOk && engOk) { "Cached OTA checksum mismatch" }

                val config = OtaRelayConfig.fromJson(configText)
                OtaConfigHolder.current = config
                val jsReady = jsEvaluator.loadEngine(engineText)
                OtaStatus(
                    bundleVersion = manifest.bundleVersion,
                    source = "OTA Cached",
                    sourceCommit = manifest.sourceCommit,
                    updatedAt = manifest.updatedAt,
                    engineActive = jsReady,
                    lastCheckedLabel = lastCheckedLabel,
                    manifestUrl = manifestUrl
                )
            }.getOrNull()

            if (loaded != null) {
                currentStatus = loaded
                return@withContext loaded
            } else {
                // Corrupt cache -> discard and fall back cleanly to APK assets
                otaDir.deleteRecursively()
            }
        }

        loadBundledAssets()
    }

    private suspend fun loadBundledAssets(): OtaStatus {
        val fallback = runCatching {
            val manifestText = readAsset("ota/manifest.json")
            val configText = readAsset("ota/relay_config.json")
            val engineText = readAsset("ota/relay_engine.js")

            val manifest = OtaManifest.fromJson(manifestText)
            val config = OtaRelayConfig.fromJson(configText)
            OtaConfigHolder.current = config
            val jsReady = jsEvaluator.loadEngine(engineText)

            OtaStatus(
                bundleVersion = manifest.bundleVersion,
                source = "Bundled",
                sourceCommit = manifest.sourceCommit,
                updatedAt = manifest.updatedAt,
                engineActive = jsReady,
                lastCheckedLabel = lastCheckedLabel,
                manifestUrl = manifestUrl
            )
        }.getOrElse {
            OtaConfigHolder.current = OtaRelayConfig()
            OtaStatus(
                bundleVersion = 1,
                source = "Built-in Fallback",
                sourceCommit = "builtin",
                updatedAt = "Built-in",
                engineActive = false,
                lastCheckedLabel = lastCheckedLabel,
                manifestUrl = manifestUrl
            )
        }
        currentStatus = fallback
        return fallback
    }

    suspend fun checkAndApplyUpdate(force: Boolean = false): OtaCheckOutcome = withContext(Dispatchers.IO) {
        val urlStr = manifestUrl.trim().ifEmpty { OtaStatus.DEFAULT_MANIFEST_URL }
        val result = runCatching {
            val manifestJson = httpGetText(urlStr)
            val remoteManifest = OtaManifest.fromJson(manifestJson)

            val stamp = SimpleDateFormat("dd MMM HH:mm", Locale.US).format(Date())
            lastCheckedLabel = stamp

            val localManifest = readLocalManifest()
            val sameBundle = localManifest != null &&
                remoteManifest.bundleVersion <= localManifest.bundleVersion &&
                remoteManifest.configSha256 == localManifest.configSha256 &&
                remoteManifest.engineSha256 == localManifest.engineSha256

            if (!force && sameBundle) {
                currentStatus = currentStatus.copy(lastCheckedLabel = stamp)
                return@runCatching OtaCheckOutcome.AlreadyLatest(currentStatus)
            }

            val baseUrl = urlStr.substringBeforeLast('/') + "/"
            val configText = httpGetText(baseUrl + remoteManifest.configFile)
            val engineText = httpGetText(baseUrl + remoteManifest.engineFile)

            if (remoteManifest.configSha256.isNotBlank()) {
                require(sha256(configText) == remoteManifest.configSha256) {
                    "Config SHA-256 verification failed"
                }
            }
            if (remoteManifest.engineSha256.isNotBlank()) {
                require(sha256(engineText) == remoteManifest.engineSha256) {
                    "Engine SHA-256 verification failed"
                }
            }

            // Validate JSON parses cleanly before applying
            val parsedConfig = OtaRelayConfig.fromJson(configText)

            // Smoke test new JS engine inside sandboxed WebView
            val jsOk = jsEvaluator.loadEngine(engineText)
            require(jsOk) { "Downloaded OTA JS engine failed verification" }

            // Atomically persist validated OTA bundle locally for offline use
            otaDir.mkdirs()
            val stagingDir = File(appContext.filesDir, "ota_staging").apply {
                deleteRecursively()
                mkdirs()
            }
            File(stagingDir, "manifest.json").writeText(manifestJson, Charsets.UTF_8)
            File(stagingDir, "relay_config.json").writeText(configText, Charsets.UTF_8)
            File(stagingDir, "relay_engine.js").writeText(engineText, Charsets.UTF_8)

            File(stagingDir, "manifest.json").copyTo(File(otaDir, "manifest.json"), overwrite = true)
            File(stagingDir, "relay_config.json").copyTo(File(otaDir, "relay_config.json"), overwrite = true)
            File(stagingDir, "relay_engine.js").copyTo(File(otaDir, "relay_engine.js"), overwrite = true)
            stagingDir.deleteRecursively()

            OtaConfigHolder.current = parsedConfig
            val updatedStatus = OtaStatus(
                bundleVersion = remoteManifest.bundleVersion,
                source = "OTA Live",
                sourceCommit = remoteManifest.sourceCommit,
                updatedAt = remoteManifest.updatedAt,
                engineActive = true,
                lastCheckedLabel = stamp,
                manifestUrl = urlStr
            )
            currentStatus = updatedStatus
            OtaCheckOutcome.Updated(updatedStatus)
        }

        result.getOrElse { err ->
            // Restore active local engine if smoke test disturbed it
            if (!jsEvaluator.isEngineReady()) {
                initializeOfflineBundle()
            }
            OtaCheckOutcome.Failed(err.message ?: "OTA check failed", currentStatus)
        }
    }

    suspend fun resetToBundled(): OtaStatus = withContext(Dispatchers.IO) {
        otaDir.deleteRecursively()
        loadBundledAssets()
    }

    private fun readLocalManifest(): OtaManifest? {
        val cached = File(otaDir, "manifest.json")
        if (cached.exists()) {
            return runCatching { OtaManifest.fromJson(cached.readText(Charsets.UTF_8)) }.getOrNull()
        }
        return runCatching { OtaManifest.fromJson(readAsset("ota/manifest.json")) }.getOrNull()
    }

    private fun readAsset(assetPath: String): String {
        return appContext.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun httpGetText(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 12_000
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                error("HTTP $code from $urlStr")
            }
            return BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use {
                it.readText()
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun sha256(text: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val PREFS_NAME = "ota_prefs"
        private const val KEY_MANIFEST_URL = "manifest_url"
        private const val KEY_LAST_CHECKED = "last_checked"
    }
}
