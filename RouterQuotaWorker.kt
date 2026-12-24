package com.myrtr.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Background worker blueprint for real local router communication.
 *
 * NOTE: Every router model (Huawei HG630 V2, DG8045, DN8245V-56, ZTE H168N, etc.)
 * uses its own private local API endpoints on http://192.168.1.1 for:
 *   1. Authentication (cookie / CSRF token)
 *   2. Reading connected devices & per-device Tx/Rx bytes (if supported by firmware)
 *   3. Adding a MAC address to the Blocklist (MAC Filter) once usedGb >= quotaGb
 *
 * All communication stays strictly on your home Wi-Fi LAN — zero external servers.
 */
class RouterQuotaWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    override suspend fun doWork(): Result {
        val gatewayIp = inputData.getString("gateway_ip") ?: "192.168.1.1"
        return try {
            val req = Request.Builder()
                .url("http://$gatewayIp/")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) Result.success() else Result.retry()
            }
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
