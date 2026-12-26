package com.vikingo.audio

import android.Manifest
import android.app.Activity
import android.bluetooth.*
import android.content.*
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.audiofx.*
import android.os.*
import android.view.*
import android.widget.*
import org.json.*

class MainActivity : Activity() {
    private val report = JSONObject()
    private lateinit var page: LinearLayout
    private lateinit var output: TextView
    private lateinit var status: TextView
    private val adapter get() = getSystemService(BluetoothManager::class.java).adapter
    private val audio get() = getSystemService(AudioManager::class.java)
    private var eq: Equalizer? = null
    private var bass: BassBoost? = null
    private var loud: LoudnessEnhancer? = null
    private var dynamics: DynamicsProcessing? = null
    private var virtualizer: Virtualizer? = null
    private var session = 0
    private val effects = JSONObject()
    private val bg = Color.rgb(15,22,30)
    private val panel = Color.rgb(28,39,51)
    private val accent = Color.rgb(77,222,180)
    private fun dp(n:Int) = (n * resources.displayMetrics.density).toInt()
    private fun rounded(c:Int) = GradientDrawable().apply { setColor(c); cornerRadius=dp(16).toFloat() }
    private fun text(s:String, size:Float=15f) = TextView(this).apply { text=s; textSize=size; setTextColor(Color.WHITE) }
    private fun section(title:String):LinearLayout {
        val box=LinearLayout(this).apply { orientation=1; background=rounded(panel); setPadding(dp(16),dp(12),dp(16),dp(12)) }
        page.addView(box, LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(12) })
        box.addView(text(title,19f).apply { setTypeface(null,Typeface.BOLD); setTextColor(accent) })
        return box
    }
    private fun button(box:LinearLayout,label:String, action:()->Unit) {
        box.addView(Button(this).apply { text=label; isAllCaps=false; setTextColor(Color.WHITE); background=rounded(Color.rgb(43,62,76)); setOnClickListener { attempt(label,action) } },LinearLayout.LayoutParams(-1,dp(48)).apply { topMargin=dp(8) })
    }
    private fun attempt(name:String, action:()->Unit) {
        try { action(); status.text="✓ "+name } catch(e:Exception) { effects.put(name,e.toString()); status.text="Error: "+e.message }
        render()
    }
    private fun slider(box:LinearLayout,label:String,min:Int,max:Int,initial:Int, action:(Int)->Unit) {
        val value=text("$label: $initial"); box.addView(value)
        box.addView(SeekBar(this).apply {
            this.max=(max-min).coerceAtLeast(1); progress=(initial-min).coerceIn(0,this.max)
            progressTintList=android.content.res.ColorStateList.valueOf(accent)
            thumbTintList=android.content.res.ColorStateList.valueOf(accent)
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b:SeekBar,p:Int,user:Boolean) { val v=p+min; value.text="$label: $v"; if(user) attempt(label){action(v)} }
                override fun onStartTrackingTouch(b:SeekBar) {}
                override fun onStopTrackingTouch(b:SeekBar) {}
            })
        })
    }
    private fun record(name:String,e:AudioEffect) { effects.put(name,JSONObject().put("enabled",e.enabled).put("hasControl",e.hasControl()).put("session",session)) }
    private fun releaseAll() { listOfNotNull(eq,bass,loud,dynamics,virtualizer).forEach { runCatching { it.release() } }; eq=null; bass=null; loud=null; dynamics=null; virtualizer=null }
    private val receiver=object:BroadcastReceiver() {
        override fun onReceive(c:Context,i:Intent) {
            if(i.action!=BluetoothDevice.ACTION_UUID)return
            @Suppress("DEPRECATION") val d=i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
            @Suppress("DEPRECATION") val u=i.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID)
            report.put("sdp",JSONObject().put("device",d?.name).put("uuids",JSONArray(u?.map{it.toString()}?:emptyList<String>()))); render()
        }
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor=bg; window.navigationBarColor=bg
        val root=LinearLayout(this).apply { orientation=1; setBackgroundColor(bg) }
        root.setOnApplyWindowInsetsListener { v,i ->
            @Suppress("DEPRECATION") v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom); i
        }
        val header=text("VIKINGO / AUDIO",25f).apply { setTypeface(null,Typeface.BOLD); setPadding(dp(18),dp(12),dp(18),dp(2)) }
        root.addView(header)
        root.addView(text("LAB 0.2  •  DSP experimental",13f).apply { setTextColor(accent); setPadding(dp(18),0,dp(18),dp(10)) })
        status=text("Listo para pruebas").apply { setPadding(dp(18),dp(4),dp(18),dp(8)); setTextColor(accent) }; root.addView(status)
        page=LinearLayout(this).apply { orientation=1; setPadding(dp(14),dp(4),dp(14),dp(14)) }
        root.addView(ScrollView(this).apply { addView(page) },LinearLayout.LayoutParams(-1,0,1f))
        setContentView(root); root.requestApplyInsets()
        val vol=section("01  /  Volumen multimedia")
        slider(vol,"Volumen",0,audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),audio.getStreamVolume(AudioManager.STREAM_MUSIC)){audio.setStreamVolume(AudioManager.STREAM_MUSIC,it,0)}
        val dsp=section("02  /  Motor DSP")
        dsp.addView(text("Sesión 0 = mezcla global experimental. Prueba con volumen bajo. Los efectos pueden no afectar otras apps."))
        val input=EditText(this).apply { inputType=2; setText("0"); setTextColor(Color.WHITE); hint="ID de sesión" }; dsp.addView(input)
        button(dsp,"Aplicar sesión / liberar efectos"){releaseAll(); session=input.text.toString().toInt(); require(session>=0); report.put("session",session)}
        val eqBox=section("03  /  Ecualizador")
        val bands=LinearLayout(this).apply{orientation=1}; 
        button(eqBox,"Activar EQ / detectar bandas"){
            eq?.release(); eq=Equalizer(0,session); val e=eq!!; e.enabled=true; record("Equalizer",e)
            bands.removeAllViews(); val range=e.bandLevelRange
            for(i in 0 until e.numberOfBands.toInt()){val b=i.toShort(); slider(bands,"${e.getCenterFreq(b)/1000} Hz (mB)",range[0].toInt(),range[1].toInt(),e.getBandLevel(b).toInt()){v-> e.setBandLevel(b,v.toShort()); record("Equalizer",e)}}
        }
        eqBox.addView(bands)
        button(eqBox,"Desactivar EQ"){eq?.let{it.enabled=false;record("Equalizer",it)}}
        val extra=section("04  /  Graves y ganancia")
        button(extra,"Activar Bass Boost"){bass?.release();bass=BassBoost(0,session);bass!!.enabled=true;record("BassBoost",bass!!)}
        slider(extra,"Graves",0,1000,0){v->val e=bass?:error("Activa Bass Boost primero");e.setStrength(v.toShort());record("BassBoost",e)}
        button(extra,"Activar Loudness"){loud?.release();loud=LoudnessEnhancer(session);loud!!.setTargetGain(0);loud!!.enabled=true;record("Loudness",loud!!)}
        slider(extra,"Ganancia (mB)",0,600,0){v->val e=loud?:error("Activa Loudness primero");e.setTargetGain(v);record("Loudness",e)}
        button(extra,"Probar Dynamics Processing"){dynamics?.release();dynamics=DynamicsProcessing(0,session,null);dynamics!!.enabled=true;record("Dynamics",dynamics!!)}
        button(extra,"Activar virtualización"){virtualizer?.release();virtualizer=Virtualizer(0,session);virtualizer!!.enabled=true;record("Virtualizer",virtualizer!!)}
        slider(extra,"Virtualización",0,1000,0){v->val e=virtualizer?:error("Activa virtualización primero");e.setStrength(v.toShort());record("Virtualizer",e)}
        button(extra,"Desactivar y liberar todos los efectos"){releaseAll();report.put("released",true)}
        val bt=section("05  /  Bluetooth Explorer")
        button(bt,"Permitir Bluetooth"){if(Build.VERSION.SDK_INT>=31)requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT),1)}
        button(bt,"Dispositivos y UUID"){report.put("devices",JSONArray(adapter?.bondedDevices.orEmpty().filter{it.name?.contains("JLab",true)==true}.map{JSONObject().put("name",it.name).put("type",it.type).put("uuids",JSONArray(it.uuids?.map{u->u.toString()}?:emptyList<String>()))}))}
        button(bt,"Consultar SDP"){report.put("sdpRequested",adapter?.bondedDevices.orEmpty().firstOrNull{it.name?.contains("JLab",true)==true}?.fetchUuidsWithSdp()?:false)}
        val diag=section("06  /  Diagnóstico")
        button(diag,"Enumerar efectos"){report.put("effects",JSONArray(AudioEffect.queryEffects().orEmpty().map{JSONObject().put("name",it.name).put("implementor",it.implementor).put("type",it.type.toString()).put("uuid",it.uuid.toString())}))}
        button(diag,"Compartir JSON"){render();startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,report.toString(2)),"Exportar diagnóstico"))}
        output=text("",12f).apply{setTextIsSelectable(true);typeface=Typeface.MONOSPACE};diag.addView(output)
        val filter=IntentFilter(BluetoothDevice.ACTION_UUID)
        if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,filter,Context.RECEIVER_EXPORTED)else registerReceiver(receiver,filter)
        render()
    }
    private fun render(){report.put("volume",audio.getStreamVolume(AudioManager.STREAM_MUSIC)).put("maxVolume",audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).put("dspTests",effects);if(::output.isInitialized)output.text=report.toString(2)}
    override fun onDestroy(){releaseAll();unregisterReceiver(receiver);super.onDestroy()}
}
