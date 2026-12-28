// AM (DISCORD) -->

// Original library from https://github.com/dead8309/KizzyRPC (Thank you)
// Thank you to the 最高 man for the refactored and simplified code
// https://github.com/saikou-app/saikou
package eu.kanade.tachiyomi.data.connections.discord

import exh.log.xLogE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import timber.log.Timber
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

sealed interface DiscordWebSocket : CoroutineScope {
    suspend fun sendActivity(presence: Presence)
    fun close()
}

open class DiscordWebSocketImpl(
    private val token: String,
    // KMK --> Keep construction injectable without changing the normal client or retry policy.
    private val socketFactory: WebSocket.Factory = client,
    // KMK <--
) : DiscordWebSocket {

    private val json = Json {
        encodeDefaults = true
        allowStructuredMapKeys = true
        ignoreUnknownKeys = true
    }

    companion object {
        private const val TAG = "DiscordWebSocket"

        private val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private val request = Request.Builder()
        .url("wss://gateway.discord.gg/?encoding=json&v=10")
        .build()

    // KMK --> A deliberately closed client must never reconnect with its retained token.
    private enum class ConnectionState { CONNECTING, CONNECTED, CLOSED }

    private val lifecycleLock = Any()
    private val lifecycleJob = SupervisorJob()
    override val coroutineContext: CoroutineContext = lifecycleJob + Dispatchers.IO
    private val connectionState = MutableStateFlow(ConnectionState.CONNECTING)
    private val closed: Boolean get() = connectionState.value == ConnectionState.CLOSED

    @Volatile
    private var webSocket: WebSocket? = null
    private var currentListener: Listener? = null

    init {
        openConnection()
    }

    private fun openConnection() = synchronized(lifecycleLock) {
        if (closed) return@synchronized
        val listener = Listener()
        currentListener = listener
        val socket = socketFactory.newWebSocket(request, listener)
        // Also handle a factory callback closing/replacing this connection before it returns.
        if (closed || currentListener !== listener) {
            socket.cancel()
        } else {
            webSocket = socket
        }
    }
    // KMK <--

    private fun sendIdentify() {
        val response = Identity.Response(
            op = 2,
            d = Identity(
                token = token,
                properties = Identity.Properties(
                    os = "windows",
                    browser = "Chrome",
                    device = "disco",
                ),
                compress = false,
                intents = 0,
            ),
        )
        webSocket?.send(json.encodeToString(response))
    }

    @Suppress("MagicNumber")
    override fun close() {
        // KMK --> Serialize terminal close with reconnect admission and wake activity waiters.
        synchronized(lifecycleLock) {
            if (closed) return
            connectionState.value = ConnectionState.CLOSED
            lifecycleJob.cancel()
            val socket = webSocket
            webSocket = null
            currentListener = null
            Timber.tag(TAG).i("Closing Discord WebSocket, sending offline status")
            socket?.send(
                json.encodeToString(
                    Presence.Response(
                        op = OpCode.DISPATCH.value.toLong(),
                        d = Presence(status = "offline"),
                    ),
                ),
            )
            socket?.close(4000, "Interrupt")
        }
        // KMK <--
    }

    override suspend fun sendActivity(presence: Presence) {
        try {
            // Wait for connection with a 30-second timeout
            // KMK --> Closing a connecting client releases its pending presence update immediately.
            val state = withTimeout(30_000) {
                connectionState.first { it != ConnectionState.CONNECTING }
            }
            if (state == ConnectionState.CLOSED) return
            // KMK <--
            Timber.tag(TAG).i("Sending ${OpCode.PRESENCE_UPDATE}")
            val response = Presence.Response(
                op = OpCode.PRESENCE_UPDATE.value.toLong(),
                d = presence,
            )
            val message = json.encodeToString(response)
            // KMK --> Do not race a completed close with a final presence update.
            val rtn = synchronized(lifecycleLock) {
                if (closed) return
                webSocket?.send(message)
            }
            // KMK <--
            if (rtn != true) xLogE("Failed to send ${OpCode.PRESENCE_UPDATE}")
        } catch (e: TimeoutCancellationException) {
            // KMK -->
            Timber.tag(TAG).e("Timeout waiting for Discord connection - skipping activity update")
            // KMK <--
            // KMK --> A caller cancellation must not resume its stale activity work.
        } catch (e: CancellationException) {
            throw e
            // KMK <--
        } catch (e: Exception) {
            // KMK -->
            Timber.tag(TAG).e("Error sending Discord activity")
            // KMK <--
        }
    }

    inner class Listener : WebSocketListener() {
        private var seq: Int? = null
        private var heartbeatInterval: Long? = null

        // KMK --> Every heartbeat belongs to the lifetime of this client.
        var scope = CoroutineScope(SupervisorJob(lifecycleJob) + Dispatchers.IO)
        // KMK <--

        private fun sendHeartBeat(sendIdentify: Boolean) {
            scope.cancel()
            // KMK -->
            scope = CoroutineScope(SupervisorJob(lifecycleJob) + Dispatchers.IO)
            // KMK <--
            scope.launch {
                delay(heartbeatInterval!!)
                // KMK --> A resumed heartbeat cannot revive a closed/replaced connection.
                synchronized(lifecycleLock) {
                    if (!closed && currentListener === this@Listener) {
                        webSocket?.send("{\"op\":1, \"d\":$seq}")
                    }
                }
                // KMK <--
            }
            if (sendIdentify) sendIdentify()
        }

        @Suppress("MagicNumber")
        override fun onMessage(webSocket: WebSocket, text: String) {
            // KMK --> Late callbacks after explicit close must not process even a READY/HELLO.
            if (closed) return
            // KMK <--

            val map = json.decodeFromString<Res>(text)
            // KMK --> Serialize state changes and sends with the terminal close.
            synchronized(lifecycleLock) {
                if (closed || currentListener !== this) return
                seq = map.s

                when (map.op) {
                    OpCode.HELLO.value -> {
                        map.d
                        heartbeatInterval = map.d.jsonObject["heartbeat_interval"]!!.jsonPrimitive.long
                        sendHeartBeat(true)
                    }
                    OpCode.DISPATCH.value -> if (map.t == "READY") {
                        connectionState.value = ConnectionState.CONNECTED
                    }
                    OpCode.HEARTBEAT.value -> {
                        if (scope.isActive) scope.cancel()
                        webSocket.send("{\"op\":1, \"d\":$seq}")
                    }

                    OpCode.HEARTBEAT_ACK.value -> sendHeartBeat(false)
                    OpCode.RECONNECT.value -> webSocket.close(400, "Reconnect")
                    OpCode.INVALID_SESSION.value -> sendHeartBeat(true)
                }
            }
            // KMK <--
        }

        @Suppress("MagicNumber")
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            // KMK -->
            Timber.tag(TAG).i("Server closed with code $code")
            // KMK <--
            if (code == 4000) {
                scope.cancel()
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            // KMK -->
            Timber.tag(TAG).e("Discord WebSocket failed")
            // KMK <--
            // KMK --> An intentional close is terminal regardless of the later I/O error message.
            synchronized(lifecycleLock) {
                scope.cancel()
                if (closed || currentListener !== this) return
                if (t.message != "Interrupt") {
                    openConnection()
                }
            }
            // KMK <--
        }
    }
}
// <-- AM (DISCORD)
