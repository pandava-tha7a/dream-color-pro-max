package com.dreamcolor.swipe

import android.content.Context
import androidx.camera.view.PreviewView

object GestureHub {
    @Volatile
    private var engineInstance: GestureEngine? = null

    @Volatile
    var previewView: PreviewView? = null
        private set

    @Volatile
    var onPreviewChanged: (() -> Unit)? = null

    @Synchronized
    fun engine(context: Context): GestureEngine {
        engineInstance?.let { return it }
        return GestureEngine(context.applicationContext).also { engineInstance = it }
    }

    fun setPreview(view: PreviewView?) {
        previewView = view
        onPreviewChanged?.invoke()
    }
}
