package com.dreamcolor.swipe

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.app_name)
        requestNotificationPermissionIfNeeded()

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }
        val heading = TextView(this).apply {
            text = "Doom Scroller Pro Max"
            textSize = 22f
        }
        layout.addView(
            heading,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 16
            }
        )
        val address = TextView(this).apply {
            text = "Wi-Fi IP address: ${findIpv4Address()}:8080"
            textSize = 18f
        }
        layout.addView(
            address,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 24
            }
        )
        layout.addView(createButton("Open Accessibility Settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        layout.addView(createButton("Start Listener Service") {
            val serviceIntent = Intent(this, SwipeServerService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
        })
        layout.addView(createButton("Test Swipe Up") {
            SwipeAccessibilityService.instance?.swipeUp()
        })
        layout.addView(createButton("Test Swipe Down") {
            SwipeAccessibilityService.instance?.swipeDown()
        })
        val autoSkipStatus = TextView(this).apply {
            text = "Auto-skip test: not run"
            textSize = 14f
        }
        layout.addView(autoSkipStatus)
        layout.addView(createButton("Test Auto-Skip Now") {
            val service = SwipeAccessibilityService.instance
            if (service == null) {
                autoSkipStatus.text = "Auto-skip unavailable: enable the accessibility service."
            } else {
                val clicked = service.triggerAutoSkipNow()
                val result = if (clicked) "clicked" else service.lastAutoSkipResult
                autoSkipStatus.text = "Last auto-skip: $result · Total: ${service.autoSkipCount}"
            }
        })
        setContentView(layout)
    }

    private fun createButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            setOnClickListener { onClick() }
        }

    private fun requestNotificationPermissionIfNeeded() {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                NOTIFICATION_PERMISSION_REQUEST
            )
        }
    }

    private fun findIpv4Address(): String {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (!networkInterface.isUp || networkInterface.isLoopback) {
                    continue
                }
                val addresses = networkInterface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (address is Inet4Address && !address.isLoopbackAddress) {
                        val hostAddress = address.hostAddress
                        if (hostAddress != null) {
                            return hostAddress
                        }
                    }
                }
            }
            "Unavailable"
        } catch (exception: Exception) {
            Log.e(TAG, "Unable to determine device IPv4 address", exception)
            "Unavailable"
        }
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val NOTIFICATION_PERMISSION_REQUEST = 1
    }
}
