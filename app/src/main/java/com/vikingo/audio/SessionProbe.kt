package com.vikingo.audio

import android.content.Context
import android.os.Binder
import android.os.Parcel

class SessionProbe : ISessionProbe.Stub {
    constructor() : super()
    constructor(context: Context) : super()

    override fun scan(): String {
        val p = ProcessBuilder("/system/bin/dumpsys", "media.audio_flinger").redirectErrorStream(true).start()
        return p.inputStream.bufferedReader().use { it.readText() }.also { p.waitFor() }
    }
}
