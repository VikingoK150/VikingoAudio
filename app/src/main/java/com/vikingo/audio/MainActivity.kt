package com.vikingo.audio

import android.app.*
import android.bluetooth.*
import android.view.KeyEvent
import android.content.*
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.*
import android.view.*
import android.widget.*
import org.json.*
import rikka.shizuku.Shizuku

class MainActivity:Activity() {
    private val bg=Color.rgb(15,22,30)
    private val accent=Color.rgb(77,222,180)
    private val prefs by lazy { getSharedPreferences("eq",MODE_PRIVATE) }
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val handler=Handler(Looper.getMainLooper())
    private lateinit var status:TextView
    private lateinit var device:TextView
    private var wasConnected=false
    private var a2dp:BluetoothA2dp?=null
    private val btAdapter get()=getSystemService(BluetoothManager::class.java).adapter
    private val profileListener=object:BluetoothProfile.ServiceListener{override fun onServiceConnected(p:Int,b:BluetoothProfile){a2dp=b as? BluetoothA2dp};override fun onServiceDisconnected(p:Int){a2dp=null}}
    private lateinit var detail:TextView
    private lateinit var start:Button
    private lateinit var graph:View
    private lateinit var bands:LinearLayout
    private lateinit var preamp:SeekBar
    private lateinit var preampLabel:TextView
    private lateinit var presetBox:LinearLayout
    private val advancedPresets=linkedMapOf("Plano" to intArrayOf(0,0,0,0,0,0,0,0,0,0,0),"Equilibrado" to intArrayOf(200,150,0,-50,0,0,100,150,-50,-100,-300),"Graves profundos" to intArrayOf(500,450,100,-200,-50,0,100,150,0,50,-700),"Claridad vocal" to intArrayOf(-300,-200,-150,-200,0,100,300,250,-200,-150,-450),"Alta definición" to intArrayOf(150,50,-50,-150,-100,0,150,200,100,150,-300),"Cinemático" to intArrayOf(450,400,100,-200,-100,50,250,200,-50,150,-650))
    private fun rebuildPresets(){presetBox.removeAllViews();val names=if(advanced())advancedPresets.keys.toList() else listOf("Plano","Graves","Vocal","Claridad");for(pair in names.chunked(2)){val row=LinearLayout(this);pair.forEach{n->row.addView(button(n){preset(n)},LinearLayout.LayoutParams(0,-2,1f))};presetBox.addView(row)};preamp.isEnabled=advanced()}
    private fun syncPreamp(){val g=prefs.getInt("advanced_preamp",-300);preamp.progress=(g/10+120).coerceIn(0,120);preampLabel.text="Preamplificación avanzada • ${g/100f} dB"}
    private var freqs=listOf(60000,230000,910000,3600000,14000000)
    private val sliders=mutableListOf<SeekBar>()
    private val labels=mutableListOf<TextView>()
    private fun dp(v:Int)=(v*resources.displayMetrics.density).toInt()
    private fun label(s:String,size:Float=16f)=TextView(this).apply{text=s;textSize=size;setTextColor(Color.WHITE)}
    private fun button(s:String,action:()->Unit)=Button(this).apply{text=s;isAllCaps=false;setOnClickListener{runCatching{action()}.onFailure{Toast.makeText(this@MainActivity,it.message,Toast.LENGTH_LONG).show()}}}
    private fun panel()=LinearLayout(this).apply{orientation=1;setPadding(dp(16),dp(12),dp(16),dp(12));background=GradientDrawable().apply{setColor(Color.rgb(28,39,51));cornerRadius=dp(18).toFloat()}}
    private fun advanced()=prefs.getBoolean("advanced",false)
    private fun bandKey(f:Int)=if(advanced())"adv_"+(f/1000) else "band_"+f
    private fun gain(f:Int)=prefs.getInt(bandKey(f),0)
    private fun begin(){
        if(!Shizuku.pingBinder()){Toast.makeText(this,"Inicia Shizuku 13.5.4",Toast.LENGTH_LONG).show();return}
        if(Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED){Shizuku.requestPermission(41);return}
        startForegroundService(Intent(this,AudioEngineService::class.java))
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),42)
    }
    private val permission=Shizuku.OnRequestPermissionResultListener { code,result -> if(code==41 && result==PackageManager.PERMISSION_GRANTED)runOnUiThread{begin()} }
    private val tick=object:Runnable{override fun run(){refresh();handler.postDelayed(this,500)}}
    private fun refresh(){
        val allowed=Build.VERSION.SDK_INT<31 || checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED
        val connected=if(allowed)runCatching{a2dp?.connectedDevices?.firstOrNull{it.name?.contains("JLab",true)==true}}.getOrNull() else null
        if(::device.isInitialized)device.text=if(!allowed)"Permite acceso Bluetooth" else if(connected!=null)connected.name+" • Conectado" else "JLab Studio Pro • Sin conexión confirmada"
        if(connected!=null && !wasConnected && prefs.getBoolean("auto_connect",false) && !AudioEngineService.running && Shizuku.pingBinder() && Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED)begin()
        wasConnected=connected!=null

        val j=runCatching{JSONObject(AudioEngineService.snapshot)}.getOrDefault(JSONObject())
        val running=AudioEngineService.running
        status.text=if(!running)"Motor detenido" else j.optString("state","Iniciando motor")
        status.setTextColor(if(j.optBoolean("enabled")&&j.optBoolean("hasControl"))accent else Color.rgb(255,195,100))
        detail.text= "Shizuku: "+if(!runCatching{Shizuku.pingBinder()}.getOrDefault(false))"desconectado" else if(j.optBoolean("serviceConnected"))"conectado • Sesión "+j.optInt("session") else "disponible • esperando motor"
        start.text=if(running)"Detener motor" else "Iniciar motor"
        val a=j.optJSONArray("bands")
        if(a!=null && a.length()>0 && j.optString("mode")== (if(advanced())"advanced" else "basic")){val actual=(0 until a.length()).map{a.getJSONObject(it).getInt("freq")};if(actual!=freqs){freqs=actual;buildBands()}}
    }
    private fun buildBands(){
        bands.removeAllViews();sliders.clear();labels.clear()
        for(f in freqs){
            val t=label("${f/1000} Hz   ${gain(f)/100f} dB",14f);labels.add(t);bands.addView(t)
            val bar=SeekBar(this).apply{max=240;progress=(gain(f)/10+120).coerceIn(0,240);progressTintList=android.content.res.ColorStateList.valueOf(accent);thumbTintList=android.content.res.ColorStateList.valueOf(accent);setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                override fun onProgressChanged(b:SeekBar,p:Int,user:Boolean){if(user){prefs.edit().putInt(bandKey(f),(p-120)*10).apply();t.text="${f/1000} Hz   ${(p-120)/10f} dB";graph.invalidate()}}
                override fun onStartTrackingTouch(b:SeekBar){}
                override fun onStopTrackingTouch(b:SeekBar){}
            })}
            sliders.add(bar);bands.addView(bar)
        }
    }
    private fun preset(name:String){
        val ed=prefs.edit()
        if(advanced()){val values=advancedPresets[name] ?: return;freqs.forEachIndexed{i,f->ed.putInt(bandKey(f),values[i])};ed.putInt("advanced_preamp",values[10]).apply();syncPreamp();buildBands();graph.invalidate();Toast.makeText(this,"Preset: "+name,Toast.LENGTH_SHORT).show();return}
        freqs.forEachIndexed{i,f->val hz=f/1000;val g=when(name){"Graves"->if(hz<300)400 else -100;"Vocal"->if(hz in 300..4000)300 else -200;"Claridad"->if(hz>2000)400 else -100;else->0};ed.putInt(bandKey(f),g)}
        ed.apply();buildBands();graph.invalidate();Toast.makeText(this,"Preset: "+name,Toast.LENGTH_SHORT).show()
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val root=LinearLayout(this).apply{orientation=1;setBackgroundColor(bg)}
        root.setOnApplyWindowInsetsListener{v,i->v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom);i}
        val head=label("VIKINGO / AUDIO",26f).apply{setTypeface(null,Typeface.BOLD);setPadding(dp(18),dp(12),dp(18),dp(4))};root.addView(head)
        root.addView(label("0.8 • Perfiles DSP experimentales",13f).apply{setTextColor(accent);setPadding(dp(18),0,0,dp(12))})
        val body=LinearLayout(this).apply{orientation=1;setPadding(dp(14),0,dp(14),dp(14))}
        root.addView(ScrollView(this).apply{addView(body)},LinearLayout.LayoutParams(-1,0,1f))
        fun add(p:LinearLayout){body.addView(p,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(12)})}
        val engine=panel();add(engine);status=label("Motor detenido",21f);engine.addView(status);detail=label("",13f);engine.addView(detail)
        start=button("Iniciar motor"){if(AudioEngineService.running)stopService(Intent(this,AudioEngineService::class.java))else begin()};engine.addView(start)
        val headphones=panel();add(headphones);headphones.addView(label("TUS AURICULARES",13f).apply{setTextColor(accent)})
        device=label("Buscando dispositivo…",20f);headphones.addView(device)
        headphones.addView(label("Batería: consulta en ajustes Bluetooth",13f))
        headphones.addView(button("Permitir Bluetooth / actualizar"){if(Build.VERSION.SDK_INT>=31 && checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED)requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT),43)else connectProfile()})
        headphones.addView(Switch(this).apply{text="Activar motor al detectar JLab";setTextColor(Color.WHITE);isChecked=prefs.getBoolean("auto_connect",false);setOnCheckedChangeListener{_,v->prefs.edit().putBoolean("auto_connect",v).apply();wasConnected=false}})
        val media=LinearLayout(this);listOf("Anterior" to KeyEvent.KEYCODE_MEDIA_PREVIOUS,"Play / pausa" to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,"Siguiente" to KeyEvent.KEYCODE_MEDIA_NEXT).forEach{(n,k)->media.addView(button(n){audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,k));audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP,k))},LinearLayout.LayoutParams(0,-2,1f))};headphones.addView(media)
        val volume=panel();add(volume);val vt=label("Volumen multimedia");volume.addView(vt)
        volume.addView(SeekBar(this).apply{max=audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);progress=audio.getStreamVolume(AudioManager.STREAM_MUSIC);vt.text="Volumen multimedia • "+progress;setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{override fun onProgressChanged(b:SeekBar,p:Int,user:Boolean){vt.text="Volumen multimedia • "+p;if(user)audio.setStreamVolume(AudioManager.STREAM_MUSIC,p,0)};override fun onStartTrackingTouch(b:SeekBar){};override fun onStopTrackingTouch(b:SeekBar){}})})
        val eq=panel();add(eq);eq.addView(Switch(this).apply{text="Modo avanzado • 10 bandas (experimental)";setTextColor(Color.WHITE);isChecked=advanced();setOnCheckedChangeListener{_,v->prefs.edit().putBoolean("advanced",v).apply();freqs=if(v)listOf(31000,63000,125000,250000,500000,1000000,2000000,4000000,8000000,16000000)else listOf(60000,230000,910000,3600000,14000000);buildBands();graph.invalidate();rebuildPresets();syncPreamp()}});preampLabel=label("Preamplificación avanzada",14f);eq.addView(preampLabel);preamp=SeekBar(this).apply{max=120;progress=(prefs.getInt("advanced_preamp",-300)/10+120).coerceIn(0,120);setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{override fun onProgressChanged(b:SeekBar,p:Int,user:Boolean){if(user){prefs.edit().putInt("advanced_preamp",(p-120)*10).apply();preampLabel.text="Preamplificación avanzada • ${(p-120)/10f} dB"}};override fun onStartTrackingTouch(b:SeekBar){};override fun onStopTrackingTouch(b:SeekBar){}})};eq.addView(preamp);syncPreamp();eq.addView(Switch(this).apply{text="Ecualizador";setTextColor(Color.WHITE);isChecked=prefs.getBoolean("enabled",true);setOnCheckedChangeListener{_,v->prefs.edit().putBoolean("enabled",v).apply()}})
        graph=object:View(this){val p=Paint(3);override fun onDraw(c:Canvas){super.onDraw(c);val w=width.toFloat();val h=height.toFloat();p.color=Color.DKGRAY;p.strokeWidth=1f;for(i in 1..5)c.drawLine(0f,h*i/6,w,h*i/6,p);p.color=accent;p.strokeWidth=dp(2).toFloat();var x0=0f;var y0=0f;freqs.forEachIndexed{i,f->val x=dp(12)+(w-dp(24))*i/(freqs.size-1).coerceAtLeast(1);val y=h/2-gain(f).coerceIn(-1200,1200)*h/2800;if(i>0)c.drawLine(x0,y0,x,y,p);c.drawCircle(x,y,dp(4).toFloat(),p);x0=x;y0=y}}}
        eq.addView(graph,LinearLayout.LayoutParams(-1,dp(130)));if(advanced())freqs=listOf(31000,63000,125000,250000,500000,1000000,2000000,4000000,8000000,16000000);bands=LinearLayout(this).apply{orientation=1};eq.addView(bands);buildBands()
        presetBox=LinearLayout(this).apply{orientation=1};eq.addView(presetBox);rebuildPresets();eq.addView(label("Perfiles provisionales: respuesta real del DSP pendiente de medición.",12f));eq.addView(button("Ver configuración DSP real"){AlertDialog.Builder(this).setTitle("Diagnóstico DSP").setMessage(JSONObject(AudioEngineService.snapshot).toString(2)).setPositiveButton("Cerrar",null).show()})
        eq.addView(button("Guardar preset personalizado"){val input=EditText(this);input.hint="Nombre";AlertDialog.Builder(this).setTitle("Guardar ecualización").setView(input).setPositiveButton("Guardar"){_,_->val name=input.text.toString().trim();if(name.isNotEmpty()){val j=JSONObject();freqs.forEach{j.put(it.toString(),gain(it))};prefs.edit().putString("preset:"+name,j.toString()).apply();Toast.makeText(this,"Preset guardado",Toast.LENGTH_SHORT).show()}}.setNegativeButton("Cancelar",null).show()})
        eq.addView(button("Mis presets"){val names=prefs.all.keys.filter{it.startsWith("preset:")}.map{it.removePrefix("preset:")}.sorted();if(names.isEmpty())Toast.makeText(this,"Aún no tienes presets",Toast.LENGTH_SHORT).show()else AlertDialog.Builder(this).setTitle("Mis presets").setItems(names.toTypedArray()){_,i->val j=JSONObject(prefs.getString("preset:"+names[i],"{}")!!);val ed=prefs.edit();j.keys().forEach{ed.putInt(bandKey(it.toInt()),j.getInt(it))};ed.apply();buildBands();graph.invalidate()}.show()})
        root.addView(button("Laboratorio y diagnóstico"){startActivity(Intent(this,LabActivity::class.java))})
        setContentView(root);Shizuku.addRequestPermissionResultListener(permission)
    }
    private fun connectProfile(){if(a2dp==null)runCatching{btAdapter?.getProfileProxy(this,profileListener,BluetoothProfile.A2DP)}}
    override fun onResume(){super.onResume();connectProfile();handler.post(tick)}
    override fun onRequestPermissionsResult(r:Int,p:Array<out String>,g:IntArray){super.onRequestPermissionsResult(r,p,g);if(r==43)connectProfile()}
    override fun onPause(){handler.removeCallbacks(tick);super.onPause()}
    override fun onDestroy(){a2dp?.let{runCatching{btAdapter?.closeProfileProxy(BluetoothProfile.A2DP,it)}};Shizuku.removeRequestPermissionResultListener(permission);super.onDestroy()}
}
