package com.example.scaner

import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException

object NetworkClient {
    private val client = OkHttpClient()
    private val JSON = "application/json; charset=utf-8".toMediaType()

    var baseUrl: String = ""

    fun post(endpoint: String, jsonBody: String, callback: (Boolean, String?) -> Unit) {
        if (baseUrl.isEmpty()) {
            callback(false, "IP-адрес не настроен")
            return
        }

        val cleanBaseUrl = baseUrl.trimEnd('/')
        val cleanEndpoint = if (endpoint.startsWith("/")) endpoint else "/$endpoint"
        val url = "$cleanBaseUrl$cleanEndpoint"

        try {
            val body = jsonBody.toRequestBody(JSON)
            val request = Request.Builder().url(url).post(body).build()

            client.newCall(request).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    callback(false, e.message)
                }

                override fun onResponse(call: Call, response: Response) {
                    val responseData = response.body?.string()
                    callback(response.isSuccessful, responseData)
                }
            })
        } catch (e: Exception) {
            callback(false, "Некорректный URL или ошибка сети: ${e.message}")
        }
    }

    fun get(endpoint: String, callback: (Boolean, String?) -> Unit) {
        if (baseUrl.isEmpty()) {
            callback(false, "IP-адрес не настроен")
            return
        }

        val cleanBaseUrl = baseUrl.trimEnd('/')
        val cleanEndpoint = if (endpoint.startsWith("/")) endpoint else "/$endpoint"
        val url = "$cleanBaseUrl$cleanEndpoint"

        try {
            val request = Request.Builder().url(url).get().build()

            client.newCall(request).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    callback(false, e.message)
                }

                override fun onResponse(call: Call, response: Response) {
                    val responseData = response.body?.string()
                    callback(response.isSuccessful, responseData)
                }
            })
        } catch (e: Exception) {
            callback(false, "Некорректный URL или ошибка сети: ${e.message}")
        }
    }
}