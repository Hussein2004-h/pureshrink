package com.pureshrink.compressor

import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class PureShrinkApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
    }
}
