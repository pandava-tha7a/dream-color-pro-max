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
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

class SwipeServerService : Service() {
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var stopping = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("On-device camera & swipe controller active (port 8080)")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        Thread(::serveRequests, "SwipeServer").apply {
            isDaemon = true
            start()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        stopping = true
        try { serverSocket?.close() } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Gesture listener", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun serveRequests() {
        try {
            ServerSocket(PORT).use { socket ->
                serverSocket = socket
                while (!stopping) {
                    try { socket.accept().use(::handleClient) }
                    catch (e: Exception) { if (!stopping) Log.e(TAG, "connection error", e) }
                }
            }
        } catch (e: Exception) {
            if (!stopping) { Log.e(TAG, "Server start failed", e); stopSelf() }
        } finally { serverSocket = null }
    }

    private fun handleClient(client: Socket) {
        try {
            val line = BufferedReader(InputStreamReader(client.getInputStream())).readLine() ?: return
            val parts = line.split(' ', limit = 3)
            val method = parts.getOrNull(0).orEmpty()
            val path = parts.getOrNull(1).orEmpty()
            var status = "HTTP/1.1 200 OK"
            val body = if (method == "GET") {
                when (path.substringBefore('?')) {
                    "/next" -> { SwipeAccessibilityService.instance?.swipeUp(); "OK" }
                    "/back" -> { SwipeAccessibilityService.instance?.swipeDown(); "OK" }
                    "/seek" -> {
                        val amount = parseIntQueryParameter(path, "amount")
                        if (amount == null || amount == 0) {
                            status = "HTTP/1.1 400 Bad Request"; "Invalid seek amount"
                        } else {
                            val steps = maxOf(1, (kotlin.math.abs(amount.toLong()) / 10L).toInt())
                            SwipeAccessibilityService.instance?.doubleTapSeekSteps(amount > 0, steps)
                            "OK"
                        }
                    }
                    "/skip" -> { SwipeAccessibilityService.instance?.triggerAutoSkipNow(); "OK" }
                    "/ping" -> SwipeAccessibilityService.instance?.statusText() ?: "OK shortForm=false longForm=false pkg=unknown playerBounds=none lastSeek=none steps=0 method=none completed=false reason=service_unavailable autoSkips=0"
                    else -> "OK"
                }
            } else "OK"
            val bytes = body.toByteArray(Charsets.UTF_8)
            val headers = "$status\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n"
            client.getOutputStream().apply { write(headers.toByteArray(Charsets.UTF_8)); write(bytes); flush() }
        } catch (e: Exception) {
            Log.e(TAG, "handleClient failed", e)
        } finally {
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun parseIntQueryParameter(path: String, name: String): Int? =
        path.substringAfter('?', "").split('&').firstOrNull { it.substringBefore('=') == name }
            ?.substringAfter('=', "")?.let {
                try { URLDecoder.decode(it.replace("+", "%2B"), StandardCharsets.UTF_8.name()).trim().toIntOrNull() } catch (_: Exception) { null }
            }

    companion object {
        private const val TAG = "SwipeServerService"
        private const val CHANNEL_ID = "swipe_server"
        private const val NOTIFICATION_ID = 1
        private const val PORT = 8080
    }
}