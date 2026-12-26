package com.vikingo.audio

import android.Manifest
import android.app.Activity
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.audiofx.*
import android.os.*
import android.view.*
import android.widget.*
import org.json.*
import rikka.shizuku.Shizuku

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
    private var probe: ISessionProbe? = null
    private val binderListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { status.text="Shizuku: Binder recibido"; shizukuReport() }
    }
    private val deadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread { probe=null; status.text="Shizuku: Binder desconectado"; shizukuReport() }
    }
    private fun shizukuReport() {
        val j=JSONObject().put("binder",runCatching{Shizuku.pingBinder()}.getOrDefault(false))
        j.put("permission",runCatching{Shizuku.checkSelfPermission()}.getOrNull() ?: -999)
        j.put("version",runCatching{Shizuku.getVersion()}.getOrNull() ?: -999)
        j.put("uid",runCatching{Shizuku.getUid()}.getOrNull() ?: -999)
        j.put("serviceConnected",probe!=null)
        j.put("serviceVersion",4)
        j.put("bindStatus",report.optString("bindStatus","not attempted"))
        report.put("shizuku",j); render()
    }
    private lateinit var sessionInput: EditText
    private lateinit var bandBox: LinearLayout
    private var auto = false
    private var scanning = false
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("eq", MODE_PRIVATE) }
    private val args by lazy { Shizuku.UserServiceArgs(ComponentName(this, SessionProbe::class.java)).daemon(false).debuggable(true).processNameSuffix("probe").version(4) }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName, b: IBinder) { report.put("bindStatus","connected"); probe=ISessionProbe.Stub.asInterface(b); shizukuReport(); scan() }
        override fun onServiceDisconnected(n: ComponentName) { probe=null; report.put("bindStatus","disconnected"); shizukuReport() }
        override fun onBindingDied(n: ComponentName) { report.put("bindStatus","binding died"); shizukuReport() }
        override fun onNullBinding(n: ComponentName) { report.put("bindStatus","null binding"); shizukuReport() }
    }
    private val permissionListener = Shizuku.OnRequestPermissionResultListener { _, result ->
        if(result==PackageManager.PERMISSION_GRANTED) runCatching { bindProbe() }
    }
    private val tick = object : Runnable {
        override fun run() { if(auto) scan(); handler.postDelayed(this,5000) }
    }
    private fun bindProbe() {
        report.put("bindStatus","requesting")
        try {
            Shizuku.bindUserService(args,connection)
            report.put("bindStatus","request returned")
            handler.postDelayed({ if(probe==null && !isDestroyed) { report.put("bindStatus","timeout: no connection callback"); shizukuReport() } },10000)
        } catch(e:Exception) { report.put("bindStatus",e.stackTraceToString()); throw e }
        finally { shizukuReport() }
    }
    private fun scan() {
        val p=probe ?: return
        if(scanning)return
        scanning=true
        Thread {
            val result=runCatching {
                val dump=p.scan()
                val ids=Regex("""Active tracks:\s*\n[^\n]*\s+[1-9]\d*\s*\n\s*Effect ID[^\n]*\n\s*Session State[^\n]*\n\s*(\d+)""").findAll(dump).map{it.groupValues[1].toInt()}.filter{it>0}.distinct().toList()
                ids
            }
            runOnUiThread {
                scanning=false
                if(isDestroyed)return@runOnUiThread
                result.onSuccess { ids ->
                    report.put("candidateSessions",JSONArray(ids))
                    if(ids.size==1 && auto && (session!=ids[0] || eq==null)) {
                        attempt("Sesión detectada "+ids[0]) { sessionInput.setText(ids[0].toString()); session=ids[0]; activateEq() }
                    } else if(ids.size!=1) status.text="Sesiones candidatas: "+ids.joinToString()+". Selección manual si hay varias."
                    render()
                }.onFailure { status.text=it.toString() }
            }
        }.start()
    }
    private fun activateEq() {
        report.remove("released")
        require(!AudioEngineService.running){"Detén el motor persistente para usar EQ manual"}
        releaseAll()
        eq=Equalizer(0,session)
        val e=eq!!
        require(e.hasControl()) { "Sin control del EQ" }
        e.enabled=true
        val range=e.bandLevelRange
        bandBox.removeAllViews()
        for(i in 0 until e.numberOfBands.toInt()){
            val b=i.toShort()
            val saved=prefs.getInt("band_"+e.getCenterFreq(b),0).coerceIn(range[0].toInt(),range[1].toInt())
            e.setBandLevel(b,saved.toShort())
            slider(bandBox,"${e.getCenterFreq(b)/1000} Hz (dB x 10)",range[0].toInt()/10,range[1].toInt()/10,saved/10){v->
                val current=eq?:error("Activa EQ primero")
                current.setBandLevel(b,(v*10).toShort())
                prefs.edit().putInt("band_"+current.getCenterFreq(b),current.getBandLevel(b).toInt()).apply()
                record("Equalizer",current)
            }
        }
        record("Equalizer",e)
    }
    private fun preset(name:String) {
        val e=eq?:error("Activa EQ primero")
        val r=e.bandLevelRange
        for(i in 0 until e.numberOfBands.toInt()){
            val b=i.toShort();val hz=e.getCenterFreq(b)/1000
            val gain=when(name){"Graves"->if(hz<300) 300 else -200;"Claridad"->if(hz>2000) 300 else -200;"Vocal"->if(hz in 300..4000) 300 else -200;else->0}
            prefs.edit().putInt("band_"+e.getCenterFreq(b),gain.coerceIn(r[0].toInt(),r[1].toInt())).apply()
        }
        activateEq()
    }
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
    private fun releaseAll() { listOfNotNull(eq,bass,loud,dynamics,virtualizer).forEach { runCatching { it.release() } }; eq=null; bass=null; loud=null; dynamics=null; virtualizer=null; effects.keys().asSequence().toList().forEach { effects.remove(it) }; if(::bandBox.isInitialized)bandBox.removeAllViews() }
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
        root.addView(text("LAB 0.4  •  Motor persistente",13f).apply { setTextColor(accent); setPadding(dp(18),0,dp(18),dp(10)) })
        status=text("Listo para pruebas").apply { setPadding(dp(18),dp(4),dp(18),dp(8)); setTextColor(accent) }; root.addView(status)
        page=LinearLayout(this).apply { orientation=1; setPadding(dp(14),dp(4),dp(14),dp(14)) }
        root.addView(ScrollView(this).apply { addView(page) },LinearLayout.LayoutParams(-1,0,1f))
        setContentView(root); root.requestApplyInsets()
        val vol=section("01  /  Volumen multimedia")
        slider(vol,"Volumen",0,audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),audio.getStreamVolume(AudioManager.STREAM_MUSIC)){audio.setStreamVolume(AudioManager.STREAM_MUSIC,it,0)}
        val dsp=section("02  /  Motor DSP")
        dsp.addView(text("Sesión 0 = mezcla global experimental. Prueba con volumen bajo. Los efectos pueden no afectar otras apps."))
        sessionInput=EditText(this).apply { inputType=2; setText("0"); setTextColor(Color.WHITE); hint="ID de sesión" }; dsp.addView(sessionInput)
        Shizuku.addRequestPermissionResultListener(permissionListener)
        Shizuku.addBinderReceivedListenerSticky(binderListener)
        Shizuku.addBinderDeadListener(deadListener)
        button(dsp,"Iniciar motor persistente"){require(Shizuku.pingBinder() && Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED){"Autoriza Shizuku primero"};auto=false;releaseAll();probe=null;runCatching{Shizuku.unbindUserService(args,connection,true)};startForegroundService(Intent(this,AudioEngineService::class.java));if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),8)}
        button(dsp,"Detener motor persistente"){stopService(Intent(this,AudioEngineService::class.java))}
        button(dsp,"Estado del motor persistente"){report.put("engine",JSONObject(AudioEngineService.snapshot))}
        button(dsp,"Diagnóstico Shizuku"){shizukuReport(); status.text=report.optJSONObject("shizuku").toString() }
        button(dsp,"Detectar automáticamente con Shizuku"){ require(!AudioEngineService.running){"Detén el motor persistente primero"}; shizukuReport(); require(Shizuku.pingBinder()){"Binder no recibido: revisa diagnóstico Shizuku"}; auto=true; if(Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED) Shizuku.bindUserService(args,connection) else Shizuku.requestPermission(3) }
        button(dsp,"Detener detección automática"){auto=false}
        handler.post(tick)
        button(dsp,"Aplicar sesión / liberar efectos"){auto=false; val selected=sessionInput.text.toString().toInt(); require(selected>=0); session=selected; activateEq()}
        val eqBox=section("03  /  Ecualizador")
        bandBox=LinearLayout(this).apply{orientation=1}
        button(eqBox,"Activar EQ / detectar bandas"){activateEq()}
        eqBox.addView(bandBox)
        for(name in listOf("Plano","Graves","Vocal","Claridad")) button(eqBox,name){preset(name)}
        button(eqBox,"Desactivar EQ"){auto=false;releaseAll()}
        val extra=section("04  /  Graves y ganancia")
        button(extra,"Activar Bass Boost"){bass?.release();bass=BassBoost(0,session);bass!!.enabled=true;record("BassBoost",bass!!)}
        slider(extra,"Graves",0,1000,0){v->val e=bass?:error("Activa Bass Boost primero");e.setStrength(v.toShort());record("BassBoost",e)}
        button(extra,"Activar Loudness"){loud?.release();loud=LoudnessEnhancer(session);loud!!.setTargetGain(0);loud!!.enabled=true;record("Loudness",loud!!)}
        slider(extra,"Ganancia (mB)",0,600,0){v->val e=loud?:error("Activa Loudness primero");e.setTargetGain(v);record("Loudness",e)}
        button(extra,"Probar Dynamics Processing"){dynamics?.release();dynamics=DynamicsProcessing(0,session,null);dynamics!!.enabled=true;record("Dynamics",dynamics!!)}
        button(extra,"Activar virtualización"){virtualizer?.release();virtualizer=Virtualizer(0,session);virtualizer!!.enabled=true;record("Virtualizer",virtualizer!!)}
        slider(extra,"Virtualización",0,1000,0){v->val e=virtualizer?:error("Activa virtualización primero");e.setStrength(v.toShort());record("Virtualizer",e)}
        button(extra,"Desactivar y liberar todos los efectos"){releaseAll();auto=false;report.put("released",true)}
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
    private fun render(){report.put("engine",JSONObject(AudioEngineService.snapshot));report.put("session",session);report.put("volume",audio.getStreamVolume(AudioManager.STREAM_MUSIC)).put("maxVolume",audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).put("dspTests",effects);if(::output.isInitialized)output.text=report.toString(2)}
    override fun onDestroy(){auto=false;handler.removeCallbacks(tick);Shizuku.removeRequestPermissionResultListener(permissionListener);Shizuku.removeBinderReceivedListener(binderListener);Shizuku.removeBinderDeadListener(deadListener);if(!AudioEngineService.running)runCatching { Shizuku.unbindUserService(args,connection,true) };releaseAll();unregisterReceiver(receiver);super.onDestroy()}
}
