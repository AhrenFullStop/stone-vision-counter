package com.ahrenfullstop.stonevisioncounter

import android.app.Application
import android.util.Log
import org.opencv.android.OpenCVLoader

class StoneCounterApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val ok = OpenCVLoader.initLocal()
        Log.i("StoneCounterApp", "OpenCV native init: $ok")
    }
}
