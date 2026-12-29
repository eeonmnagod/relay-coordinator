package com.discom.relaycoordinator.data

import com.discom.relaycoordinator.domain.CsvCodec
import com.discom.relaycoordinator.domain.RelayParsers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Optional online fetcher for publicly shared Google Sheet tabs via the CSV export endpoint.
 * Never stores or bundles Google service account private keys in the APK.
 */
object SheetCsvClient {

    suspend fun fetchTab(sheetUrlOrId: String, tabName: String): Result<List<RelayRecord>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val sheetId = RelayParsers.extractSpreadsheetId(sheetUrlOrId)
                    ?: error("Invalid Google Sheet URL or ID.")
                val encodedTab = URLEncoder.encode(tabName.trim().ifEmpty { "Form Responses 1" }, "UTF-8")
                val endpoint = "https://docs.google.com/spreadsheets/d/$sheetId/gviz/tq?tqx=out:csv&sheet=$encodedTab"
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    setRequestProperty("Accept", "text/csv")
                }
                try {
                    val code = conn.responseCode
                    if (code != HttpURLConnection.HTTP_OK) {
                        error(
                            "HTTP $code — ensure the sheet is shared as 'Anyone with the link can view' " +
                                "and tab '$tabName' exists, or import a local CSV offline."
                        )
                    }
                    val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use {
                        it.readText()
                    }
                    if (body.trimStart().startsWith("<!DOCTYPE html", ignoreCase = true) ||
                        body.trimStart().startsWith("<html", ignoreCase = true)
                    ) {
                        error(
                            "Sheet requires Google sign-in. Export the tab to CSV and use 'Import CSV (Offline)'."
                        )
                    }
                    CsvCodec.parseRelayCsv(body, fallbackTabName = tabName)
                } finally {
                    conn.disconnect()
                }
            }
        }
}
