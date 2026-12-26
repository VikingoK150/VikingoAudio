package com.vikingo.audio

import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.media.audiofx.Equalizer
import android.media.audiofx.DynamicsProcessing
import android.os.*
import org.json.*
import rikka.shizuku.Shizuku

class AudioEngineService : Service() {
    companion object {
        @Volatile var snapshot = "{}"
        @Volatile var running = false
    }
    private val handler = Handler(Looper.getMainLooper())
    private var probe: ISessionProbe? = null
    private var eq: Equalizer? = null
    private var advanced: DynamicsProcessing? = null
    private val advancedFreqs=listOf(31,63,125,250,500,1000,2000,4000,8000,16000)
    private fun advancedMode()=prefs.getBoolean("advanced",false)
    private fun applyAdvanced(id:Int) {
        if(advanced==null || session!=id || advanced?.hasControl()!=true){
            releaseEq()
            val config=DynamicsProcessing.Config.Builder(DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,2,true,10,false,0,false,0,false).build()
            val d=DynamicsProcessing(0,id,config);advanced=d;session=id
            require(d.hasControl()){"Sin control DSP avanzado"}
        }
        val d=advanced!!
        for(ch in 0 until d.channelCount){
            d.setInputGainByChannelIndex(ch,prefs.getInt("advanced_preamp",-300)/100f)
            advancedFreqs.forEachIndexed{i,hz->val b=d.getPreEqBandByChannelIndex(ch,i);b.isEnabled=true;b.cutoffFrequency=listOf(44f,89f,177f,354f,707f,1414f,2828f,5657f,11314f,20000f)[i];b.gain=prefs.getInt("adv_"+hz,0)/100f;d.setPreEqBandByChannelIndex(ch,i,b)}
        }
        d.enabled=prefs.getBoolean("enabled",true)
        require(d.enabled==prefs.getBoolean("enabled",true)){"DSP no aceptó estado"}
    }
    private var session = 0
    private var busy = false
    private var lastBind = 0L
    private var active = false
    private val prefs by lazy { getSharedPreferences("eq", MODE_PRIVATE) }
    private val args by lazy { Shizuku.UserServiceArgs(ComponentName(this,SessionProbe::class.java)).daemon(false).processNameSuffix("engine").version(5) }
    private val connection = object: ServiceConnection {
        override fun onServiceConnected(n: ComponentName,b: IBinder) { probe=ISessionProbe.Stub.asInterface(b); scan() }
        override fun onServiceDisconnected(n: ComponentName) { probe=null; publish("Desconectado") }
    }
    private fun publish(state:String, ids:List<Int> = emptyList()) {
        snapshot=JSONObject().put("mode",if(advancedMode())"advanced" else "basic").put("bands",JSONArray(runCatching{if(advanced!=null)return@runCatching advancedFreqs.mapIndexed{i,hz->JSONObject().put("freq",hz*1000).put("gain",(advanced!!.getPreEqBandByChannelIndex(0,i).gain*100).toInt())};val e=eq ?: return@runCatching emptyList<JSONObject>();(0 until e.numberOfBands.toInt()).map{val b=it.toShort();JSONObject().put("freq",e.getCenterFreq(b)).put("gain",e.getBandLevel(b).toInt())}}.getOrDefault(emptyList()))).put("advancedConfig",runCatching{advanced?.config?.let{JSONObject().put("frameMs",it.preferredFrameDuration).put("channels",advanced!!.channelCount).put("bands",it.getPreEqByChannelIndex(0).bandCount)}}.getOrNull() ?: JSONObject.NULL).put("running",running).put("state",state).put("serviceConnected",probe!=null).put("session",session).put("candidateSessions",JSONArray(ids)).put("enabled",runCatching{(advanced?.enabled ?: eq?.enabled)==true}.getOrDefault(false)).put("hasControl",runCatching{(advanced?.hasControl() ?: eq?.hasControl())==true}.getOrDefault(false)).toString()
    }
    private val changes=SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if(key=="advanced" || key=="advanced_preamp" || key?.startsWith("adv_")==true || key=="enabled" || key?.startsWith("band_")==true) handler.post {
            if(active && session>0 && advancedMode()){runCatching{applyAdvanced(session);publish("DSP avanzado experimental",listOf(session))}.onFailure{releaseEq();publish("DSP avanzado: "+it.message)};return@post}
            if(advanced!=null){releaseEq();scan();return@post}
            val e=eq
            if(active && e!=null) runCatching {
                val r=e.bandLevelRange
                for(i in 0 until e.numberOfBands.toInt()){
                    val b=i.toShort()
                    val g=prefs.getInt("band_"+e.getCenterFreq(b),0).coerceIn(r[0].toInt(),r[1].toInt()).toShort()
                    if(e.getBandLevel(b)!=g)e.setBandLevel(b,g)
                }
                e.enabled=prefs.getBoolean("enabled",true)
                publish(if(e.enabled)"EQ activo" else "EQ desactivado",listOf(session))
            }.onFailure{publish(it.toString())}
        }
    }
    private fun releaseEq() { runCatching{eq?.release()};runCatching{advanced?.release()};advanced=null;eq=null;session=0 }
    private fun scan() {
        if(!active || busy)return
        val p=probe
        if(p==null) {
            if(SystemClock.elapsedRealtime()-lastBind>15000 || lastBind==0L) {
                lastBind=SystemClock.elapsedRealtime()
                runCatching { if(Shizuku.pingBinder() && Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED) Shizuku.bindUserService(args,connection) }.onFailure{publish(it.toString())}
            }
            return
        }
        busy=true
        Thread {
            val result=runCatching {
                val dump=p.scan()
                val chainIds=Regex("""Active tracks:\s*\n[^\n]*\s+[1-9]\d*\s*\n\s*Effect ID[^\n]*\n\s*Session State[^\n]*\n\s*(\d+)""").findAll(dump).map{it.groupValues[1].toInt()}.filter{it>0}.distinct().toList()
                val trackIds=mutableSetOf<Int>()
                var columns:List<String> = emptyList()
                for(line in dump.lineSequence()) {
                    val cells=line.trim().split(Regex("\\s+"))
                    if(cells.contains("Session") && cells.contains("Active")) { columns=cells;continue }
                    if(line.isBlank()){columns=emptyList();continue}
                    val si=columns.indexOf("Session");val ai=columns.indexOf("Active")
                    if(si>=0 && ai>=0 && cells.size==columns.size && cells[ai].lowercase() in listOf("yes","y","true","1")) cells[si].toIntOrNull()?.takeIf{it>0}?.let{trackIds.add(it)}
                }
                (chainIds+trackIds).distinct()
            }
            handler.post {
                busy=false
                if(!active)return@post
                result.onSuccess { ids ->
                    if(ids.size!=1) { releaseEq();publish("Esperando una sesión única",ids) }
                    else runCatching {
                        if(advancedMode()){applyAdvanced(ids[0]);publish("DSP avanzado experimental",ids);return@runCatching}
                        if(advanced!=null)releaseEq()
                        if(session!=ids[0] || eq==null || eq?.hasControl()!=true) {
                            releaseEq()
                            val e=Equalizer(0,ids[0]);eq=e
                            require(e.hasControl()){"Sin control EQ"}
                            session=ids[0]
                        }
                        val e=eq!!
                        val r=e.bandLevelRange
                        for(i in 0 until e.numberOfBands.toInt()) {
                            val b=i.toShort()
                            val gain=prefs.getInt("band_"+e.getCenterFreq(b),0).coerceIn(r[0].toInt(),r[1].toInt()).toShort()
                            if(e.getBandLevel(b)!=gain)e.setBandLevel(b,gain)
                        }
                        val wanted=prefs.getBoolean("enabled",true)
                        if(e.enabled!=wanted)e.enabled=wanted
                        publish(if(e.enabled)"EQ activo" else "EQ desactivado",ids)
                    }.onFailure{releaseEq();publish(it.toString(),ids)}
                }.onFailure { probe=null;releaseEq();publish(it.toString()) }
            }
        }.start()
    }
    private val tick=object:Runnable { override fun run(){if(active){scan();handler.postDelayed(this,3000)}} }
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(intent?.action=="stop"){stopSelf();return START_NOT_STICKY}
        val nm=getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("audio_engine","Motor de audio",NotificationManager.IMPORTANCE_LOW))
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val stop=PendingIntent.getService(this,1,Intent(this,AudioEngineService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE)
        val n=Notification.Builder(this,"audio_engine").setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("VikingoAudio").setContentText("Detección automática de audio").setContentIntent(open).setOngoing(true).addAction(Notification.Action.Builder(null,"Detener",stop).build()).build()
        startForeground(40,n)
        if(!active){active=true;running=true;prefs.registerOnSharedPreferenceChangeListener(changes);publish("Iniciando");handler.post(tick)}
        return START_NOT_STICKY
    }
    override fun onDestroy(){active=false;running=false;prefs.unregisterOnSharedPreferenceChangeListener(changes);handler.removeCallbacks(tick);releaseEq();runCatching{Shizuku.unbindUserService(args,connection,true)};probe=null;publish("Detenido");super.onDestroy()}
}
