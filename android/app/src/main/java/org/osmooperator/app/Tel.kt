// v0.21 - THE TELEPHONE OF c54x.org, NATIVE: a normal phone and SMS for the mobile of the signed-in user, in place
// of the web console's « Mon mobile » and « Messager ». No SIP: the emulated GSM mobile itself (his own instance,
// MSISDN 19xxxx; the administrator's is the bench's phone, instance 1) is driven through osmo-web's API, with the
// session of the app (C54x.call, cookie g_s2):
//   GET  api/ms      {"actif", "admin", "en_marche", "max", "miens": [{n, etat ("en marche", "demarrage"...), vty, reste,
//                     banc?}], "peut", "pourquoi", "echec"; visitor: "nom", "numero", "imsi", "inscrit"}
//   POST api/ms      {"action": "lancer"} -> {ok, n} | {"action": "arreter", n} | {"action": "relancer", n} -> {ok, info}
//                    (relancer n=1, administrator: the bench's phone again, the bench goes on)
//   GET  api/sms     {"messages": [{"sens": "recu"|"envoye", "num", "texte", "t" (epoch s)}], "moi": "190001",
//                     "appel": "" | CALL_RECEIVED | CALL_PRESENT (rings here) | MO_CALL_PROC | CALL_DELIVERED | ACTIVE ...}
//   POST api/sms     {"vers", "texte"} -> {"messages"} | {"vider": true} -> {"messages": []}
//   POST api/appel   {"action": "appeler", "vers"} | {"action": "decrocher"} | {"action": "raccrocher"} -> {erreur, texte}
//   GET  api/son-ws  [0.24.0] WebSocket: binary s16le 8 kHz both ways (down: what the mobile hears, up: the microphone)
//   GET  api/son     the sound the mobile hears, a never-ending body of raw s16le mono 8 kHz (409: no mobile running)
//   POST api/son     {"pcm": base64 of s16le mono 8 kHz} -> {"ok"} (409 « pas de micro ici »: the bench's phone when
//                    the host's voice holds its uplink: listening only)
// Polled [0.24.0] every 6 s (sms: messages and call state; 15 s on another tab of the app) and 15 s (ms) while the
// app is on screen, not at all in the background (the quota of c54x.org's Worker): an incoming call rings
// (Bench.ring), a new SMS is a notification.
// v0.23 - « DEUX COMPTES »: one C54xPhone per account (slot "" = the app's session, "b" = the second one, see
// Session), each in one half of the screen (compact). Its own session, poll, notifications (named after its
// account), conversations, journal; ONE sound at a time between them (CallAudio.current).
package org.osmooperator.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class C54xPhone(private val a: Activity, private val root: LinearLayout, private val dark: Boolean,
                private val slot: String = "",
                private val signIn: () -> Unit, private val goMsgs: () -> Unit,
                private val onBadge: (Int) -> Unit = {}, private val onIncoming: () -> Unit = {}) {
    /** A half of the split screen: its own small bar (account, Clavier / SMS), a smaller keypad. */
    var compact = false
        set(v) { if (field != v) { field = v; style(); draw() } }
    // ── what c54x.org said last ───────────────────────────────────────────────────────────────────
    @Volatile private var running = false
    @Volatile var visible = false              // the panel shown (an SMS read there needs no notification)
    var page = "calls"                         // calls | msgs
    private var ms: JSONObject? = null
    private var msErr = ""                     // the last refusal of an action on the mobile (the button turns red)
    private var readErr = ""                   // api/ms or api/sms unreadable
    private var busy = ""                      // an action on its way (« démarrage… »)
    private var sinceUp = 0L                   // when the mobile was first seen running, not yet registered
    private var messages = JSONArray()
    private var moi = ""
    @Volatile private var appel = ""           // the call control state of his mobile
    private var appelVers = ""                 // the number dialled from here
    private var appelDebut = 0L
    private var first = true
    private var recusVus = -1
    private var avec = ""                      // the conversation open ("": the list of contacts)
    private val prefs = a.getSharedPreferences("compte", Context.MODE_PRIVATE)
    private val audio = CallAudio(a, slot, { t -> a.runOnUiThread { soundNote = t; drawCall(); drawBar() } },
        { soundOff = true })                      // the other half took the sound: not taken back by itself
    private fun k(name: String) = if (slot.isEmpty()) name else "${name}_$slot"     // its own keys in « compte »
    private var soundNote = ""
    private var soundOff = false               // the user cut the sound of this call

    // ── the views ─────────────────────────────────────────────────────────────────────────────────
    private val bar = LinearLayout(a)              // compact: who, then Clavier / SMS
    private val barWho = TextView(a)
    private val barCalls = Button(a, null, android.R.attr.borderlessButtonStyle)
    private val barMsgs = Button(a, null, android.R.attr.borderlessButtonStyle)
    private val mobileRow = LinearLayout(a)
    private val mobileBtn = Button(a)
    private val mobileSpin = ProgressBar(a)
    private val head = TextView(a)
    private val callBox = LinearLayout(a)
    private val callText = TextView(a)
    private val callButtons = LinearLayout(a)
    private val body = LinearLayout(a)
    private val number = EditText(a)
    private val callLog = TextView(a)
    private val note = TextView(a)

    private fun dp(v: Float) = (v * a.resources.displayMetrics.density).toInt()
    private fun btn(t: String, f: () -> Unit) = Button(a).apply { text = t; isAllCaps = false; setOnClickListener { f() } }
    private fun wm() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    private fun w1() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    init {
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(12f), dp(6f), dp(12f), 0)
        bar.gravity = Gravity.CENTER_VERTICAL
        barWho.textSize = 13f; barWho.setTypeface(null, Typeface.BOLD); barWho.maxLines = 1
        bar.addView(barWho, w1())
        for ((b, p) in listOf(barCalls to "calls", barMsgs to "msgs")) {
            b.isAllCaps = false; b.textSize = 13f; b.minWidth = 0; b.minimumWidth = 0; b.setPadding(dp(8f), 0, dp(8f), 0)
            b.setOnClickListener { go(p) }
            bar.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38f)))
        }
        bar.visibility = View.GONE
        root.addView(bar, wm())
        // « Lancer mon mobile »: ONE button, its colour is the state (outlined: stopped, green: up and registered,
        // red: an error); a spinner beside it while it starts
        mobileRow.gravity = Gravity.CENTER_VERTICAL
        mobileBtn.isAllCaps = false; mobileBtn.textSize = 16f; mobileBtn.minHeight = dp(52f)
        mobileBtn.stateListAnimator = null
        mobileBtn.setOnClickListener { mobileTap() }
        mobileRow.addView(mobileBtn, w1())
        mobileSpin.isIndeterminate = true
        mobileRow.addView(mobileSpin, LinearLayout.LayoutParams(dp(36f), dp(36f)).apply { leftMargin = dp(8f) })
        root.addView(mobileRow, wm())
        head.textSize = 12f; head.alpha = 0.8f; head.gravity = Gravity.CENTER
        root.addView(head, wm())
        callBox.orientation = LinearLayout.VERTICAL
        callBox.setPadding(dp(14f), dp(12f), dp(14f), dp(8f))
        callBox.visibility = View.GONE
        callText.textSize = 18f; callText.setTypeface(null, Typeface.BOLD); callText.gravity = Gravity.CENTER
        callBox.addView(callText, wm())
        callBox.addView(callButtons, wm())
        root.addView(callBox, wm().apply { topMargin = dp(8f) })
        body.orientation = LinearLayout.VERTICAL
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        note.textSize = 12f; note.alpha = 0.85f
        number.hint = "Numéro"; number.inputType = InputType.TYPE_CLASS_PHONE
        number.gravity = Gravity.CENTER; number.textSize = 28f
        callLog.textSize = 12f; callLog.alpha = 0.75f; callLog.setTextIsSelectable(true)
        callLog.text = prefs.getString(k("c54x_journal"), "")
        draw()
    }

    /** Sizes: full screen, or a half. */
    private fun style() {
        bar.visibility = if (compact) View.VISIBLE else View.GONE
        mobileBtn.textSize = if (compact) 14f else 16f; mobileBtn.minHeight = dp(if (compact) 40f else 52f)
        mobileBtn.minimumHeight = mobileBtn.minHeight
        head.maxLines = if (compact) 2 else 6
        number.textSize = if (compact) 20f else 28f
        root.setPadding(dp(if (compact) 8f else 12f), dp(if (compact) 2f else 6f), dp(if (compact) 8f else 12f), 0)
    }

    /** Its page: inside the half when compact, else through the bar of the activity. */
    private fun go(p: String) { if (compact) { page = p; draw() } else if (p == "msgs") goMsgs() else { page = p; draw() } }

    /** Who this phone is: the name (api/ms), the number, administrator; for the notifications and the bar. */
    fun who(): String {
        val d = ms
        val n = numero()
        val nom = d?.optString("nom")?.takeIf { it.isNotEmpty() } ?: Session.email(a, slot).substringBefore('@')
        return listOf(if (d?.optBoolean("admin") == true) "admin" else nom, n).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "compte" }
    }

    private fun drawBar() {
        if (!compact) return
        barWho.text = (if (audio.on) "🔊 " else "") + (if (Session.valid(a, slot)) who() else "non connecté")
        val n = unread()
        barCalls.text = "Clavier"; barMsgs.text = if (n > 0) "SMS ($n)" else "SMS"
        barCalls.alpha = if (page == "calls") 1f else 0.5f; barMsgs.alpha = if (page == "msgs") 1f else 0.5f
    }

    // ── the poll: while the app is on screen ─────────────────────────────────────────────────────
    // [0.24.0] every request goes through c54x.org's Cloudflare Worker, whose free plan stops at 100 000 a
    // day (error 1027 on 2026-12-17): api/sms every 6 s (15 s on another tab of the app), api/ms every 15 s,
    // NOTHING while the app is in the background or the screen is off (MainActivity onStart / onStop);
    // the sound of a call is one WebSocket (CallAudio), not a request every 200 ms.
    companion object {
        @Volatile var shown = true
        private val polls = mutableListOf<Thread>()
        /** MainActivity.onStart: the app is seen again, the poll at once. */
        fun wake() { shown = true; synchronized(polls) { polls.forEach { it.interrupt() } } }
    }

    fun start() {
        if (running) return
        running = true
        val t = thread(name = "c54x-tel") {
            var msAt = 0L; var smsAt = 0L
            while (running) {
                val now = SystemClock.elapsedRealtime()
                if (shown && Session.valid(a, slot)) {
                    if (now - smsAt >= (if (visible) 6000 else 15000)) {
                        smsAt = now
                        try { val r = C54x.call(a, "sms", null, 8000, slot); a.runOnUiThread { gotSms(r) } }
                        catch (e: Exception) { a.runOnUiThread { readErr = "c54x.org injoignable"; drawHead() } }
                    }
                    if (now - msAt >= 15000) {
                        msAt = now
                        try { val r = C54x.call(a, "ms", null, 8000, slot); a.runOnUiThread { gotMs(r) } } catch (e: Exception) { }
                    }
                }
                try { Thread.sleep(1000) } catch (e: InterruptedException) { smsAt = 0L; msAt = 0L }
            }
            synchronized(polls) { polls.remove(Thread.currentThread()) }
        }
        synchronized(polls) { polls.add(t) }
    }

    fun stop() { running = false; audio.stop(); Bench.stopRing() }

    /** Signed out: nothing of his is kept on screen. */
    fun forget() {
        audio.stop(); Bench.stopRing()
        ms = null; messages = JSONArray(); moi = ""; appel = ""; avec = ""; first = true; recusVus = -1
        msErr = ""; readErr = ""; busy = ""; sinceUp = 0
        draw()
    }

    private fun refreshMs() {
        thread { try { val r = C54x.call(a, "ms", null, 8000, slot); a.runOnUiThread { gotMs(r) } } catch (x: Exception) { } }
    }

    private fun gotMs(r: C54x.Reply) {
        val d = r.json
        if (r.ok && d != null) { ms = d; readErr = "" } else readErr = r.why()
        drawHead()
    }

    private fun gotSms(r: C54x.Reply) {
        val d = r.json
        if (!r.ok || d == null || !d.has("messages")) { readErr = r.why(); drawHead(); return }
        val m = d.optJSONArray("messages") ?: JSONArray()
        moi = d.optString("moi", moi)
        if (readErr.isNotEmpty()) { readErr = ""; drawHead() }
        val recus = (0 until m.length()).mapNotNull { m.optJSONObject(it) }.filter { it.optString("sens") == "recu" }
        if (!first && recusVus >= 0 && recus.size > recusVus) {
            for (o in recus.takeLast(recus.size - recusVus)) {
                val lu = visible && page == "msgs" && avec == o.optString("num") && a.hasWindowFocus()
                if (!lu) Bench.notify(a, "SMS de ${o.optString("num")} → ${who()}", o.optString("texte"))
            }
        }
        if (first && !prefs.contains(k("c54x_lus"))) {      // the first run: what is already there counts as read
            val read = JSONObject()
            for (o in recus) read.put(o.optString("num"), read.optInt(o.optString("num")) + 1)
            prefs.edit().putString(k("c54x_lus"), read.toString()).apply()
        }
        first = false; recusVus = recus.size
        val changed = m.toString() != messages.toString()
        messages = m
        setAppel(d.optString("appel", ""))
        if (changed && page == "msgs") drawBody()
        onBadge(unread()); drawBar()
    }

    private fun incoming(e: String) = e == "CALL_RECEIVED" || e == "CALL_PRESENT"

    private fun setAppel(e: String) {
        if (e == appel) { drawCall(); return }
        val was = appel
        appel = e
        if (incoming(e)) {
            Bench.ring(a, "un correspondant, sur ${who()}"); journal("Appel entrant")
            if (!visible || page != "calls") { if (compact) { page = "calls"; draw() }; onIncoming() }
        } else Bench.stopRing()
        if (e == "ACTIVE") { appelDebut = SystemClock.elapsedRealtime(); journal("En communication" + if (appelVers.isNotEmpty()) " avec $appelVers" else "") }
        if (e.isEmpty()) {
            if (was == "ACTIVE") journal("Fin de l'appel (${dur()})") else if (incoming(was)) journal("Appel manqué ou refusé")
            appelVers = ""; appelDebut = 0; soundOff = false
        }
        // the sound: on while a call is up (not while it only rings here), unless cut by the user or held by the
        // other account's half (one sound at a time: switched by hand, « Son »)
        if (e.isNotEmpty() && !incoming(e) && !soundOff && CallAudio.free(audio)) audio.start() else if (e.isEmpty()) audio.stop()
        drawCall()
    }

    private fun dur(): String {
        if (appelDebut == 0L) return "0:00"
        val s = (SystemClock.elapsedRealtime() - appelDebut) / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun journal(t: String) {
        val h = SimpleDateFormat("dd/MM HH:mm", Locale.ROOT).format(Date())
        val l = ("$h  $t\n" + (prefs.getString(k("c54x_journal"), "") ?: "")).lines().filter { it.isNotBlank() }.take(30).joinToString("\n")
        prefs.edit().putString(k("c54x_journal"), l).apply()
        callLog.text = l
    }

    private fun numero(): String = ms?.optString("numero")?.takeIf { it.isNotEmpty() } ?: moi

    private fun miens(): List<JSONObject> = ms?.optJSONArray("miens")?.let { m -> (0 until m.length()).mapNotNull { m.optJSONObject(it) } } ?: emptyList()

    /** The mobile of this screen: the visitor's instance, or the bench's phone (instance 1) for the administrator. */
    private fun mine(): JSONObject? = miens().firstOrNull { it.optBoolean("banc") } ?: miens().firstOrNull()

    private fun up(): Boolean = mine()?.optString("etat") == "en marche"
    private fun starting(): Boolean = miens().any { it.optString("etat").startsWith("demarr") }

    // ── actions ───────────────────────────────────────────────────────────────────────────────────
    private fun api(path: String, body: JSONObject, done: (JSONObject?, String?) -> Unit) {
        thread {
            val r = try { C54x.call(a, path, body, 20000, slot) } catch (e: Exception) { null }
            val d = r?.json
            val err = when {
                r == null -> "c54x.org injoignable"
                !r.ok -> r.why()
                else -> d?.optString("erreur")?.takeIf { it.isNotEmpty() && it != "null" }
            }
            a.runOnUiThread { if (!a.isDestroyed) done(d, err) }
        }
    }

    private fun say(t: String) { note.text = t }

    fun dial(n: String) {
        val v = n.replace(Regex("[^0-9+*#]"), "")
        if (v.isEmpty()) return say("Tapez un numéro")
        if (!up()) return say("Lancez d'abord votre mobile (bouton en haut)")
        appelVers = v; soundOff = false
        journal("Appel vers $v")
        audio.start()                      // the ringing tone and the network's answer are heard too
        say("Appel de $v…")
        drawCall()
        api("appel", JSONObject().put("action", "appeler").put("vers", v)) { _, e ->
            say(e ?: "")
            if (e != null) { journal("Appel refusé : $e"); appelVers = ""; if (appel.isEmpty()) audio.stop(); drawCall() }
        }
    }

    private fun answer() {
        Bench.stopRing(); soundOff = false; audio.start()
        api("appel", JSONObject().put("action", "decrocher")) { _, e -> say(e ?: "") }
    }

    private fun hangup() {
        Bench.stopRing()
        api("appel", JSONObject().put("action", "raccrocher")) { _, e -> say(e ?: ""); if (appel.isEmpty()) { audio.stop(); appelVers = ""; drawCall() } }
    }

    private fun msAction(o: JSONObject, wait: String) {
        busy = wait; msErr = ""; drawHead()
        api("ms", o) { d, e ->
            busy = ""
            if (e != null) msErr = e else d?.optString("info")?.takeIf { it.isNotEmpty() }?.let { say(it) }
            sinceUp = 0
            drawHead(); refreshMs()
        }
    }

    /** The button: stopped -> lancer; up -> Relancer / Arrêter (the administrator: his other instances too). */
    private fun mobileTap() {
        if (!Session.valid(a, slot)) return signIn()
        val d = ms ?: return refreshMs()
        val admin = d.optBoolean("admin")
        val acts = ArrayList<Pair<String, () -> Unit>>()
        for (m in miens()) {
            val n = m.optInt("n"); val banc = m.optBoolean("banc")
            val nom = if (banc) "le téléphone du banc" else if (admin) "l'instance $n" else "mon mobile"
            if (!banc || m.optString("etat") == "en marche" || admin)
                acts.add("Relancer $nom" + (if (banc) " (le banc continue)" else "") to {
                    msAction(JSONObject().put("action", "relancer").put("n", n), "Relance de $nom…") })
            if (!banc) acts.add("Arrêter $nom" to { msAction(JSONObject().put("action", "arreter").put("n", n), "Arrêt…") })
        }
        if (d.optBoolean("peut")) acts.add((if (admin) "Lancer un autre mobile" else "Lancer mon mobile") to {
            msAction(JSONObject().put("action", "lancer"), "Démarrage… (une minute)") })
        // stopped, and launching is all there is: no menu
        if (!admin && miens().isEmpty() && d.optBoolean("peut")) return acts.last().second()
        if (acts.isEmpty()) { msErr = d.optString("pourquoi").ifEmpty { "rien à faire pour l'instant" }; drawHead(); return }
        AlertDialog.Builder(a).setTitle("Mon mobile" + numero().let { if (it.isNotEmpty()) " · $it" else "" })
            .setItems(acts.map { it.first }.toTypedArray()) { _, i -> acts[i].second() }
            .setNegativeButton("Annuler", null).show()
    }

    private fun send(to: String, t: String, box: EditText) {
        val txt = t.trim()
        if (txt.isEmpty()) return
        say("Envoi…")
        api("sms", JSONObject().put("vers", to).put("texte", txt)) { d, e ->
            if (e != null) { say(e); return@api }
            box.setText(""); say("Remis à votre mobile à " + SimpleDateFormat("HH:mm", Locale.ROOT).format(Date()))
            d?.optJSONArray("messages")?.let { messages = it; drawBody() }
        }
    }

    /** The 🗑 of the bar: every conversation erased (sms.txt of his mobile and its thread), and the call journal. */
    fun wipe() {
        AlertDialog.Builder(a).setMessage("Effacer toutes les conversations et le journal des appels de votre mobile ?")
            .setPositiveButton("Effacer") { _, _ ->
                prefs.edit().remove(k("c54x_journal")).apply(); callLog.text = ""
                api("sms", JSONObject().put("vider", true)) { d, e ->
                    say(e ?: "Conversations effacées")
                    if (e == null) {
                        messages = d?.optJSONArray("messages") ?: JSONArray(); recusVus = 0
                        prefs.edit().remove(k("c54x_lus")).remove(k("c54x_contacts")).apply(); avec = ""; drawBody()
                    }
                }
            }.setNegativeButton("Annuler", null).show()
    }

    // ── drawing ───────────────────────────────────────────────────────────────────────────────────
    fun show(p: String) { page = p; visible = true; draw() }

    fun draw() { drawBar(); drawHead(); drawCall(); drawBody() }

    private fun paint(fill: Int?, stroke: Int, text: Int) {
        mobileBtn.background = GradientDrawable().apply {
            cornerRadius = dp(26f).toFloat(); setStroke(dp(2f), stroke); setColor(fill ?: Color.TRANSPARENT) }
        mobileBtn.setTextColor(text)
    }

    private fun drawHead() {
        val plain = if (dark) Color.rgb(241, 245, 255) else Color.rgb(40, 40, 40)
        val green = Color.rgb(38, 162, 105); val red = Color.rgb(214, 48, 49)
        if (!Session.valid(a, slot)) {
            mobileSpin.visibility = View.GONE
            mobileBtn.text = "Se connecter pour avoir mon mobile"
            paint(null, plain, plain)
            head.text = "c54x.org : un numéro GSM du banc, des appels et des SMS, sans carte SIM."
            return
        }
        val d = ms
        val num = numero()
        if (d == null) {
            mobileSpin.visibility = View.VISIBLE
            mobileBtn.text = "Mon mobile…"; paint(null, plain, plain)
            head.text = readErr.ifEmpty { "lecture de l'état de votre mobile…" }
            return
        }
        val admin = d.optBoolean("admin")
        val m = mine()
        val etat = m?.optString("etat") ?: ""
        val isUp = etat == "en marche"
        val ok = isUp && (admin || d.optBoolean("inscrit"))
        if (ok) msErr = ""                     // up and registered: an old refusal is over
        if (isUp && !ok) { if (sinceUp == 0L) sinceUp = SystemClock.elapsedRealtime() } else sinceUp = 0
        val lost = isUp && !ok && SystemClock.elapsedRealtime() - sinceUp > 120_000     // up, no cell for 2 min
        val err = msErr.ifEmpty { d.optString("echec") }.ifEmpty { if (lost) "en marche mais pas inscrit sur le réseau (pas de cellule ?)" else "" }
        val startingNow = busy.isNotEmpty() || etat.startsWith("demarr") || (isUp && !ok && !lost)
        mobileSpin.visibility = if (startingNow && err.isEmpty()) View.VISIBLE else View.GONE
        val label = if (num.isNotEmpty()) " · $num" else ""
        when {
            err.isNotEmpty() -> { mobileBtn.text = "Mon mobile$label : erreur"; paint(red, red, Color.WHITE) }
            ok -> { mobileBtn.text = "Mon mobile$label ✓"; paint(green, green, Color.WHITE) }
            startingNow -> { mobileBtn.text = (if (busy.isNotEmpty()) busy else "Démarrage…") + label; paint(null, plain, plain) }
            else -> { mobileBtn.text = (if (admin) "Mon mobile (banc) : arrêté" else "Lancer mon mobile") + label; paint(null, plain, plain) }
        }
        val sb = StringBuilder()
        if (admin) sb.append("Administrateur : le téléphone du banc (instance 1)")
        else if (d.optString("nom").isNotEmpty()) sb.append(d.optString("nom"))
        val autres = miens().filter { it !== m }
        if (autres.isNotEmpty()) sb.append(" · ").append(autres.joinToString(" · ") { "instance ${it.optInt("n")} : ${it.optString("etat")}" })
        if (m != null && !m.isNull("reste") && m.has("reste")) sb.append(" · encore ${(m.optInt("reste") + 59) / 60} min")
        if (isUp && !admin) sb.append(if (d.optBoolean("inscrit")) " · inscrit sur le réseau" else " · pas encore inscrit")
        if (err.isNotEmpty()) sb.append("\n").append(err)
        else if (m == null && d.optString("pourquoi").isNotEmpty()) sb.append("\n").append(d.optString("pourquoi"))
        if (readErr.isNotEmpty()) sb.append("\n").append(readErr)
        head.text = sb.toString().trim().trimStart('·', ' ')
    }

    private fun drawCall() {
        val e = appel
        callBox.visibility = if (e.isEmpty() && !audio.on && appelVers.isEmpty()) View.GONE else View.VISIBLE
        callBox.background = GradientDrawable().apply { cornerRadius = dp(20f).toFloat()
            setColor(if (incoming(e)) Color.argb(90, 255, 122, 0) else Color.argb(60, 38, 162, 105)) }
        val etat = when {
            incoming(e) -> "Appel entrant"
            e == "ACTIVE" -> "En communication · ${dur()}"
            e == "CALL_DELIVERED" -> "Ça sonne…"
            e == "MO_CALL_PROC" || e == "CALL_INIT" || e.isEmpty() -> "Appel en cours…"
            e == "DISCONNECT_REQ" || e == "RELEASE_REQ" || e == "DISCONNECT_IND" -> "Fin de l'appel"
            else -> e
        }
        callText.textSize = if (compact) 15f else 18f
        callText.text = (if (appelVers.isNotEmpty()) "$appelVers\n" else "") + etat +
            (if (soundNote.isNotEmpty()) "\n$soundNote" else "")
        callButtons.removeAllViews()
        if (incoming(e)) callButtons.addView(btn("Décrocher") { answer() }.apply {
            background = GradientDrawable().apply { cornerRadius = dp(22f).toFloat(); setColor(Color.rgb(38, 162, 105)) }; setTextColor(Color.WHITE) }, w1())
        callButtons.addView(btn("Raccrocher") { hangup() }.apply {
            background = GradientDrawable().apply { cornerRadius = dp(22f).toFloat(); setColor(Color.rgb(214, 48, 49)) }; setTextColor(Color.WHITE) }, w1())
        if (!incoming(e)) {
            callButtons.addView(btn(if (audio.speaker) "HP ✓" else "HP") { audio.setSpeaker(!audio.speaker); drawCall() }, w1())
            callButtons.addView(btn(if (audio.muted) "Micro ✗" else "Micro") { audio.muted = !audio.muted; drawCall() }, w1())
            callButtons.addView(btn(if (audio.on) "Son ✓" else if (compact) "Son ici" else "Son") {
                if (audio.on) { soundOff = true; audio.stop() } else { soundOff = false; audio.start() }; drawCall() }, w1())
        }
    }

    /** Called by the activity's 300 ms tick: the duration of the call. */
    fun tick() { if (visible && appel == "ACTIVE") drawCall() }

    private fun drawBody() {
        body.removeAllViews()
        if (page == "msgs") drawMessages() else drawDialer()
    }

    private fun detach(v: View) { (v.parent as? ViewGroup)?.removeView(v) }

    private fun drawDialer() {
        val sv = ScrollView(a)
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        detach(number)
        col.addView(number, wm())
        val grid = GridLayout(a).apply { columnCount = 3 }
        for (k in listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#")) {
            val b = Button(a, null, android.R.attr.borderlessButtonStyle).apply {
                text = k; textSize = if (compact) 18f else 24f; isAllCaps = false
                setOnClickListener { val s = number.selectionStart.coerceAtLeast(0); number.text.insert(s, k) }
                if (k == "0") setOnLongClickListener { number.text.append("+"); true }
            }
            grid.addView(b, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                width = 0; height = dp(if (compact) 40f else 56f) })
        }
        col.addView(grid, wm())
        val row = LinearLayout(a)
        row.addView(btn("⌫") { val t = number.text; if (t.isNotEmpty()) t.delete(t.length - 1, t.length) }, LinearLayout.LayoutParams(dp(if (compact) 52f else 64f), dp(if (compact) 46f else 60f)))
        row.addView(btn("Appeler") { dial(number.text.toString()) }.apply {
            background = GradientDrawable().apply { cornerRadius = dp(30f).toFloat(); setColor(Color.rgb(38, 162, 105)) }
            setTextColor(Color.WHITE); textSize = 18f },
            LinearLayout.LayoutParams(0, dp(if (compact) 46f else 60f), 1f).apply { leftMargin = dp(8f); rightMargin = dp(8f) })
        row.addView(btn("SMS") {
            val n = number.text.toString().replace(Regex("[^0-9+]"), "")
            if (n.isNotEmpty()) { addContact(n); avec = n; go("msgs") } else say("Tapez le numéro à qui écrire")
        }, LinearLayout.LayoutParams(dp(if (compact) 60f else 72f), dp(if (compact) 46f else 60f)))
        col.addView(row, wm().apply { topMargin = dp(4f) })
        col.addView(btn(if (compact) "Écho (600)" else "Test d'écho : appeler le 600 (vous vous entendez)") { number.setText("600"); dial("600") }, wm().apply { topMargin = dp(6f) })
        detach(note)
        col.addView(note, wm())
        detach(callLog)
        if (!compact) {
            col.addView(TextView(a).apply { text = "Journal des appels"; setTypeface(null, Typeface.BOLD); setPadding(0, dp(10f), 0, 0) }, wm())
            col.addView(callLog, wm())
        }
        sv.addView(col)
        body.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun contactsAdded(): List<String> = (prefs.getString(k("c54x_contacts"), "") ?: "").split(",").filter { it.isNotBlank() }
    private fun addContact(n: String) { if (n !in contactsAdded()) prefs.edit().putString(k("c54x_contacts"), (contactsAdded() + n).joinToString(",")).apply() }
    private fun lus(): JSONObject = try { JSONObject(prefs.getString(k("c54x_lus"), "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
    private fun list() = (0 until messages.length()).mapNotNull { messages.optJSONObject(it) }

    private fun drawMessages() { if (avec.isEmpty()) drawContacts() else drawConversation(avec) }

    private fun drawContacts() {
        val all = list()
        val nums = LinkedHashSet<String>()
        all.reversed().forEach { nums.add(it.optString("num")) }
        contactsAdded().reversed().forEach { nums.add(it) }
        nums.remove("")
        val lus = lus()
        val top = LinearLayout(a)
        val nouveau = EditText(a).apply { hint = "Nouveau message : numéro"; inputType = InputType.TYPE_CLASS_PHONE }
        top.addView(nouveau, w1())
        top.addView(btn("Écrire") {
            val n = nouveau.text.toString().replace(Regex("[^0-9+]"), "")
            if (n.isNotEmpty()) { addContact(n); avec = n; drawBody() } })
        body.addView(top, wm())
        detach(note)
        body.addView(note, wm())
        val sv = ScrollView(a)
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        if (nums.isEmpty()) col.addView(TextView(a).apply {
            text = "Aucune conversation : écrivez à un numéro (190001, 100101…), ou attendez un SMS."; setPadding(0, dp(16f), 0, 0) })
        for (n in nums) {
            val fil = all.filter { it.optString("num") == n }
            val nonLus = fil.count { it.optString("sens") == "recu" } - lus.optInt(n)
            val last = fil.lastOrNull()
            val row = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(Color.argb(if (dark) 50 else 30, 53, 132, 228)) }
                setOnClickListener { avec = n; drawBody() }
                setOnLongClickListener { number.setText(n); dial(n); true }
            }
            row.addView(TextView(a).apply {
                text = n + (if (nonLus > 0) "   ($nonLus nouveau${if (nonLus > 1) "x" else ""})" else "")
                textSize = 17f; setTypeface(null, Typeface.BOLD); if (nonLus > 0) setTextColor(Color.rgb(255, 122, 0)) })
            if (last != null) row.addView(TextView(a).apply {
                text = (if (last.optString("sens") == "envoye") "Vous : " else "") +
                    last.optString("texte").replace("\n", " ").take(80) + "  · " + heure(last.optDouble("t")); alpha = 0.75f; maxLines = 1 })
            col.addView(row, wm().apply { topMargin = dp(6f) })
        }
        sv.addView(col)
        body.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun heure(t: Double) = if (t.isNaN() || t <= 0) "" else SimpleDateFormat("dd/MM HH:mm", Locale.ROOT).format(Date((t * 1000).toLong()))

    private fun drawConversation(n: String) {
        val fil = list().filter { it.optString("num") == n }
        val lus = lus(); lus.put(n, fil.count { it.optString("sens") == "recu" })
        prefs.edit().putString(k("c54x_lus"), lus.toString()).apply()
        onBadge(unread()); drawBar()
        val top = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(btn("←") { avec = ""; drawBody() }, LinearLayout.LayoutParams(dp(56f), ViewGroup.LayoutParams.WRAP_CONTENT))
        top.addView(TextView(a).apply { text = n; textSize = 18f; setTypeface(null, Typeface.BOLD); setPadding(dp(8f), 0, 0, 0) }, w1())
        top.addView(btn("Appeler") { number.setText(n); dial(n) })
        body.addView(top, wm())
        detach(note)
        body.addView(note, wm())
        val sv = ScrollView(a).apply { isFillViewport = true }
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM; setPadding(0, dp(4f), 0, dp(4f)) }
        if (fil.isEmpty()) col.addView(TextView(a).apply { text = "Rien encore échangé avec $n."; alpha = 0.7f })
        for (m in fil) {
            val out = m.optString("sens") == "envoye"
            val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = if (out) Gravity.END else Gravity.START }
            box.addView(TextView(a).apply {
                text = m.optString("texte"); textSize = 16f; setTextIsSelectable(true)
                setPadding(dp(14f), dp(9f), dp(14f), dp(9f)); maxWidth = dp(280f); setTextColor(Color.WHITE)
                background = GradientDrawable().apply { cornerRadius = dp(18f).toFloat()
                    setColor(if (out) Color.rgb(38, 162, 105) else if (dark) Color.rgb(40, 100, 170) else Color.rgb(53, 132, 228)) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            box.addView(TextView(a).apply { text = heure(m.optDouble("t")); textSize = 11f; alpha = 0.6f },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            col.addView(box, wm().apply { topMargin = dp(8f) })
        }
        sv.addView(col)
        body.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        sv.post { sv.fullScroll(View.FOCUS_DOWN) }
        val bottom = LinearLayout(a)
        val txt = EditText(a).apply {
            hint = "Message (160 caractères)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            filters = arrayOf(android.text.InputFilter.LengthFilter(160)) }
        bottom.addView(txt, w1())
        bottom.addView(btn("Envoyer") { send(n, txt.text.toString(), txt) })
        body.addView(bottom, wm())
    }

    /** Unread SMS, for the Messages button of the bar. */
    fun unread(): Int {
        val lus = lus()
        return list().filter { it.optString("sens") == "recu" }.groupBy { it.optString("num") }
            .entries.sumOf { (n, l) -> (l.size - lus.optInt(n)).coerceAtLeast(0) }
    }
}

/** The sound of the call, as the console plays it. [0.24.0] Both ways in ONE WebSocket, api/son-ws (one request
 *  through c54x.org's Worker for the whole call): binary frames of s16le 8 kHz, what the mobile hears to the
 *  earpiece, the microphone 40 ms at a time back. If the WebSocket does not open (an older osmo-web, a proxy):
 *  the HTTP way, GET api/son to the earpiece, the microphone 200 ms at a time by POST api/son.
 *  Echo cancellation: the voice-communication source and mode. */
class CallAudio(private val ctx: Context, private val slot: String, private val say: (String) -> Unit,
                private val stolen: () -> Unit = {}) {
    companion object {
        /** The one sound of the app (« Deux comptes »: the half that holds the microphone and the earpiece). */
        @Volatile var current: CallAudio? = null
        fun free(a: CallAudio) = current == null || current === a
    }
    @Volatile var on = false; private set
    @Volatile var muted = false
    var speaker = false; private set
    @Volatile private var gen = 0
    @Volatile private var ws: okhttp3.WebSocket? = null      // open: the microphone goes there too
    @Volatile private var viaHttp = false                    // the WebSocket never opened: POST api/son
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val client by lazy {
        okhttp3.OkHttpClient.Builder().connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS).pingInterval(20, java.util.concurrent.TimeUnit.SECONDS).build()
    }

    fun start() {
        val prev = synchronized(CallAudio::class.java) { current.also { current = this } }
        if (prev != null && prev !== this) { prev.stop(); prev.stolen(); prev.say("") }      // the sound moves here
        begin()
    }

    @Synchronized private fun begin() {
        if (on) return
        on = true; val g = ++gen; viaHttp = false
        try { am.mode = AudioManager.MODE_IN_COMMUNICATION } catch (e: Exception) { }
        say("son : connexion…")
        thread(name = "son-dl") { listen(g) }
        thread(name = "son-ul") { talk(g) }
    }

    @Synchronized fun stop() {
        synchronized(CallAudio::class.java) { if (current === this) current = null }
        if (!on) return
        on = false; gen++; muted = false
        ws?.let { ws = null; try { it.close(1000, null) } catch (e: Exception) { } }
        try { @Suppress("DEPRECATION") am.isSpeakerphoneOn = false; am.mode = AudioManager.MODE_NORMAL } catch (e: Exception) { }
        speaker = false
        say("")
    }

    fun setSpeaker(v: Boolean) {
        speaker = v
        try { @Suppress("DEPRECATION") am.isSpeakerphoneOn = v } catch (e: Exception) { }
    }

    private fun listen(g: Int) {
        val min = AudioTrack.getMinBufferSize(8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(8000).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(min, 3200) * 2).setTransferMode(AudioTrack.MODE_STREAM).build()
        } catch (e: Exception) { say("son : haut-parleur indisponible"); return }
        track.play()
        var http = false                                   // the WebSocket never opened: the HTTP way from now on
        try {
            while (on && gen == g) {
                if (!http) {
                    when (socket(g, track)) {
                        WS_FIN -> return
                        WS_NON -> { http = true; viaHttp = true }
                        else -> { if (on && gen == g) try { Thread.sleep(2000) } catch (e: InterruptedException) { } }
                    }
                    continue
                }
                try {
                    val h = URL(C54x.API + "son").openConnection() as HttpURLConnection
                    h.instanceFollowRedirects = false
                    h.connectTimeout = 8000; h.readTimeout = 10000      // osmo-web sends silence every 2 s at worst
                    h.setRequestProperty("User-Agent", C54x.UA)
                    h.setRequestProperty("Cookie", C54x.cookie(ctx, slot))
                    val code = h.responseCode
                    if (code != 200) {
                        val why = try { JSONObject(h.errorStream?.bufferedReader()?.readText() ?: "").optString("erreur") } catch (e: Exception) { "" }
                        say("son : " + why.ifEmpty { "HTTP $code" })
                        h.disconnect()
                        if (code == 403 || code in 300..399) return
                        Thread.sleep(2000); continue            // 409: the mobile is (re)starting
                    }
                    val inp = h.inputStream
                    val buf = ByteArray(1601)
                    var have = 0                                // an odd byte kept for the next read
                    say("son : écoute")
                    while (on && gen == g) {
                        val n = inp.read(buf, have, 1600 - have)
                        if (n < 0) break
                        val len = have + n
                        val even = len and 1.inv()
                        if (even > 0 && !(on && gen == g)) break
                        if (even > 0) track.write(buf, 0, even)
                        have = len - even
                        if (have == 1) buf[0] = buf[even]
                    }
                    try { h.disconnect() } catch (e: Exception) { }
                } catch (e: Exception) {
                    if (on && gen == g) { say("son : reconnexion (${e.javaClass.simpleName})"); Thread.sleep(2000) }
                }
            }
        } finally {
            try { track.stop(); track.release() } catch (e: Exception) { }
        }
    }

    private val WS_FIN = 0; private val WS_NON = 1; private val WS_ENCORE = 2

    /** One WebSocket api/son-ws, until it closes: WS_FIN (refused for good: signed out), WS_NON (never opened, not
     *  a refusal of osmo-web: take the HTTP way), WS_ENCORE (it ran, or 409 the mobile is (re)starting: again). */
    private fun socket(g: Int, track: AudioTrack): Int {
        val fin = java.util.concurrent.CountDownLatch(1)
        var ouvert = false; var code = 0; var why = ""
        val req = okhttp3.Request.Builder().url(C54x.API + "son-ws")
            .header("User-Agent", C54x.UA).header("Cookie", C54x.cookie(ctx, slot)).build()
        var reste: Byte? = null                                    // an odd byte kept for the next frame
        val w = client.newWebSocket(req, object : okhttp3.WebSocketListener() {
            override fun onOpen(webSocket: okhttp3.WebSocket, response: okhttp3.Response) {
                ouvert = true
                if (on && gen == g) { ws = webSocket; say("son : écoute") } else webSocket.close(1000, null)
            }
            override fun onMessage(webSocket: okhttp3.WebSocket, bytes: okio.ByteString) {
                if (!(on && gen == g)) return
                var b = bytes.toByteArray()
                reste?.let { r -> b = byteArrayOf(r) + b; reste = null }
                val even = b.size and 1.inv()
                if (even < b.size) reste = b[even]
                if (even > 0) track.write(b, 0, even)
            }
            override fun onClosing(webSocket: okhttp3.WebSocket, c: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: okhttp3.WebSocket, c: Int, reason: String) { fin.countDown() }
            override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: okhttp3.Response?) {
                code = response?.code ?: 0
                why = try { JSONObject(response?.body?.string() ?: "").optString("erreur") } catch (e: Exception) { "" }
                fin.countDown()
            }
        })
        while (!fin.await(300, java.util.concurrent.TimeUnit.MILLISECONDS))
            if (!(on && gen == g)) { w.cancel(); break }
        if (ws === w) ws = null
        if (!(on && gen == g)) return WS_FIN
        if (ouvert) { say("son : reconnexion"); return WS_ENCORE }
        if (code == 403 || code in 300..399) { say("son : " + why.ifEmpty { "HTTP $code" }); return WS_FIN }
        if (code == 409) { say("son : " + why.ifEmpty { "pas de mobile" }); return WS_ENCORE }
        return WS_NON
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun talk(g: Int) {
        if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            say("son : écoute seule (autorisez le micro)"); return
        }
        val min = AudioRecord.getMinBufferSize(8000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try { AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 8000, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 6400) * 2) } catch (e: Exception) { say("son : micro indisponible"); return }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); say("son : micro indisponible"); return }
        rec.startRecording()
        val buf = ByteArray(3200)          // 200 ms by HTTP; 40 ms frames in the WebSocket
        try {
            while (on && gen == g) {
                var got = 0
                while (got < buf.size && on && gen == g) {
                    val n = rec.read(buf, got, minOf(640, buf.size - got)); if (n <= 0) break; got += n
                    val w = ws
                    if (w != null) {                                // the WebSocket: each 40 ms as it comes
                        if (muted) java.util.Arrays.fill(buf, 0, got, 0)
                        w.send(okio.ByteString.of(*buf.copyOfRange(0, got and 1.inv())))
                        got = 0
                    }
                }
                if (got <= 0 || !(on && gen == g)) continue
                if (!viaHttp) continue                              // the WebSocket is (re)opening: not a request each 200 ms
                if (muted) java.util.Arrays.fill(buf, 0, got, 0)
                val b64 = Base64.encodeToString(buf, 0, got, Base64.NO_WRAP)
                val r = try { C54x.call(ctx, "son", JSONObject().put("pcm", b64), 4000, slot) } catch (e: Exception) { null }
                if (r != null && r.code == 409 && r.why().contains("micro")) { say("son : écoute seule (${r.why()})"); return }
            }
        } finally {
            try { rec.stop(); rec.release() } catch (e: Exception) { }
        }
    }
}
