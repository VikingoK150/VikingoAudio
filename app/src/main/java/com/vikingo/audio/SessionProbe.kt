package com.vikingo.audio
class SessionProbe : ISessionProbe.Stub() {
    override fun scan(): String {
        val p = ProcessBuilder("/system/bin/dumpsys", "media.audio_flinger").redirectErrorStream(true).start()
        return p.inputStream.bufferedReader().use { it.readText() }.also { p.waitFor() }
    }
}
