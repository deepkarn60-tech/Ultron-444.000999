package com.pardhan.ultron

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var prefs: SharedPreferences
    private lateinit var am: AudioManager
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var sr: SpeechRecognizer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var psl: PhoneStateListener? = null
    private var ringing = false
    private var offhook = false
    private var answered = false
    private var callNum = ""
    private var callName = ""
    private var vmActive = false
    private var vmSr: SpeechRecognizer? = null
    private val vmText = StringBuilder()
    private var vmEndAt = 0L
    private var lastPitch = 0.8f
    private var lastRate = 0.95f
    private val defGreet = "Namaste, main Ultron AI hoon, is phone ka assistant. Abhi call utha nahi sakte. Apna naam aur message bolo, main pahucha dunga."
    private val vmRun = Runnable { startVoicemail() }
    private var resumed = false
    private var bgOn = false
    private val tickRun = object : Runnable {
        override fun run() {
            if (bgOn) {
                if (!resumed) js("wakeTick()")
                handler.postDelayed(this, 2000)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = 0xFF06070B.toInt()
        window.navigationBarColor = 0xFF06070B.toInt()
        prefs = getSharedPreferences("ultron", MODE_PRIVATE)
        am = getSystemService(AUDIO_SERVICE) as AudioManager
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_CALL_LOG, Manifest.permission.POST_NOTIFICATIONS), 1)

        tts = TextToSpeech(this) { ttsReady = it == TextToSpeech.SUCCESS }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) { js("onNativeSpeak(true)") }
            override fun onDone(id: String?) {
                js("onNativeSpeak(false)")
                if (id == "vmgreet") runOnUiThread { vmListen() }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                js("onNativeSpeak(false)")
                if (id == "vmgreet") runOnUiThread { vmListen() }
            }
        })

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        web = WebView(this)
        setContentView(web)
        web.setBackgroundColor(0xFF06070B.toInt())
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.settings.setGeolocationEnabled(true)
        web.addJavascriptInterface(Bridge(), "AndroidSpeech")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(r.url)

            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (r.url.host == "appassets.androidplatform.net") return false
                openExternal(r.url.toString())
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(o: String, cb: GeolocationPermissions.Callback) {
                cb.invoke(o, true, false)
            }
        }
        web.loadUrl("https://appassets.androidplatform.net/assets/index.html")
        startCallWatch()
        bgService(prefs.getBoolean("bg_on", true))
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        startCallWatch()
        bgService(prefs.getBoolean("bg_on", true))
        js("onPerm()")
    }

    private fun fz(s: String): String {
        var x = s.lowercase(Locale.ROOT).filter { it in 'a'..'z' }
        x = x.replace("aa", "a").replace("ee", "i").replace("ii", "i").replace("oo", "u").replace("uu", "u").replace("w", "v").replace("z", "j")
        val sb = StringBuilder()
        for (ch in x) { if (sb.isEmpty() || sb[sb.length - 1] != ch) sb.append(ch) }
        return sb.toString()
    }

    private fun openExternal(url: String) {
        try {
            val i = if (url.startsWith("intent:")) Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
            else Intent(Intent.ACTION_VIEW, Uri.parse(url))
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
        } catch (e: Exception) { }
    }

    private fun js(code: String) { runOnUiThread { if (::web.isInitialized) web.evaluateJavascript(code, null) } }

    private fun mute(on: Boolean) {
        try {
            for (s in intArrayOf(AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM))
                am.adjustStreamVolume(s, if (on) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0)
        } catch (e: Exception) { }
    }

    private fun killRecognizer() {
        try { sr?.destroy() } catch (e: Exception) { }
        sr = null
        mute(false)
    }

    private fun startListen(lang: String) {
        killRecognizer()
        if (vmActive || (offhook && !ringing)) {
            js("onNativeError(" + JSONObject.quote("Call chal rahi hai.") + ",'busy')"); return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            js("onNativeError(" + JSONObject.quote("Microphone permission do: Settings > Apps > Ultron AI > Permissions") + ",'perm')"); return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            js("onNativeError(" + JSONObject.quote("Is phone me Google voice recognition nahi mila. Google app install/update karo.") + ",'fatal')"); return
        }
        tts?.stop()
        mute(true)
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        sr = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(t: Int, p: Bundle?) {}
            override fun onPartialResults(p: Bundle?) {
                val t = p?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
                js("onNativeResult(" + JSONObject.quote(t) + ")")
            }
            override fun onResults(p: Bundle?) {
                val t = p?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: ""
                killRecognizer()
                js("onNativeResult(" + JSONObject.quote(t) + ");onNativeEnd()")
            }
            override fun onError(e: Int) {
                killRecognizer()
                when (e) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> js("onNativeEnd()")
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        js("onNativeError(" + JSONObject.quote("Voice ke liye internet chahiye.") + ",'net')")
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                        js("onNativeError(" + JSONObject.quote("Microphone permission do.") + ",'perm')")
                    else -> js("onNativeError(" + JSONObject.quote("Voice error $e") + ",'other')")
                }
            }
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200)
        r.startListening(i)
    }

    inner class Bridge {
        @JavascriptInterface fun get(k: String): String? = prefs.getString(k, null)
        @JavascriptInterface fun put(k: String, v: String) { prefs.edit().putString(k, v).apply() }
        @JavascriptInterface fun clear() { prefs.edit().clear().apply() }
        @JavascriptInterface fun paste(): String {
            val c = (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
            return if (c != null && c.itemCount > 0) c.getItemAt(0).coerceToText(this@MainActivity).toString() else ""
        }
        @JavascriptInterface fun speak(t: String, lg: String, pitch: Double, rate: Double) {
            runOnUiThread {
                val s = tts ?: return@runOnUiThread
                if (!ttsReady) return@runOnUiThread
                s.setLanguage(if (lg.startsWith("hi")) Locale("hi", "IN") else Locale("en", "IN"))
                lastPitch = pitch.toFloat(); lastRate = rate.toFloat()
                s.setPitch(lastPitch); s.setSpeechRate(lastRate)
                s.speak(t, TextToSpeech.QUEUE_FLUSH, null, "u" + System.nanoTime())
            }
        }
        @JavascriptInterface fun hasMic(): Boolean =
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        @JavascriptInterface fun keepAwake(on: Boolean) {
            runOnUiThread {
                if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        @JavascriptInterface fun open(url: String) { runOnUiThread { openExternal(url) } }

        @JavascriptInterface fun torch(on: Boolean): Boolean {
            return try {
                val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
                var id: String? = null
                for (c in cm.cameraIdList) {
                    val f = cm.getCameraCharacteristics(c).get(CameraCharacteristics.FLASH_INFO_AVAILABLE)
                    if (f == true) { id = c; break }
                }
                if (id == null) false else { cm.setTorchMode(id, on); true }
            } catch (e: Exception) { false }
        }

        @JavascriptInterface fun volume(cmd: String): Boolean {
            return try {
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                when {
                    cmd == "up" -> repeat(3) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, if (it == 2) AudioManager.FLAG_SHOW_UI else 0) }
                    cmd == "down" -> repeat(3) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, if (it == 2) AudioManager.FLAG_SHOW_UI else 0) }
                    cmd == "mute" -> am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, AudioManager.FLAG_SHOW_UI)
                    cmd == "max" -> am.setStreamVolume(AudioManager.STREAM_MUSIC, max, AudioManager.FLAG_SHOW_UI)
                    cmd.startsWith("set:") -> {
                        val pct = (cmd.substring(4).toIntOrNull() ?: 50).coerceIn(0, 100)
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, max * pct / 100, AudioManager.FLAG_SHOW_UI)
                    }
                }
                true
            } catch (e: Exception) { false }
        }

        @JavascriptInterface fun battery(): String {
            return try {
                val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                val lvl = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val st = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                val ch = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
                lvl.toString() + "|" + (if (ch) "1" else "0")
            } catch (e: Exception) { "" }
        }

        @JavascriptInterface fun openApp(name: String): String {
            return try {
                val q = name.lowercase(Locale.ROOT).trim()
                if (q.length < 2) return ""
                val pm = packageManager
                val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val list: List<ResolveInfo> = pm.queryIntentActivities(main, 0)
                var best: ResolveInfo? = null
                var bestLabel = ""
                var bestScore = 0
                for (ri in list) {
                    val label = ri.loadLabel(pm).toString()
                    val l = label.lowercase(Locale.ROOT)
                    var sc = 0
                    if (l == q) sc = 4
                    else if (l.startsWith(q)) sc = 3
                    else if (l.contains(q)) sc = 2
                    else if (l.length >= 4 && q.contains(l)) sc = 1
                    if (sc > bestScore) { bestScore = sc; best = ri; bestLabel = label }
                }
                if (best == null) return ""
                val li = pm.getLaunchIntentForPackage(best.activityInfo.packageName) ?: return ""
                li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runOnUiThread { try { startActivity(li) } catch (e: Exception) { } }
                bestLabel
            } catch (e: Exception) { "" }
        }

        @JavascriptInterface fun lookup(name: String): String {
            if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return ""
            val q = fz(name)
            if (q.length < 2) return ""
            return try {
                val c = contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                    null, null, null)
                var res = ""
                var bestScore = 0
                c?.use {
                    while (it.moveToNext()) {
                        val n = it.getString(0) ?: continue
                        val num = it.getString(1) ?: continue
                        val l = fz(n)
                        if (l.isEmpty()) continue
                        var sc = 0
                        if (l == q) sc = 4
                        else if (l.startsWith(q)) sc = 3
                        else if (l.contains(q)) sc = 2
                        else if (l.length >= 3 && q.contains(l)) sc = 1
                        if (sc > bestScore) { bestScore = sc; res = n + "|" + num }
                    }
                }
                res
            } catch (e: Exception) { "" }
        }

        @JavascriptInterface fun call(num: String): String {
            val n = num.filter { it.isDigit() || it == '+' }
            if (n.length < 3) return "bad"
            runOnUiThread {
                try {
                    val act = if (checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) Intent.ACTION_CALL else Intent.ACTION_DIAL
                    val i = Intent(act, Uri.parse("tel:" + Uri.encode(n)))
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(i)
                } catch (e: Exception) { }
            }
            return "ok"
        }

        @JavascriptInterface fun contacts(): String {
            if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return "[]"
            return try {
                val arr = JSONArray()
                val seen = HashSet<String>()
                val c = contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                    null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC")
                c?.use {
                    while (it.moveToNext()) {
                        val n = it.getString(0) ?: continue
                        val p = it.getString(1) ?: continue
                        val key = n + "|" + p.filter { ch -> ch.isDigit() }
                        if (seen.add(key)) {
                            val o = JSONObject()
                            o.put("n", n)
                            o.put("p", p)
                            arr.put(o)
                        }
                    }
                }
                arr.toString()
            } catch (e: Exception) { "[]" }
        }

        @JavascriptInterface fun answer(speaker: Boolean): Boolean = answerCall(speaker)

        @JavascriptInterface fun reject(): Boolean = endCallNow()

        @JavascriptInterface fun cfg(announce: Boolean, vm: Boolean, delay: Int, greet: String) {
            prefs.edit().putBoolean("cfg_announce", announce).putBoolean("cfg_vm", vm)
                .putInt("cfg_vmdelay", if (delay < 5) 5 else delay).putString("cfg_vmgreet", greet).apply()
        }

        @JavascriptInterface fun voicemails(): String = prefs.getString("vm_list", "[]") ?: "[]"

        @JavascriptInterface fun saveVoicemails(json: String) { prefs.edit().putString("vm_list", json).apply() }

        @JavascriptInterface fun appSettings() {
            runOnUiThread {
                try {
                    val i = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + packageName))
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(i)
                } catch (e: Exception) { }
            }
        }

        @JavascriptInterface fun bg(on: Boolean) {
            prefs.edit().putBoolean("bg_on", on).apply()
            runOnUiThread { bgService(on) }
        }

        @JavascriptInterface fun batterySettings() {
            runOnUiThread {
                try {
                    val i = Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(i)
                } catch (e: Exception) { }
            }
        }

        @JavascriptInterface fun stopSpeak() { runOnUiThread { tts?.stop() } }
        @JavascriptInterface fun listen(lang: String) { runOnUiThread { startListen(lang) } }
        @JavascriptInterface fun stopListen() { runOnUiThread { try { sr?.stopListening() } catch (e: Exception) { } } }
    }

    /* ---------------- incoming calls / voicemail ---------------- */
    private fun startCallWatch() {
        if (psl != null) return
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return
        try {
            val tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            val l = object : PhoneStateListener() {
                override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                    handleCall(state, phoneNumber ?: "")
                }
            }
            psl = l
            tm.listen(l, PhoneStateListener.LISTEN_CALL_STATE)
        } catch (e: Exception) { psl = null }
    }

    private fun nameFor(number: String): String {
        if (number.isEmpty() || checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return ""
        return try {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            var res = ""
            val c = contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
            c?.use { if (it.moveToFirst()) res = it.getString(0) ?: "" }
            res
        } catch (e: Exception) { "" }
    }

    private val announceRun = Runnable {
        if (ringing) {
            val who = if (callName.isNotEmpty()) callName else ""
            js("onIncoming(" + JSONObject.quote(who) + "," + JSONObject.quote(callNum) + ")")
            if (prefs.getBoolean("cfg_announce", true)) {
                val t = if (who.isNotEmpty()) who + " ka call aa raha hai. Uthaun ya kaat doon?" else "Koi unknown number se call aa raha hai. Uthaun ya kaat doon?"
                speakNow(t, "ring")
            }
        }
    }

    private fun handleCall(state: Int, number: String) {
        when (state) {
            TelephonyManager.CALL_STATE_RINGING -> {
                if (number.isNotEmpty() && number != callNum) { callNum = number; callName = nameFor(number) }
                if (ringing) return
                ringing = true
                answered = false
                handler.removeCallbacks(announceRun)
                handler.postDelayed(announceRun, 700)
                if (prefs.getBoolean("cfg_vm", false)) {
                    handler.removeCallbacks(vmRun)
                    handler.postDelayed(vmRun, prefs.getInt("cfg_vmdelay", 20) * 1000L)
                }
            }
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                offhook = true
                answered = true
                handler.removeCallbacks(vmRun)
                handler.removeCallbacks(announceRun)
                if (!vmActive) { try { tts?.stop() } catch (e: Exception) { } }
                js("onCallActive(true)")
            }
            TelephonyManager.CALL_STATE_IDLE -> {
                handler.removeCallbacks(vmRun)
                handler.removeCallbacks(announceRun)
                val missed = ringing && !answered && !vmActive
                val who = if (callName.isNotEmpty()) callName else callNum
                if (vmActive) finishVoicemail()
                ringing = false
                offhook = false
                answered = false
                callNum = ""
                callName = ""
                js("onCallActive(false)")
                if (missed) js("onMissed(" + JSONObject.quote(who) + ")")
            }
        }
    }

    private fun speakNow(t: String, id: String) {
        val s = tts ?: return
        if (!ttsReady) return
        s.setLanguage(Locale("en", "IN"))
        s.setPitch(lastPitch)
        s.setSpeechRate(lastRate)
        s.speak(t, TextToSpeech.QUEUE_FLUSH, null, id)
    }

    private fun answerCall(speaker: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < 26) return false
        if (checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) return false
        return try {
            val tc = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            tc.acceptRingingCall()
            if (speaker) {
                handler.postDelayed({
                    try { am.mode = AudioManager.MODE_IN_CALL; am.isSpeakerphoneOn = true } catch (e: Exception) { }
                }, 900)
            }
            true
        } catch (e: Exception) { false }
    }

    private fun endCallNow(): Boolean {
        if (Build.VERSION.SDK_INT < 28) return false
        if (checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) return false
        return try {
            val tc = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            tc.endCall()
        } catch (e: Exception) { false }
    }

    private fun startVoicemail() {
        if (!ringing || vmActive) return
        if (!answerCall(true)) { js("onNativeError(" + JSONObject.quote("Voicemail ke liye Phone permission chahiye.") + ",'vm')"); return }
        vmActive = true
        vmText.setLength(0)
        vmEndAt = System.currentTimeMillis() + 60000L
        mute(true)
        handler.postDelayed({
            if (vmActive) speakNow(prefs.getString("cfg_vmgreet", defGreet) ?: defGreet, "vmgreet")
        }, 1500)
        handler.postDelayed({
            if (vmActive) { endCallNow(); finishVoicemail() }
        }, 80000)
    }

    private fun vmListen() {
        if (!vmActive) return
        if (System.currentTimeMillis() > vmEndAt) { endCallNow(); finishVoicemail(); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return
        try { vmSr?.destroy() } catch (e: Exception) { }
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        vmSr = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(t: Int, p: Bundle?) {}
            override fun onPartialResults(p: Bundle?) {}
            override fun onResults(p: Bundle?) {
                val t = p?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: ""
                if (t.isNotBlank()) {
                    if (vmText.isNotEmpty()) vmText.append(' ')
                    vmText.append(t)
                }
                handler.postDelayed({ vmListen() }, 300)
            }
            override fun onError(e: Int) {
                handler.postDelayed({ vmListen() }, 700)
            }
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        try { r.startListening(i) } catch (e: Exception) { }
    }

    private fun finishVoicemail() {
        if (!vmActive) return
        vmActive = false
        try { vmSr?.destroy() } catch (e: Exception) { }
        vmSr = null
        mute(false)
        try { am.isSpeakerphoneOn = false; am.mode = AudioManager.MODE_NORMAL } catch (e: Exception) { }
        try { tts?.stop() } catch (e: Exception) { }
        val o = JSONObject()
        o.put("n", callName)
        o.put("p", callNum)
        o.put("t", System.currentTimeMillis())
        o.put("x", vmText.toString().trim())
        val old = try { JSONArray(prefs.getString("vm_list", "[]") ?: "[]") } catch (e: Exception) { JSONArray() }
        val out = JSONArray()
        out.put(o)
        var k = 0
        while (k < old.length() && k < 49) { out.put(old.get(k)); k++ }
        prefs.edit().putString("vm_list", out.toString()).apply()
        js("onVoicemail(" + JSONObject.quote(o.toString()) + ")")
    }

    private fun bgService(on: Boolean) {
        try {
            val i = Intent(this, WakeService::class.java)
            if (on) {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
                if (!bgOn) {
                    bgOn = true
                    handler.postDelayed(tickRun, 2000)
                }
            } else {
                bgOn = false
                handler.removeCallbacks(tickRun)
                stopService(i)
            }
        } catch (e: Exception) { }
    }

    override fun onResume() { super.onResume(); resumed = true }

    override fun onPause() { super.onPause(); resumed = false; killRecognizer() }

    override fun onDestroy() {
        killRecognizer()
        try { vmSr?.destroy() } catch (e: Exception) { }
        try {
            val l = psl
            if (l != null) (getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager).listen(l, PhoneStateListener.LISTEN_NONE)
        } catch (e: Exception) { }
        handler.removeCallbacks(tickRun)
        tts?.shutdown()
        super.onDestroy()
    }
}
