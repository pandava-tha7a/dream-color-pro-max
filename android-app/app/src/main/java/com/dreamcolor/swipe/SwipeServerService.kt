package com.dreamcolor.swipe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URLDecoder
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets

class SwipeServerService : Service() {
    @Volatile
    private var seekRequestCount = 0

    @Volatile
    private var lastSeekRawPath = "none"

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var stopping = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Swipe command listener is running on port 8080")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        Thread(::serveRequests, "SwipeServer").apply {
            isDaemon = true
            start()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        START_STICKY

    override fun onDestroy() {
        stopping = true
        try {
            serverSocket?.close()
        } catch (exception: Exception) {
            Log.e(TAG, "Failed to close the swipe server socket", exception)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Swipe listener",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun serveRequests() {
        try {
            ServerSocket(PORT).use { socket ->
                serverSocket = socket
                while (!stopping) {
                    try {
                        socket.accept().use(::handleClient)
                    } catch (exception: Exception) {
                        if (!stopping) {
                            Log.e(TAG, "Failed to handle swipe server connection", exception)
                        }
                    }
                }
            }
        } catch (exception: Exception) {
            if (!stopping) {
                Log.e(TAG, "Failed to start swipe server on port $PORT", exception)
                stopSelf()
            }
        } finally {
            serverSocket = null
        }
    }

    private fun handleClient(client: Socket) {
        try {
            val requestLine = BufferedReader(InputStreamReader(client.getInputStream())).readLine()
            if (requestLine == null) {
                return
            }

            val requestParts = requestLine.split(' ', limit = 3)
            val method = requestParts.getOrNull(0).orEmpty()
            val path = requestParts.getOrNull(1).orEmpty()
            Log.i(TAG, "Received request path: $path")
            var statusLine = "HTTP/1.1 200 OK"
            val responseBody = if (method == "GET") {
                when (path.substringBefore('?')) {
                    "/next" -> {
                        SwipeAccessibilityService.instance?.swipeUp()
                        "OK"
                    }
                    "/back" -> {
                        SwipeAccessibilityService.instance?.swipeDown()
                        "OK"
                    }
                    "/seek" -> {
                        seekRequestCount++
                        lastSeekRawPath = path
                        val amount = parseIntQueryParameter(path, "amount")
                        if (amount == null || amount == 0) {
                            statusLine = "HTTP/1.1 400 Bad Request"
                            Log.w(TAG, "Invalid seek amount in request path: $path")
                            "Invalid seek amount"
                        } else {
                            val steps = maxOf(1, (kotlin.math.abs(amount.toLong()) / 10L).toInt())
                            SwipeAccessibilityService.instance
                                ?.doubleTapSeekSteps(amount > 0, steps)
                            "OK"
                        }
                    }
                    "/skip" -> {
                        SwipeAccessibilityService.instance?.triggerAutoSkipNow()
                        "OK"
                    }
                    "/ping" -> {
                        val status = SwipeAccessibilityService.instance?.statusText()
                            ?: "OK shortForm=false longForm=false pkg=unknown " +
                            "playerBounds=none lastSeek=none steps=0 method=none " +
                            "completed=false reason=service_unavailable autoSkips=0"
                        "$status seekReqs=$seekRequestCount lastSeekRawPath=$lastSeekRawPath"
                    }
                    else -> "OK"
                }
            } else {
                "OK"
            }

            val body = responseBody.toByteArray(Charsets.UTF_8)
            val responseHeaders = "$statusLine\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Connection: close\r\n" +
                "Content-Type: text/plain; charset=utf-8\r\n\r\n"
            client.getOutputStream().apply {
                write(responseHeaders.toByteArray(Charsets.UTF_8))
                write(body)
                flush()
            }
        } catch (exception: Exception) {
            Log.e(TAG, "Failed to handle swipe server request", exception)
        } finally {
            try {
                client.close()
            } catch (exception: Exception) {
                Log.e(TAG, "Failed to close swipe server client socket", exception)
            }
        }
    }

    private fun parseIntQueryParameter(path: String, name: String): Int? =
        path.substringAfter('?', missingDelimiterValue = "")
            .split('&')
            .firstOrNull {
                decodeQueryComponent(it.substringBefore('=')) == name
            }
            ?.substringAfter('=', missingDelimiterValue = "")
            ?.let(::decodeQueryComponent)
            ?.trim()
            ?.toIntOrNull()

    private fun decodeQueryComponent(value: String): String? =
        try {
            URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        } catch (exception: IllegalArgumentException) {
            Log.w(TAG, "Invalid URL-encoded query component", exception)
            null
        }

    companion object {
        private const val TAG = "SwipeServerService"
        private const val CHANNEL_ID = "swipe_server"
        private const val NOTIFICATION_ID = 1
        private const val PORT = 8080
    }
}
