package com.vikingo.audio

import android.Manifest
import android.app.Activity
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.os.*
import android.widget.*
import org.json.*

class MainActivity : Activity() {
    private lateinit var output: TextView
    private val report = JSONObject()
    private val adapter get() = getSystemService(BluetoothManager::class.java).adapter
    private val audio get() = getSystemService(AudioManager::class.java)
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != BluetoothDevice.ACTION_UUID) return
            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
            @Suppress("DEPRECATION")
            val uuids = intent.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID)
            report.put("sdp", JSONObject().put("device", device?.name).put("uuids", JSONArray(uuids?.map { it.toString() } ?: emptyList<String>())))
            render()
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24,48,24,24) }
        fun button(label: String, action: () -> Unit) {
            layout.addView(Button(this).apply { text = label; setOnClickListener { try { action() } catch (e: Exception) { report.put("error", e.toString()); render() } } })
        }
        layout.addView(TextView(this).apply { text = "VikingoAudio Lab 0.1"; textSize = 24f })
        button("Permitir Bluetooth") { if (Build.VERSION.SDK_INT >= 31) requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1) }
        button("Dispositivos y UUID guardados") {
            val devices = adapter?.bondedDevices.orEmpty().filter { it.name?.contains("JLab", true) == true }
            report.put("devices", JSONArray(devices.map { JSONObject().put("name", it.name).put("type", it.type).put("uuids", JSONArray(it.uuids?.map { u -> u.toString() } ?: emptyList<String>())) }))
            render()
        }
        button("Consultar SDP de JLab") {
            val device = adapter?.bondedDevices.orEmpty().firstOrNull { it.name?.contains("JLab", true) == true }
            report.put("sdpRequested", device?.fetchUuidsWithSdp() ?: false); render()
        }
        button("Enumerar efectos de audio") {
            report.put("effects", JSONArray(AudioEffect.queryEffects().orEmpty().map { JSONObject().put("name", it.name).put("implementor", it.implementor).put("type", it.type.toString()).put("uuid", it.uuid.toString()) })); render()
        }
        button("Volumen -") { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0); volume() }
        button("Volumen +") { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0); volume() }
        button("Compartir diagnóstico JSON") { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report.toString(2)), "Exportar diagnóstico")) }
        output = TextView(this).apply { setTextIsSelectable(true) }
        layout.addView(ScrollView(this).apply { addView(output) }, LinearLayout.LayoutParams(-1,0,1f))
        setContentView(layout)
        val filter = IntentFilter(BluetoothDevice.ACTION_UUID)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED) else registerReceiver(receiver, filter)
        volume()
    }
    private fun volume() { report.put("volume", audio.getStreamVolume(AudioManager.STREAM_MUSIC)).put("maxVolume", audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)); render() }
    private fun render() { output.text = report.toString(2) }
    override fun onDestroy() { unregisterReceiver(receiver); super.onDestroy() }
}
