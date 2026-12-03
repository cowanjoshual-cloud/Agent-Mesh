package com.example.network

import com.example.model.HistoryResponse
import com.example.model.TransportStatus
import com.example.model.WirePacket
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

class MeshTransportClient(
    private val scope: CoroutineScope,
    private val onStatusChanged: (TransportStatus, String) -> Unit,
    private val onHistoryLoaded: (List<WirePacket>) -> Unit,
    private val onPacketReceived: (WirePacket) -> Unit
) {
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val packetAdapter = moshi.adapter(WirePacket::class.java)
    private val historyAdapter = moshi.adapter(HistoryResponse::class.java)

    private val okHttpClient = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    @Volatile
    private var activeWebSocket: WebSocket? = null

    @Volatile
    private var shouldRun = false

    private var connectJob: Job? = null

    fun start(hubHost: String, httpPort: Int, wsPort: Int, operatorName: String, authToken: String = "") {
        stop()
        val cleanToken = authToken.trim()
        val host = hubHost.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .removePrefix("ws://")
            .removePrefix("wss://")
            .substringBefore("/")
            .substringBefore(":")
            .trim()
        if (host.isEmpty()) {
            onStatusChanged(TransportStatus.DISCONNECTED, "Tap to connect to a room")
            return
        }
        shouldRun = true
        connectJob = scope.launch(Dispatchers.IO) {
            var backoffMs = 1500L
            while (isActive && shouldRun) {
                onStatusChanged(TransportStatus.CONNECTING, "Connecting to $host:$wsPort…")
                fetchHistory(host, httpPort, cleanToken)
                val connected = openSocketAndWait(host, wsPort, operatorName, cleanToken)
                if (!shouldRun) break
                if (connected) {
                    backoffMs = 1500L
                }
                onStatusChanged(TransportStatus.CONNECTING, "Reconnecting to $host:$wsPort…")
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(10_000L)
            }
        }
    }

    private fun fetchHistory(host: String, httpPort: Int, authToken: String) {
        val url = "http://$host:$httpPort/api/messages"
        val requestBuilder = Request.Builder().url(url).get()
        if (authToken.isNotEmpty()) {
            requestBuilder.header("Authorization", "Bearer $authToken")
        }
        val request = requestBuilder.build()
        runCatching {
            okHttpClient.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) {
                    val bodyStr = resp.body?.string().orEmpty()
                    val parsed = historyAdapter.fromJson(bodyStr)
                    if (parsed != null) {
                        onHistoryLoaded(parsed.messages)
                    }
                }
            }
        }
    }

    private suspend fun openSocketAndWait(
        host: String,
        wsPort: Int,
        operatorName: String,
        authToken: String
    ): Boolean {
        val signal = kotlinx.coroutines.CompletableDeferred<Boolean>()
        var didOpen = false
        val wsUrl = "ws://$host:$wsPort/ws"
        val requestBuilder = Request.Builder().url(wsUrl)
        if (authToken.isNotEmpty()) {
            requestBuilder.header("Authorization", "Bearer $authToken")
        }
        val request = requestBuilder.build()

        val ws = okHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                didOpen = true
                onStatusChanged(TransportStatus.CONNECTED, "Live · $host:$wsPort")
                val presence = WirePacket(
                    type = "presence",
                    name = operatorName,
                    host = "android"
                )
                webSocket.send(packetAdapter.toJson(presence))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val packet = runCatching { packetAdapter.fromJson(text) }.getOrNull() ?: return
                onPacketReceived(packet)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!signal.isCompleted) signal.complete(didOpen)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                onStatusChanged(
                    TransportStatus.ERROR,
                    t.localizedMessage?.take(64) ?: "Socket connection failed"
                )
                if (!signal.isCompleted) signal.complete(didOpen)
            }
        })

        activeWebSocket = ws
        return try {
            signal.await()
        } finally {
            activeWebSocket = null
        }
    }

    fun sendPacket(packet: WirePacket): Boolean {
        val json = packetAdapter.toJson(packet)
        return activeWebSocket?.send(json) ?: false
    }

    fun stop() {
        shouldRun = false
        connectJob?.cancel()
        connectJob = null
        runCatching { activeWebSocket?.close(1000, "Client stopped") }
        activeWebSocket = null
    }
}
