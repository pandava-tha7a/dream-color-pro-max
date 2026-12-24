package com.dreamcolor.swipe

import android.content.Context

object GestureHub {
    @Volatile
    private var engineInstance: GestureEngine? = null

    @Synchronized
    fun engine(context: Context): GestureEngine {
        engineInstance?.let { return it }
        return GestureEngine(context.applicationContext).also { engineInstance = it }
    }
}
