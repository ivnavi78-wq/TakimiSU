package eu.kanade.tachiyomi.data.connections.discord

import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

// KMK -->
class DiscordWebSocketLifecycleTest {
    private val hello = """{"op":10,"d":{"heartbeat_interval":60000},"s":null,"t":null}"""

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `explicit close cancels heartbeat releases pending activity and rejects late reconnect callbacks`() = runTest {
        val socket = mockk<WebSocket>(relaxed = true)
        val listeners = mutableListOf<WebSocketListener>()
        val factory = object : WebSocket.Factory {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                listeners.add(listener)
                return socket
            }
        }
        val connection = DiscordWebSocketImpl("fixture-token", factory)
        try {
            var continuedAfterCancellation = false
            val cancelledActivity = launch {
                connection.sendActivity(Presence(status = "online"))
                continuedAfterCancellation = true
            }
            val activity = launch { connection.sendActivity(Presence(status = "online")) }
            runCurrent()
            assertFalse(activity.isCompleted)
            cancelledActivity.cancelAndJoin()
            assertFalse(continuedAfterCancellation)
            val listener = listeners.single() as DiscordWebSocketImpl.Listener
            listener.onMessage(socket, hello)
            val heartbeatScope = listener.scope
            assertTrue(heartbeatScope.isActive)

            connection.close()
            runCurrent()

            assertFalse(connection.isActive)
            assertFalse(heartbeatScope.isActive)
            assertTrue(activity.isCompleted)
            listener.onFailure(socket, IOException("Fixture network failure during close"), null)
            listener.onMessage(socket, hello)
            listener.onMessage(socket, """{"op":0,"d":{},"s":1,"t":"READY"}""")
            connection.close()

            assertEquals(1, listeners.size)
            verify(exactly = 1) { socket.close(4000, "Interrupt") }
            // One identify and one offline message; late callbacks never send new credentials/activity.
            verify(exactly = 2) { socket.send(any<String>()) }
        } finally {
            connection.close()
        }
    }

    @Test
    fun `a reconnect socket returned after terminal close is cancelled instead of being installed`() {
        val initial = mockk<WebSocket>(relaxed = true)
        val replacement = mockk<WebSocket>(relaxed = true)
        val listeners = mutableListOf<WebSocketListener>()
        lateinit var connection: DiscordWebSocketImpl
        val factory = object : WebSocket.Factory {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                listeners.add(listener)
                if (listeners.size == 1) return initial
                // Simulate close during socket creation, before the factory hands the socket back.
                connection.close()
                return replacement
            }
        }
        connection = DiscordWebSocketImpl("fixture-token", factory)
        try {
            listeners.first().onFailure(initial, IOException("Fixture active connection failure"), null)

            assertEquals(2, listeners.size)
            assertFalse(connection.isActive)
            verify(exactly = 1) { replacement.cancel() }
            listeners.last().onFailure(replacement, IOException("Fixture late replacement failure"), null)
            listeners.first().onFailure(initial, IOException("Fixture late original failure"), null)
            assertEquals(2, listeners.size)
        } finally {
            connection.close()
        }
    }
}
// KMK <--
