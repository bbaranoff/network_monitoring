// Network Monitor for Android: the twin of network-monitor.py (postmarketOS).
// A phone of the bench that needs no SIM, the radio seen by Android, and the
// node itself (spectrum, services, VTY console, outbound trunk).
//
// THE NODE IS c54x.org (v0.14): spectra, frames, services, logs, VTY and the bench are read from its web
// console's API (C54x.kt, https://m.c54x.org/web/api/..., session cookie g_s2, or read-only as a visitor),
// and every page of c54x.org opens in the app (tab "c54x"). The administrator of c54x.org (api/etat:
// visiteur false) may still point the app at a LAN / WireGuard node, typed in "Compte":
//   http://<node>:8081/psd?src=bts|ms   I/Q spectrum of the bench (fft-web)
//   http://<node>:8090/api/etat         processes and VTYs (osmo-reglages)
//   http://<node>:8090/api/console      one VTY command
//   http://<node>:8090/api/trunk        outbound trunk: sip | dongle
//   http://<node>:8088/banc/...         the bench itself, with the account (pane "Banc")
//   http://<node>:8088/inscription      invitation code -> SIP account
//   sip:<node>:5060                     calls and SMS (SIP MESSAGE), Linphone SDK
// None of it is authenticated on the node side: LAN or WireGuard only.
//
// THE ENROLMENT CONTRACT:
//   POST /inscription   {"code": "...", "pseudo": "..."}
//   200  {"ok": true, "msisdn": "100150", "sip_user": "...", "sip_password": "...",
//         "sip_domain": "host", "sip_port": 5060, "sip_transport": "udp"}
//   else {"ok": false, "error": "..."}
//
//   ws://<node>:8080/                   the frames (dashboard, tshark on the node)
//
// v0.17 - TWO SIGN-INS IN ONE: signed in to c54x.org (QR code of the console, password, Google, GitHub), the app
// asks c54x.org for its telephone too (C54x.tel: POST m.c54x.org/web/api/sip with the session), which answers the
// enrolment's contract above with "sip_transport": "tls", "sip_port": 5061 and "srtp": true. The account is kept
// as an enrolled one (sip_user...), its password sealed by the Keystore, and registered at once; signing out of
// c54x.org forgets it. A 404 (no telephone on c54x.org yet) changes nothing. Never over a LAN node's account.
//
// v0.20 - ONE INTERFACE, each feature in one place (no tab, menu or chip repeating another). Five destinations:
//   Réseau     BTS, MS (spectra), Banc (state, start/stop, chain, core, the logs selector), Console VTY (Expert),
//              Cellule (the radio seen by Android, « Forcer la 2G »)
//   Trames     the live frames
//   Téléphone  Appels (dialer, journal), Messages (SMS), Intégration (permissions, native dialer « Banc », SIM
//              lending, RCS, Bluetooth line: the former quick start and Proxy tab, with ticks); no SIP account on
//              c54x.org: a note and the console's « Mon mobile »
//   Site       ONE WebView for what c54x.org has and the app does not show natively (Mon mobile, Machine,
//              Messager, Cœur, Telnet, wiki, git, FAQ, talk, cours, vidéos, à propos), chosen in one dropdown
//   Compte     c54x.org identity, sign-in / sign-out, the admin's LAN node, trunk (Expert), mode, theme, version
//
// MODES: Basique (Téléphone, Compte) / Medium (+ Réseau, Trames, Intégration) / Expert (+ VTY console, trunk).
//
// v0.25 - ONE ACCOUNT AGAIN: the split screen of 0.23-0.24 (« Deux comptes », a second c54x.org account in the other
// half of Téléphone) is gone from the app; a second account still stored is signed out and forgotten
// (Session.forgetSecond). Two accounts side by side: the web console on a computer (« Deux comptes » there).
//
// v0.22 - NO WEBVIEW: the tab Site is gone. What it still showed is native, each in its one place: « Machine et
// services » (api/infos) is the first entry of the logs of Réseau > Banc, the core network's VTY (administrator) and
// the VTY of one's own mobile (the former c54x.org/telnet, POST api/mobile-vty {cmd}) are Réseau > Console (Expert),
// the project's pages are buttons of Compte > À propos du projet, opened in the phone's browser.
//
// v0.21 - A NORMAL PHONE FIRST: Téléphone is the first tab and the start screen. On c54x.org without a SIP account it
// is the native phone + SMS of « Mon mobile » (Tel.kt: one state-coloured button to launch / relaunch / stop it,
// keypad, call / answer / hang up, the call's sound through api/son, conversations), in place of the web console's
// « Mon mobile » and « Messager » (gone from Site). The VTY console is the administrator's only (Expert), and the
// bench's Démarrer / Arrêter too: the others read the services, the logs, the frames and the spectra.
//
// v0.4: same pages as the postmarketOS app - Messages (bubbles), Radio in three
// panes (Cellule, Trames, Journal), Node one pane at a time, light theme by
// default, "Forcer la 2G" (carrier privileges, else the hidden radio-info
// screen). The app holds the line only while it is open (no background service).
package org.osmooperator.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telephony.CellIdentityNr
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellSignalStrengthNr
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.linphone.core.Account
import org.linphone.core.AudioDevice
import org.linphone.core.Call
import org.linphone.core.ChatMessage
import org.linphone.core.ChatRoom
import org.linphone.core.Core
import org.linphone.core.CoreListenerStub
import org.linphone.core.Factory
import org.linphone.core.MediaEncryption
import org.linphone.core.RegistrationState
import org.linphone.core.TransportType
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

const val VERSION = "0.25.0"

class MainActivity : Activity() {
    private lateinit var core: Core
    private lateinit var prefs: SharedPreferences
    private val ui = Handler(Looper.getMainLooper())

    private lateinit var status: TextView
    private lateinit var journal: TextView
    private lateinit var user: EditText
    private lateinit var secret: EditText
    private lateinit var number: EditText
    private lateinit var callCard: View
    private lateinit var callPeer: TextView
    private lateinit var callInfo: TextView
    private lateinit var msgTo: EditText
    private lateinit var msgText: EditText
    private lateinit var msgList: LinearLayout
    private lateinit var msgScroll: ScrollView
    private lateinit var framesStatus: TextView
    private lateinit var framesList: ListView
    private lateinit var frames: FrameAdapter
    private lateinit var netState: TextView
    private lateinit var nodeTitle: TextView
    private lateinit var themeState: TextView
    private lateinit var btnAnswer: Button
    private lateinit var btnHangup: Button
    private lateinit var node: EditText
    private lateinit var spectrum: SpectrumView
    private lateinit var services: TextView
    private lateinit var vtySel: Spinner
    private lateinit var vtyCmd: EditText
    private lateinit var vtyOut: TextView
    private lateinit var trunkState: TextView
    private lateinit var modeState: TextView
    private lateinit var account: TextView
    private lateinit var radioRat: TextView
    private lateinit var radioMetric: TextView
    private lateinit var radioCells: TextView

    private var tab = "phone"
    private lateinit var tel: C54xPhone      // Téléphone on c54x.org without SIP: the native phone + SMS (Tel.kt)
    private var gated = false               // no session yet: the door (LoginActivity) instead of this screen
    private var telPage = "calls"           // calls | msgs | integ (tab Téléphone)
    private var nodePage = 0                // index in nodePages
    private var frameSource: FrameFeed? = null
    private var framesHost = ""
    private var framesPaused = false
    private val framesPending = ArrayList<Frame>()
    private var framesNote = ""
    private var callSince = 0L
    private var speakerOn = false
    private var dark = false
    private val catButtons = HashMap<String, Button>()
    private var psdBusy = false
    private var etatAt = 0L
    private var cellsAt = 0L
    private var vty = JSONArray()
    private var online = "Hors ligne"

    // the node: c54x.org, or the LAN / WireGuard node of an administrator (C54x.lanNode, kept in `lan`)
    private var lan: String? = null
    private val host get() = lan ?: Session.NODE
    private val onC54x get() = lan == null
    private var psdAt = 0L
    private var signInAsked = false
    private var bancLogs = JSONArray()             // c54x.org: the logs api/journaux offers (pane "Banc")
    private val mode get() = prefs.getInt("mode", 1)
    private val enrolled get() = prefs.contains("sip_user")
    // the VTY console (Expert), never the phone - the phone is the tab Téléphone: the administrator gets the core
    // network and the bench's mobile; a signed-in user the VTY of HIS mobile only (the former c54x.org/telnet)
    private val consoleOn get() = mode == 2 && (C54x.admin(this) || !onC54x || Session.valid(this))
    private val nodePages get() = if (consoleOn) listOf("bts", "ms", "banc", "console", "cell") else listOf("bts", "ms", "banc", "cell")
    private val NODE_TITLES = mapOf("bts" to "Spectre BTS (descendant) : ce que la BTS émet",
        "ms" to "Spectre MS (montant) : ce que les téléphones émettent",
        "banc" to "Le banc : chaîne, cœur de réseau, journaux", "console" to "Console VTY",
        "cell" to "Cellule : la radio vue par ce téléphone")
    // the logs the pane "Banc" can show: the chain, then the core daemons
    private val BANC_LOGS = listOf("mobile", "pont", "dsp", "qemu", "osmocon", "BTS", "BSC", "MSC", "HLR")
    private var bancAt = 0L
    private var machineAt = 0L                     // Réseau > Banc, « Machine et services » (api/infos), last read
    private var machineOf: JSONObject? = null

    // ── SIP events ───────────────────────────────────────────────────────────
    private val listener = object : CoreListenerStub() {
        override fun onAccountRegistrationStateChanged(
            core: Core, account: Account, state: RegistrationState?, message: String
        ) {
            online = when (state) {
                RegistrationState.Ok -> "En ligne"
                RegistrationState.Progress -> "Connexion au nœud…"
                RegistrationState.Failed -> "Refusé par le nœud : $message"
                else -> "Hors ligne"
            }
            showStatus()
            // [2026-12-19] installed + signed in = the calls in the native Phone app, by itself: the first time the
            // account is online, the native mode turns on (permissions, the « Banc » calling account, the redirection).
            // Once only: turned off by hand (natif_refus), the app never turns it on again by itself.
            if (state == RegistrationState.Ok && !Bench.native(this@MainActivity)
                && !prefs.getBoolean("natif_refus", false) && !prefs.getBoolean("natif_auto", false)) {
                prefs.edit().putBoolean("natif_auto", true).apply()
                runOnUiThread { toutAutoriser() }       // the native mode is one of its steps
            }
        }

        override fun onCallStateChanged(core: Core, call: Call, state: Call.State?, message: String) {
            // A call dialled FROM THIS APP stays in this app, proxy or not: it is
            // not in the native Phone app, so its Hang up button must be here.
            if (Bench.appDialing && state == Call.State.OutgoingInit) Bench.appCalls.add(call)
            val own = Bench.appCalls.contains(call)
            if (state == Call.State.Released) Bench.appCalls.remove(call)
            if (Bench.nativeActive(this@MainActivity) && !own) return     // the native Phone app has the call
            val peer = call.remoteAddress.username ?: call.remoteAddress.asStringUriOnly()
            // An incoming call must be HEARD, app in the background included.
            if (state == Call.State.IncomingReceived) Bench.ring(this@MainActivity, peer) else Bench.stopRing()
            when (state) {
                Call.State.IncomingReceived -> {
                    log("Appel entrant de $peer")
                    btnAnswer.isEnabled = true
                    btnHangup.isEnabled = true
                    showCall(peer, "Appel entrant")
                    telPage = "calls"; show("phone")
                }
                Call.State.OutgoingProgress -> {
                    log("Appel vers $peer…")
                    btnHangup.isEnabled = true
                    showCall(peer, "Appel en cours…")
                }
                Call.State.OutgoingRinging -> showCall(peer, "Ça sonne…")
                Call.State.StreamsRunning -> {
                    log("En communication avec $peer")
                    btnAnswer.isEnabled = false
                    if (callSince == 0L) callSince = SystemClock.elapsedRealtime()
                    showCall(peer, "En communication")
                }
                Call.State.Error -> { log("Appel échoué : $message"); showCall(null, "") }
                Call.State.End, Call.State.Released -> {
                    if (state == Call.State.End) log("Appel terminé")
                    btnAnswer.isEnabled = false
                    btnHangup.isEnabled = core.callsNb > 0
                    if (core.callsNb == 0) showCall(null, "")
                }
                else -> {}
            }
        }

        override fun onMessageReceived(core: Core, chatRoom: ChatRoom, message: ChatMessage) {
            val from = message.fromAddress.username ?: "?"
            val body = message.utf8Text ?: ""
            if (Bench.native(this@MainActivity) && !SmsBox.isDefault(this@MainActivity)) {   // proxy on: a system notification (default SMS app: Sms.kt does it)
                Bench.notify(this@MainActivity, "SMS de $from", body)
            }
            log("SMS de $from : $body")
            bubble(from, body, false)
            if (msgTo.text.isBlank()) msgTo.setText(from)
        }
    }

    private val poll = object : Runnable {
        override fun run() {
            tick()
            ui.postDelayed(this, 300)
        }
    }

    // A DOUBLE TAP, anywhere, folds the keyboard away: it hides half of the screen (the tabs, the
    // spectrum) and Android gives no key for it on every phone. The touch still goes to the views.
    private val keyboardTap by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val v = currentFocus ?: window.decorView
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
                return false
            }
        })
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        keyboardTap.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // The theme, before anything is drawn: light by default (0), dark (1),
        // as the system (2). Changing it recreates the activity.
        prefs = getSharedPreferences("compte", MODE_PRIVATE)
        val th0 = prefs.getInt("theme", 0)
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        // The dark one wears the colours of the bench poster (style Telco).
        // (3 was a separate "Télécom" theme: now the dark one.)
        val th = if (th0 == 3) 1 else th0
        dark = th == 1 || (th == 2 && night)
        setTheme(if (dark) R.style.Telco else R.style.TelcoLight)
        super.onCreate(savedInstanceState)
        Session.forgetSecond(this)          // v0.25: no second account any more (the split screen of 0.23-0.24)
        // c54x.org, THE DEFAULT NODE: without a session (and unless « another node, without an account » was
        // chosen), its sign-in comes first. Not while a call of the bench is up: that one must show here.
        if (!Session.valid(this) && !prefs.getBoolean("sans_compte", false) && (Bench.core?.callsNb ?: 0) == 0) {
            gated = true
            startActivity(Intent(this, LoginActivity::class.java).setData(intent?.data))
            finish()
            return
        }
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setContentView(R.layout.main)
        // [2026-12-19] the FIRST opening: every authorisation, all the steps (« Tout autoriser »), forced; later
        // openings: the permissions still missing, first
        if (!prefs.getBoolean("tout_premiere", false)) {
            prefs.edit().putBoolean("tout_premiere", true).apply()
            window.decorView.post { toutAutoriser() }
        } else Perms.demander(this)
        // The background: the two wallpapers of the osmo-operator desktop, cropped
        // and veiled so the text reads - the idle desktop for the light theme,
        // the desktop of a running bench for the dark one.
        window.setBackgroundDrawable(CoverDrawable(BitmapFactory.decodeResource(resources,
            if (dark) R.drawable.fond_sombre else R.drawable.fond_clair)))

        status = findViewById(R.id.status)
        journal = findViewById(R.id.journal)
        user = findViewById(R.id.user)
        secret = findViewById(R.id.secret)
        number = findViewById(R.id.number)
        callCard = findViewById(R.id.call_card)
        callPeer = findViewById(R.id.call_peer)
        callInfo = findViewById(R.id.call_info)
        msgTo = findViewById(R.id.msg_to)
        msgText = findViewById(R.id.msg_text)
        msgList = findViewById(R.id.msg_list)
        msgScroll = findViewById(R.id.msg_scroll)
        framesStatus = findViewById(R.id.frames_status)
        framesList = findViewById(R.id.frames_list)
        netState = findViewById(R.id.net_state)
        nodeTitle = findViewById(R.id.node_title)
        themeState = findViewById(R.id.theme_state)
        frames = FrameAdapter(this, dark)
        framesList.adapter = frames
        callCard.background = GradientDrawable().apply { cornerRadius = 48f; setColor(Color.argb(46, 38, 162, 105)) }

        // A touch of modern: the top bar and the bottom tab bar get a rounded,
        // lightly tinted panel, orange like c54x.org. The wallpaper stays visible
        // around them. Dark and light each keep their own veil.
        val barColor = if (dark) Color.argb(150, 13, 28, 51) else Color.argb(170, 255, 246, 239)
        findViewById<View>(R.id.topbar).background = GradientDrawable().apply {
            cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, dp(22f).toFloat(), dp(22f).toFloat(), dp(22f).toFloat(), dp(22f).toFloat())
            setColor(barColor)
        }
        findViewById<View>(R.id.tabbar).background = GradientDrawable().apply {
            cornerRadii = floatArrayOf(dp(22f).toFloat(), dp(22f).toFloat(), dp(22f).toFloat(), dp(22f).toFloat(), 0f, 0f, 0f, 0f)
            setColor(barColor)
        }
        // c54x.org, the default node: its card in Compte (sign-in / sign-out, once)
        findViewById<View>(R.id.c54x_badge).background = GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setColor(Color.rgb(255, 122, 0)) }
        findViewById<View>(R.id.c54x_card).background = GradientDrawable().apply {
            cornerRadius = dp(20f).toFloat(); setColor(Color.argb(if (dark) 60 else 40, 255, 122, 0))
            setStroke(dp(1.5f), Color.rgb(255, 122, 0))
        }
        findViewById<Button>(R.id.btn_c54x_auth).setOnClickListener { if (Session.valid(this)) signOut() else signIn() }
        findViewById<TextView>(R.id.about).text = "Network Monitor $VERSION\n" +
            "Un téléphone du banc osmo-operator : ton mobile GSM de c54x.org en téléphone et SMS natifs (onglet Téléphone), " +
            "radio vue par Android, trames LAPDm / DTAP / S1AP, spectres, services et journaux du nœud - " +
            "c54x.org par défaut.\n\nLe projet c54x.org : un téléphone GSM émulé de bout en bout - le processeur ARM " +
            "du Calypso dans QEMU, son DSP TMS320C54x dans c54x_exe - inscrit sur un vrai réseau Osmocom, avec ses " +
            "trames, ses spectres et ses journaux ouverts à tous. GPL-3.0. Les pages du projet s'ouvrent dans le navigateur :"
        // À propos du projet: the pages of c54x.org, in the phone's browser (no WebView in the app)
        findViewById<android.widget.GridLayout>(R.id.about_links).let { g ->
            listOf("Accueil" to "https://c54x.org/", "À propos" to "https://c54x.org/about/", "Wiki" to "https://c54x.org/wiki/",
                "Git" to "https://c54x.org/git/", "FAQ" to "https://c54x.org/faq/", "Talk" to "https://c54x.org/talk/",
                "Cours" to "https://c54x.org/cours/", "Vidéos" to "https://c54x.org/videos/").forEach { (t, u) ->
                g.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply {
                    text = "$t ↗"; isAllCaps = false; setOnClickListener { openUrl(u) } },
                    android.widget.GridLayout.LayoutParams(android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f),
                        android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)).apply { width = 0 })
            }
        }
        btnAnswer = findViewById(R.id.btn_answer)
        btnHangup = findViewById(R.id.btn_hangup)
        node = findViewById(R.id.node)
        spectrum = findViewById(R.id.spectrum)
        services = findViewById(R.id.services)
        vtySel = findViewById(R.id.vty_sel)
        vtyCmd = findViewById(R.id.vty_cmd)
        vtyOut = findViewById(R.id.vty_out)
        trunkState = findViewById(R.id.trunk_state)
        modeState = findViewById(R.id.mode_state)
        account = findViewById(R.id.account)
        radioRat = findViewById(R.id.radio_rat)
        radioMetric = findViewById(R.id.radio_metric)
        radioCells = findViewById(R.id.radio_cells)

        findViewById<Button>(R.id.btn_join).setOnClickListener { enrol() }
        findViewById<Button>(R.id.btn_scan).setOnClickListener { scanQr() }
        findViewById<Button>(R.id.btn_direct).setOnClickListener { direct() }
        findViewById<Button>(R.id.btn_call).setOnClickListener { call() }
        btnAnswer.setOnClickListener { (core.currentCall ?: core.calls.firstOrNull())?.accept() }
        btnHangup.setOnClickListener { core.calls.forEach { it.terminate() } }
        findViewById<Button>(R.id.btn_mute).setOnClickListener {
            core.isMicEnabled = !core.isMicEnabled
            (it as Button).text = if (core.isMicEnabled) "Micro" else "Micro coupé"
        }
        findViewById<Button>(R.id.btn_spk).setOnClickListener { speaker(!speakerOn); (it as Button).text = if (speakerOn) "Haut-parleur ✓" else "Haut-parleur" }
        findViewById<Button>(R.id.msg_send).setOnClickListener { sendSms() }
        findViewById<Button>(R.id.tel_wipe).setOnClickListener { if (c54xTel()) tel.wipe() else wipe() }
        findViewById<Button>(R.id.btn_2g).setOnClickListener { force2g(true) }
        findViewById<Button>(R.id.btn_auto).setOnClickListener { force2g(false) }
        listOf("bts" to R.id.sub_bts, "ms" to R.id.sub_ms, "banc" to R.id.sub_banc, "console" to R.id.sub_console, "cell" to R.id.sub_cell)
            .forEach { (k, id) -> findViewById<Button>(id).setOnClickListener { nodeGo(k) } }
        listOf("calls" to R.id.sub_calls, "msgs" to R.id.sub_msgs, "integ" to R.id.sub_integ)
            .forEach { (k, id) -> findViewById<Button>(id).setOnClickListener { telPage = k; show("phone") } }
        findViewById<EditText>(R.id.proxy_dest).setText(prefs.getString("proxy_dest", "100101"))
        findViewById<Button>(R.id.btn_natif_on).setOnClickListener { prefs.edit().remove("natif_refus").apply(); natif(true) }
        findViewById<Button>(R.id.btn_redirect).setOnClickListener { askRedirection(true) }
        findViewById<Button>(R.id.btn_natif_off).setOnClickListener { prefs.edit().putBoolean("natif_refus", true).apply(); natif(false) }
        findViewById<Button>(R.id.btn_natif_comptes).setOnClickListener { openAccounts() }
        // [2026-12-19] « Tout autoriser »: every permission and special access in a row, each screen opened by the app
        findViewById<Button>(R.id.q_tout).setOnClickListener { toutAutoriser() }
        findViewById<Button>(R.id.q_installer).setOnClickListener { Installeur.installerProxy(this) { toutDire(it) } }
        // Téléphone > Intégration: the permissions first (the rest has its own buttons below, ticked when done)
        findViewById<Button>(R.id.q_perms).setOnClickListener {
            val missing = ALL_PERMS.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isEmpty()) quickNote() else requestPermissions(missing.toTypedArray(), 6)
        }
        findViewById<Button>(R.id.btn_bt_pair).setOnClickListener { btPair() }
        findViewById<Button>(R.id.btn_proxy_rcs).setOnClickListener {
            try { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            catch (e: Exception) { proxyNote("Paramètres > Notifications > Accès aux notifications : autorisez Network Monitor.") }
        }
        findViewById<Button>(R.id.btn_proxy_on).setOnClickListener { proxy(true) }
        findViewById<Button>(R.id.btn_proxy_off).setOnClickListener { proxy(false) }
        // With an account, the line is held with the app closed: a foreground
        // service keeps the process (and the SIP stack) alive, so a call rings.
        if (enrolled) startForegroundService(Intent(this, ProxyService::class.java))
        listOf(R.id.btn_theme0, R.id.btn_theme1, R.id.btn_theme2).forEachIndexed { i, id ->
            findViewById<Button>(id).setOnClickListener {
                if (prefs.getInt("theme", 0) != i) { prefs.edit().putInt("theme", i).apply(); recreate() }
            }
        }
        themeState.text = "Thème : ${listOf("Clair", "Sombre", "Comme le système").getOrElse(th) { "Clair" }}"
        // the frames: filter, pause, clear, and the families in one touch
        findViewById<EditText>(R.id.frames_filter).addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable?) { frames.query = e?.toString() ?: ""; framesNote() }
            override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
        })
        findViewById<Button>(R.id.frames_pause).setOnClickListener {
            framesPaused = !framesPaused
            (it as Button).text = if (framesPaused) "▶" else "⏸"
            if (!framesPaused) { framesPending.forEach { f -> frames.add(f) }; framesPending.clear() }
            framesNote()
        }
        findViewById<Button>(R.id.frames_clear).setOnClickListener { frames.clear(); framesPending.clear(); framesNote() }
        val cats = findViewById<LinearLayout>(R.id.frames_cats)
        for ((key, label) in CATEGORIES) {
            val b = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
                text = label; isAllCaps = false; textSize = 13f
                setOnClickListener { frames.category = key; catButtons.forEach { (k, v) -> v.alpha = if (k == key) 1f else 0.5f }; framesNote() }
                alpha = if (key == "all") 1f else 0.5f
            }
            catButtons[key] = b
            cats.addView(b)
        }
        findViewById<Button>(R.id.btn_leave).setOnClickListener { leave() }
        findViewById<Button>(R.id.btn_node).setOnClickListener { setNode(node.text.toString()) }
        findViewById<Button>(R.id.btn_vty).setOnClickListener { runVty() }
        findViewById<Button>(R.id.btn_sip).setOnClickListener { trunk("sip") }
        findViewById<Button>(R.id.btn_banc_start).setOnClickListener { bancAction("demarrer") }
        findViewById<Button>(R.id.btn_banc_stop).setOnClickListener { bancAction("arreter") }
        findViewById<Spinner>(R.id.banc_log_sel).adapter =
            ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, BANC_LOGS)
        findViewById<Button>(R.id.btn_dongle).setOnClickListener { trunk("dongle") }
        listOf(R.id.btn_mode0, R.id.btn_mode1, R.id.btn_mode2).forEachIndexed { i, id ->
            findViewById<Button>(id).setOnClickListener { prefs.edit().putInt("mode", i).apply(); applyMode() }
        }
        findViewById<Button>(R.id.tab_node).setOnClickListener { show("node") }
        findViewById<Button>(R.id.tab_frames).setOnClickListener { show("frames") }
        findViewById<Button>(R.id.tab_phone).setOnClickListener { show("phone") }
        findViewById<Button>(R.id.tab_account).setOnClickListener { show("account") }
        // [2026-12-19] APK « admin »: the tab of the benches (AdminActivity: enrolment by admin QR, interconnection,
        // each bench connected and active)
        findViewById<Button>(R.id.tab_admin).apply {
            visibility = if (BuildConfig.ADMIN) View.VISIBLE else View.GONE
            setOnClickListener { startActivity(Intent(this@MainActivity, AdminActivity::class.java)) }
        }
        spectrum.onSwipe = { dir -> nodeStep(-dir) }          // swipe left: the next pane
        tel = C54xPhone(this, findViewById(R.id.panel_c54x_tel), dark, { signIn() }, { telGo("msgs") })
        tel.start()

        // The SIP stack belongs to the process, not to this screen: with the
        // proxy on, the native Phone app drives it while the activity is gone.
        core = Bench.core ?: Factory.instance().createCore(null, null, applicationContext).also {
            // [2026-12-19] 20 ms per RTP packet, fixed: on a slow Wi-Fi the adaptive rate control went up to 80 ms
            // (652-byte A-law packets) and the voice of the phone never reached the GSM mobile (one-way audio).
            try {
                it.isAdaptiveRateControlEnabled = false
                it.uploadPtime = 20
                it.downloadPtime = 20
            } catch (e: Exception) { }
            it.start()
        }
        Bench.hook(this, core)
        core.addListener(listener)

        val wanted = arrayOf(
            Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.READ_PHONE_STATE
        ).plus(if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray())
        .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), 1)

        refreshNode()
        if (enrolled) register()
        // the first screen: a call of the bench; the phone's settings on a first run with a number; else Réseau
        tab = when {
            (Bench.core?.callsNb ?: 0) > 0 -> "phone"
            enrolled && !prefs.getBoolean("quick_done", false) -> { telPage = "integ"; prefs.edit().putBoolean("quick_done", true).apply(); "phone" }
            else -> homeTab()
        }
        applyMode()
        trunk(null)
        netNote()
        checkAdmin()
        takeInvitation()                    // a node's QR code scanned on the door: enrolment now
    }

    /** The node of the app: c54x.org, unless the user typed another one (an IP: LAN, WireGuard...).
     *  [2026-12-19] the field shows to everyone, not only to the administrator. */
    private fun refreshNode() {
        val before = host
        lan = C54x.lanNode(this)
        vis(R.id.node_label, true)
        vis(R.id.node_row, true)
        node.setText(lan ?: Session.NODE)
        if (host != before) {
            etatAt = 0; bancAt = 0; vty = JSONArray(); services.text = ""; bancLogs = JSONArray()
            if (!onC54x) findViewById<Spinner>(R.id.banc_log_sel).adapter =
                ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, BANC_LOGS)
            trunk(null)
            if (tab == "frames") ensureFrames()
        }
    }

    /** The home destination: Téléphone (the phone + SMS of « Mon mobile », or the SIP phone of a LAN node). */
    private fun homeTab() = "phone"         // v0.21: the phone and its SMS first, whatever the mode

    /** Who the session is on c54x.org (administrator or not), asked once in a while. */
    private fun checkAdmin() {
        bg({ JSONObject().put("a", C54x.refreshAdmin(this) ?: JSONObject.NULL)
                .put("tel", C54x.tel(this) ?: JSONObject.NULL) }) { d, _ ->
            refreshNode()
            if (d?.optBoolean("tel") == true) telReady()
            if (tab == "node") showNode()           // the console follows the role
        }
    }

    /** The SIP account c54x.org just gave (C54x.tel): registered at once, the stack kept alive as for an enrolment. */
    private fun telReady() {
        register()
        try { startForegroundService(Intent(this, ProxyService::class.java)) } catch (e: Exception) { }
        showStatus()
        android.widget.Toast.makeText(this, "Téléphone connecté : ${prefs.getString("msisdn", "")} " +
            "(${prefs.getString("sip_domain", "")})", android.widget.Toast.LENGTH_LONG).show()
    }

    /** Back from the door (LoginActivity), signed in: the monitor. */
    /** [2026-12-19] an invitation scanned on the door (LoginActivity: QR code of a node, or the camera): enrolment now. */
    /** [2026-12-19] the built-in WireGuard (Wan.kt): a QR code osmo://wan read by the login screen, or the tunnel
     *  already configured: brought up at start (no question once Android allowed the VPN). */
    private fun wanSay(t: String) {
        status.text = t
        android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_LONG).show()
        log(t)
    }
    private fun takeWan() {
        val l = prefs.getString("wan_lien", null)
        if (l != null) { prefs.edit().remove("wan_lien").apply(); return Wan.rejoindre(this, l) { wanSay(it) } }
        if (Wan.configure(this)) {
            if (Wan.etat != com.wireguard.android.backend.Tunnel.State.UP) Wan.monter(this) { wanSay(it) }
            return
        }
        // [2026-12-20] signed in to c54x.org: the client's tunnel, without any QR code (the benches the admin opened)
        if (Session.valid(this)) thread {
            val r = Wan.client(this)
            runOnUiThread {
                if (r != null) log(r)
                else {
                    val o = Wan.ouverts(this)
                    log("WAN : client ${Wan.adresse(this)} - " + if (o.isEmpty()) "aucun banc ouvert aux clients pour l'instant" else "bancs ouverts : $o")
                    Wan.monter(this) { wanSay(it) }
                }
            }
        }
    }

    /** [2026-12-19] the door's « Mon nœud » with an identifiant and a password: the SIP account on that node, now. */
    private fun takeDirect() {
        val u = prefs.getString("direct_user", null) ?: return
        val m = Session.open(prefs.getString("direct_mdp", "") ?: "") ?: ""
        prefs.edit().remove("direct_user").remove("direct_mdp").apply()
        val dom = prefs.getString("node", null)?.takeIf { it.isNotEmpty() } ?: host
        prefs.edit().putString("msisdn", u).putString("sip_user", u).putString("sip_password", m)
            .putString("sip_domain", dom).putInt("sip_port", 5060).putString("sip_transport", "udp").apply()
        register()
        telPage = "calls"; show("phone")
    }

    private fun takeInvitation() {
        takeWan()
        takeDirect()
        val inv = prefs.getString("invitation", null) ?: return
        prefs.edit().remove("invitation").apply()
        // [2026-12-19] an invitation serves ONCE: Android hands the same link again (task restored, app updated, the
        // camera's intent kept) - « invitation inconnue ou déjà utilisée » on each opening. A code already tried: left.
        val code = try { Uri.parse(inv).getQueryParameter("code") } catch (e: Exception) { null } ?: return
        val faites = prefs.getStringSet("invitations_faites", emptySet())!!
        if (code in faites) return
        val noeudInv = try { Uri.parse(inv).getQueryParameter("noeud") } catch (e: Exception) { null }
        if (enrolled && noeudInv != null && prefs.getString("sip_domain", "") == noeudInv) {   // already on that node
            prefs.edit().putStringSet("invitations_faites", faites + code).apply(); return
        }
        prefs.edit().putStringSet("invitations_faites", faites + code).apply()
        telPage = "calls"; show("phone")
        useInvitation(inv)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (::prefs.isInitialized) takeInvitation()
        if (intent.getBooleanExtra("moniteur", false)) { signInAsked = false; show(homeTab()); checkAdmin() }
    }

    override fun onResume() {
        super.onResume()
        if (integOn()) { natifNote(); proxyNote(); quickNote() }    // back from a settings screen
        // [2026-12-19] the line's service again, the app in front: it takes the microphone type now (Android only allows
        // it from the foreground, with RECORD_AUDIO granted) - the voice of a call on the native screen is heard
        if (enrolled) try { startForegroundService(Intent(this, ProxyService::class.java)) } catch (e: Exception) { }
        // A call placed for the native keypad while the screen was elsewhere
        // (Bench.dialInApp): it is shown here, with its Hang up button.
        try {
            val c = core.currentCall
            if (c != null && Bench.appCalls.contains(c)) {
                btnHangup.isEnabled = true
                showCall(c.remoteAddress.username ?: "", if (c.state == Call.State.StreamsRunning) "En communication" else "Appel en cours…")
                telPage = "calls"; show("phone")
            }
        } catch (e: Exception) { }
        // back from the calling-accounts screen with « Banc » enabled: the role, once
        if (!roleAsked && Bench.nativeActive(this) && !Bench.redirects(this) && !tout) askRedirection()
        ui.post(poll)
        actif = true
        if (tout) ui.postDelayed({ toutSuite() }, 400)   // back from a screen of « Tout autoriser »: the next step
    }

    override fun onPause() {
        actif = false
        ui.removeCallbacks(poll)
        super.onPause()
    }

    // ── « TOUT AUTORISER » (2026-12-19): the user only taps. Each step opens ITS screen (Android's own questions,
    // the calling accounts, the redirection, the battery, the notification access) with one line saying what to touch;
    // back in the app (onResume) the next step comes by itself. A step is tried once per run: a refusal never loops.
    // Restricted settings (an APK installed outside the Play Store, Android 13+): no app may lift them itself - the
    // app opens « App info » and says the two touches (⋮, then « Allow restricted settings »), then goes on.
    private var tout = false
    private var actif = false
    private val toutFaits = HashSet<String>()

    private fun toutAutoriser() {
        tout = true; toutFaits.clear()
        telPage = "integ"; show("phone")
        toutSuite()
    }

    private fun toutDire(t: String) {
        findViewById<TextView>(R.id.q_state).text = t
        android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_LONG).show()
    }

    /** The access of an APK installed by hand to restricted settings (AppOps, Android 13+): true = still blocked. */
    private fun restreint(): Boolean = Build.VERSION.SDK_INT >= 33 && try {
        val ao = getSystemService(android.app.AppOpsManager::class.java)
        val m = ao.unsafeCheckOpNoThrow("android:access_restricted_settings", applicationInfo.uid, packageName)
        m == android.app.AppOpsManager.MODE_ERRORED || m == android.app.AppOpsManager.MODE_IGNORED
    } catch (e: Exception) { false }

    private fun ouvrir(i: Intent, repli: Intent? = null) {
        try { startActivity(i) } catch (e: Exception) {
            try { if (repli != null) startActivity(repli) else toutSuite() } catch (e2: Exception) { toutSuite() }
        }
    }

    private fun toutSuite() {
        if (!tout || !actif) return
        fun once(k: String) = toutFaits.add(k)
        // 1. Android's own questions, all at once
        val missing = ALL_PERMS.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty() && once("perms")) {
            toutDire("1/5 · Touchez « Autoriser » à chaque question d'Android.")
            return requestPermissions(missing.toTypedArray(), 7)
        }
        // 2-3. the calls of the bench in the native Phone app (an account on a node needed)
        if (enrolled) {
            if (!Bench.native(this) && once("natif")) {
                toutDire("2/5 · Dans la liste qui s'ouvre, activez « Banc », puis revenez (flèche retour).")
                prefs.edit().remove("natif_refus").apply()
                natif(true)
                ui.postDelayed({ toutSuite() }, 700)      // nothing opened (account already on): go on
                return
            }
            if (Bench.native(this) && !Bench.accountEnabled(this) && once("comptes")) {
                toutDire("2/5 · Activez « Banc » dans la liste, puis revenez (flèche retour).")
                return openAccounts()
            }
            if (Bench.nativeActive(this) && !Bench.redirects(this) && !roleAsked && once("redir")) {
                toutDire("3/5 · Choisissez Network Monitor pour la redirection des appels.")
                return askRedirection(true)
            }
        }
        // 4. the battery: the SIP line held with the app closed, so a call rings
        val pm = getSystemService(android.os.PowerManager::class.java)
        if (pm != null && !pm.isIgnoringBatteryOptimizations(packageName) && once("batterie")) {
            toutDire("4/5 · Touchez « Autoriser » : les appels sonneront même appli fermée.")
            return ouvrir(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        // 5. the notification access (the proxy's messages), with the restricted settings in the way - APK « proxy » only
        if (BuildConfig.PROXY && !rcsAllowed()) {
            val liste = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            if (once("notif")) {
                toutDire("5/5 · Activez Network Monitor. Si Android dit « Paramètre restreint », touchez OK puis revenez.")
                return ouvrir(if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                        android.content.ComponentName(this, MessagesListener::class.java).flattenToString()) else liste, liste)
            }
            if ((restreint() || Build.VERSION.SDK_INT >= 33) && once("restreint")) {
                toutFaits.remove("notif")                  // once allowed: the notification access again
                android.app.AlertDialog.Builder(this)
                    .setTitle("Un dernier réglage")
                    .setMessage("Android bloque ce réglage pour une appli installée depuis un fichier téléchargé.\n\n" +
                        "Le plus simple : « Réinstaller par l'appli » - elle se réinstalle elle-même depuis c54x.org, " +
                        "et Android ne bloque plus rien (compte gardé). Puis retouchez « Tout autoriser ».\n\n" +
                        "Sinon, « Ouvrir » :\n  1. touchez ⋮ (en haut à droite)\n  2. « Autoriser les paramètres restreints »\n" +
                        "  3. confirmez, puis revenez : l'appli continue toute seule.")
                    .setNeutralButton("Réinstaller par l'appli") { _, _ -> tout = false; Installeur.installerProxy(this) { toutDire(it) } }
                    .setPositiveButton("Ouvrir") { _, _ ->
                        ouvrir(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    }
                    .setNegativeButton("Plus tard") { _, _ -> tout = false; quickNote() }
                    .show()
                return
            }
        }
        // 5b. APK « proxy »: the default SMS app - the bench's SMS in the phone's messages (Sms.kt)
        if (BuildConfig.PROXY && !SmsBox.isDefault(this) && once("sms")) {
            val rm = getSystemService(android.app.role.RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_SMS)) {
                toutDire("SMS : choisissez Network Monitor comme appli SMS (les SMS du banc deviennent de vrais SMS ; ceux de la SIM aussi passent par elle).")
                return try { startActivityForResult(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_SMS), 9) }
                    catch (e: Exception) { toutSuite() }
            }
        }
        // 6. APK « proxy »: the SIM lent to the bench (SMS, RCS), once the rest is granted
        if (BuildConfig.PROXY && enrolled && !onC54x && !Proxy.enabled(this) && once("proxy")) {
            toutDire("Proxy : les SMS et messages de la SIM vont au banc (numéro dans Téléphone > Intégration).")
            proxy(true)
            ui.postDelayed({ toutSuite() }, 1500)
            return
        }
        // done: what is still missing, in words
        tout = false
        quickNote()
        val reste = listOfNotNull(
            if (ALL_PERMS.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) "des autorisations" else null,
            if (enrolled && !Bench.nativeActive(this)) "le compte « Banc »" else null,
            if (BuildConfig.PROXY && !rcsAllowed()) "l'accès aux notifications" else null,
            if (BuildConfig.PROXY && !SmsBox.isDefault(this)) "l'appli SMS par défaut" else null,
            if (BuildConfig.PROXY && enrolled && !onC54x && !Proxy.enabled(this)) "le proxy de la SIM" else null)
        toutDire(if (reste.isEmpty()) "✓ Tout est autorisé." else "Reste à accorder : ${reste.joinToString(", ")} - touchez « Tout autoriser » pour reprendre.")
    }

    // [0.24.0] the app out of sight (background, screen off): c54x.org is not asked anything (C54xPhone.shown)
    override fun onStart() {
        super.onStart()
        C54xPhone.wake()
    }

    override fun onStop() {
        C54xPhone.shown = false
        super.onStop()
    }

    override fun onDestroy() {
        if (gated) { super.onDestroy(); return }
        if (::tel.isInitialized) tel.stop()
        frameSource?.stop()
        core.removeListener(listener)
        if (!enrolled) { core.stop(); Bench.core = null }       // an account: the stack outlives the screen
        super.onDestroy()
    }

    // ── Plumbing ─────────────────────────────────────────────────────────────
    private fun log(line: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        journal.text = "$t  $line\n${journal.text}"
    }

    /** The call card takes the place of the number field: who, and where it stands. */
    private fun showCall(peer: String?, info: String) {
        val busy = peer != null
        callCard.visibility = if (busy) View.VISIBLE else View.GONE
        number.visibility = if (busy) View.GONE else View.VISIBLE
        findViewById<View>(R.id.btn_call).visibility = if (busy) View.GONE else View.VISIBLE
        if (busy) { callPeer.text = peer; callInfo.text = info } else {
            callSince = 0L
            core.isMicEnabled = true                      // the microphone back, the speaker off
            speakerOn = false
            findViewById<Button>(R.id.btn_mute).text = "Micro"
            findViewById<Button>(R.id.btn_spk).text = "Haut-parleur"
        }
    }

    /** The loudspeaker or the earpiece, for the call in progress. */
    private fun speaker(on: Boolean) {
        val want = if (on) AudioDevice.Type.Speaker else AudioDevice.Type.Earpiece
        val dev = core.audioDevices.firstOrNull { it.type == want && it.hasCapability(AudioDevice.Capabilities.CapabilityPlay) }
        if (dev != null) { core.currentCall?.outputAudioDevice = dev; speakerOn = on }
    }

    /** Calls and conversations, erased: bubbles, journals, the typed number. */
    private fun wipe() {
        msgList.removeAllViews()
        msgTo.setText(""); msgText.setText("")
        journal.text = ""
        if (core.callsNb == 0) number.setText("")
        status.text = "Appels et conversations effacés"
        ui.postDelayed({ showStatus() }, 1500)
    }

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    private fun bubble(peer: String, text: String, out: Boolean) {
        val t = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date())
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = if (out) Gravity.END else Gravity.START }
        val body = TextView(this).apply {
            this.text = text; textSize = 16f; setTextIsSelectable(true)
            setPadding(dp(14f), dp(9f), dp(14f), dp(9f)); maxWidth = dp(280f)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(18f).toFloat()
                setColor(if (out) Color.rgb(38, 162, 105) else if (dark) Color.rgb(40, 100, 170) else Color.rgb(53, 132, 228))
            }
        }
        val cap = TextView(this).apply { this.text = "${if (out) "à" else "de"} $peer · $t"; textSize = 11f; alpha = 0.6f }
        val wrap = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
        box.addView(body, wrap()); box.addView(cap, wrap())
        msgList.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) })
        msgScroll.post { msgScroll.fullScroll(View.FOCUS_DOWN) }
    }

    /** Outside c54x.org: the phone's browser (or the app that handles the link). */
    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, "Impossible d'ouvrir $url", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun signIn() { startActivity(Intent(this, LoginActivity::class.java)) }

    private fun signOut() {
        val v = Session.value(this)
        thread { Session.signOutRemote(v) }
        Session.clear(this)
        C54x.setAdmin(this, false)
        if (Wan.estClient(this)) Wan.oublier(this)  // [2026-12-20] the client's tunnel goes with the account
        if (::tel.isInitialized) tel.forget()
        if (C54x.telForget(this)) {                 // its telephone goes with it
            core.calls.forEach { it.terminate() }
            core.clearAccounts(); core.clearAllAuthInfo()
            online = "Hors ligne"; showStatus()
        }
        refreshNode()
        prefs.edit().putBoolean("sans_compte", false).apply()
        android.widget.Toast.makeText(this, "Déconnecté de c54x.org", android.widget.Toast.LENGTH_SHORT).show()
        c54xNote()
        signIn()
    }

    private fun c54xNote() {
        val on = Session.valid(this)
        findViewById<TextView>(R.id.c54x_state).text = (if (on) "Connecté : ${Session.email(this)}" +
            (if (C54x.admin(this)) " (administrateur)" else "") + "\n" +
            "Session valable jusqu'à ${SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(Session.expires(this)))}"
            else "Visiteur, en lecture seule (spectres, trames, journaux). Google, GitHub ou ton e-mail pour piloter ton mobile.") +
            "\nNœud de l'appli : $host"
        findViewById<Button>(R.id.btn_c54x_auth).text = if (on) "Se déconnecter" else "Se connecter (QR code, Google, GitHub, e-mail)"
    }

    private fun showStatus() {
        status.text = if (enrolled) "${prefs.getString("msisdn", "")} · $online" else "Network Monitor"
        account.text = if (enrolled) "Numéro : ${prefs.getString("msisdn", "")}\n" +
            "Compte SIP : ${prefs.getString("sip_user", "")}@${prefs.getString("sip_domain", "")}:${prefs.getInt("sip_port", 5060)}\n" +
            "État : $online" else "Pas de compte sur un nœud."
    }

    private fun http(url: String, body: JSONObject? = null, timeout: Int = 4000): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeout
        c.readTimeout = timeout
        if (body != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val stream = if (c.responseCode in 200..299) c.inputStream else c.errorStream
        return JSONObject(stream?.bufferedReader()?.readText() ?: "{}")
    }

    /** Network off the main thread; the result comes back on it. */
    private fun bg(work: () -> JSONObject, done: (JSONObject?, String?) -> Unit) {
        thread {
            val r: Pair<JSONObject?, String?> = try {
                Pair(work(), null)
            } catch (e: Exception) {
                Pair(null, e.message ?: e.javaClass.simpleName)
            }
            runOnUiThread { if (!isDestroyed) done(r.first, r.second) }
        }
    }

    private fun why(d: JSONObject?, err: String?): String =
        d?.optString("err")?.takeIf { it.isNotEmpty() } ?: d?.optString("error")?.takeIf { it.isNotEmpty() }
            ?: err ?: "le nœud ne répond pas"

    // ── Tabs and modes ───────────────────────────────────────────────────────
    private fun vis(id: Int, on: Boolean) { findViewById<View>(id).visibility = if (on) View.VISIBLE else View.GONE }

    private fun integOn() = tab == "phone" && telPage == "integ" && enrolled

    /** Téléphone on c54x.org without a SIP account: the native phone + SMS of « Mon mobile » (Tel.kt). */
    private fun c54xTel() = !enrolled && onC54x

    /** Téléphone, on one of its pages (calls | msgs): from Tel.kt (an incoming call, « SMS » of the keypad). */
    fun telGo(page: String) { telPage = page; show("phone") }

    /** The unread SMS of « Mon mobile », on the Messages button. */
    fun telBadge(n: Int) { findViewById<Button>(R.id.sub_msgs).text = if (n > 0) "Messages ($n)" else "Messages" }

    private fun show(name: String) {
        tab = name
        val phone = name == "phone"
        val ctel = phone && c54xTel()
        if (phone && !enrolled && !ctel) telPage = "calls"
        if (phone && telPage == "integ" && (mode == 0 || !enrolled)) telPage = "calls"
        val msgs = phone && enrolled && telPage == "msgs"
        vis(R.id.scroll, name != "frames" && !msgs && !ctel)
        vis(R.id.panel_c54x_tel, ctel)
        if (::tel.isInitialized) { if (ctel) tel.show(telPage) else tel.visible = false }
        vis(R.id.panel_frames, name == "frames")
        vis(R.id.panel_messages, msgs)
        vis(R.id.panel_join, phone && !enrolled && !onC54x)
        vis(R.id.panel_phone, phone && enrolled && telPage == "calls")
        vis(R.id.panel_proxy, integOn())
        if (integOn()) { proxyNote(); natifNote(); btNote(); quickNote() }
        vis(R.id.panel_node, name == "node")
        vis(R.id.panel_account, name == "account")
        if (name == "account") c54xNote()
        vis(R.id.nav_node, name == "node")
        vis(R.id.nav_tel, phone && (enrolled || ctel))
        vis(R.id.sub_integ, mode >= 1 && enrolled)
        listOf("calls" to R.id.sub_calls, "msgs" to R.id.sub_msgs, "integ" to R.id.sub_integ).forEach { (k, id) ->
            findViewById<View>(id).alpha = if (k == telPage) 1f else 0.5f
        }
        // the bottom bar: the destination shown, in orange
        listOf("node" to R.id.tab_node, "frames" to R.id.tab_frames, "phone" to R.id.tab_phone,
            "account" to R.id.tab_account).forEach { (k, id) ->
            val b = findViewById<Button>(id)
            b.setTypeface(null, if (k == name) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            if (k == name) b.setTextColor(Color.rgb(255, 122, 0)) else b.setTextColor(themeText)
        }
        showStatus()
        etatAt = 0
        cellsAt = 0
        if (name == "node") showNode()
        if (name == "frames") ensureFrames()
    }

    private val themeText by lazy { findViewById<Button>(R.id.tab_account).textColors }

    /** Réseau, one pane at a time: BTS, MS, Banc, Console (Expert), Cellule. */
    private fun showNode() {
        val pages = nodePages
        nodePage = nodePage.coerceIn(0, pages.size - 1)
        val p = pages[nodePage]
        vis(R.id.spectrum, p == "bts" || p == "ms")
        vis(R.id.panel_banc, p == "banc")
        vis(R.id.services, p == "banc" && !onC54x)
        vis(R.id.panel_console, p == "console")
        vis(R.id.panel_radio, p == "cell")
        vis(R.id.sub_console, consoleOn)
        listOf("bts" to R.id.sub_bts, "ms" to R.id.sub_ms, "banc" to R.id.sub_banc, "console" to R.id.sub_console, "cell" to R.id.sub_cell)
            .forEach { (k, id) -> findViewById<View>(id).alpha = if (k == p) 1f else 0.5f }
        bancAt = 0
        nodeTitle.text = NODE_TITLES[p]
        if ((p == "bts" || p == "ms") && onC54x) spectrum.fail("c54x.org : lecture du spectre…")
        psdAt = 0
        etatAt = 0
        cellsAt = 0
    }

    private fun nodeGo(page: String) {
        nodePage = nodePages.indexOf(page).coerceAtLeast(0)
        showNode()
    }

    private fun nodeStep(d: Int) {
        nodePage = (nodePage + d).coerceIn(0, nodePages.size - 1)
        showNode()
    }

    /** The frames follow the node: one source, restarted when the address changes. c54x.org: the
     *  console's event stream (api/evenements); a LAN node: its dashboard's WebSocket (port 8080). */
    private fun ensureFrames() {
        val h = host
        if (h == framesHost && frameSource != null) return
        frameSource?.stop(); frameSource = null; framesHost = h
        val onFrame = { f: Frame ->
            if (framesPaused) { framesPending.add(f); if (framesPending.size > 2000) framesPending.removeAt(0) } else frames.add(f)
            if (framesNote.endsWith("capture demandée")) framesNote = framesNote.removeSuffix("demandée") + "active"
            framesNote()
        }
        val onStatus = { t: String, _: Boolean -> framesNote = t; framesNote() }
        frameSource = if (onC54x) SseFrameSource(C54x.API + "evenements", { C54x.cookie(this) }, onFrame, onStatus)
            else FrameSource("ws://$h:8080/", onFrame, onStatus)
    }

    private fun framesNote() {
        framesStatus.text = "$framesNote · ${frames.count} / ${frames.total()} trame(s)" +
            if (framesPaused) " · en pause (${framesPending.size})" else ""
    }

    private fun applyMode() {
        val m = mode
        modeState.text = "Mode : ${listOf("Basique", "Medium", "Expert")[m]}"
        vis(R.id.tab_node, m >= 1)
        vis(R.id.tab_frames, m >= 1)
        vis(R.id.panel_trunk, m == 2)
        if (m == 0 && (tab == "node" || tab == "frames")) show("phone") else show(tab)
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        if (::tel.isInitialized) tel.tick()
        if (callSince != 0L && callCard.visibility == View.VISIBLE) {
            val sec = (now - callSince) / 1000
            callInfo.text = "En communication · %02d:%02d".format(sec / 60, sec % 60)
        }
        if (tab != "node") return
        val h = host
        val page = nodePages[nodePage.coerceIn(0, nodePages.size - 1)]
        if (page == "cell") {
            if (now - cellsAt > 2000) { cellsAt = now; refreshCells() }
            return
        }
        if (onC54x) return tickC54x(page, now)
        if ((page == "bts" || page == "ms") && !psdBusy) {
            psdBusy = true
            bg({ http("http://$h:8081/psd?src=$page", null, 3000) }) { d, err ->
                psdBusy = false
                val p = d?.optJSONArray("psd")
                if (d == null || p == null || p.length() == 0) {
                    spectrum.fail(if (d == null) "nœud injoignable ($err)" else why(d, err))
                } else {
                    val f = d.optJSONArray("freqs")
                    spectrum.push(
                        DoubleArray(p.length()) { p.optDouble(it, -120.0) },
                        f?.optDouble(0, -541.0) ?: -541.0,
                        f?.optDouble(f.length() - 1, 541.0) ?: 541.0,
                        "${d.optString("label")} · ARFCN ${d.opt("arfcn") ?: "?"}"
                    )
                }
            }
        }
        if (page == "banc" && now - bancAt > 4000) {
            bancAt = now
            banc()
        }
        if ((page == "banc" || page == "console") && now - etatAt > 5000) {
            etatAt = now
            bg({ http("http://$h:8090/api/etat") }) { d, err -> showEtat(d, err) }
        }
    }

    // ── c54x.org as the node (C54x.kt): the same panes, from the web console's API ──
    private fun tickC54x(page: String, now: Long) {
        if ((page == "bts" || page == "ms") && !psdBusy && now - psdAt > 1000) {
            psdBusy = true; psdAt = now
            val src = if (page == "bts") "dl" else "ul"
            bgReply({ C54x.call(this, "spectres", null, 6000) }) { r, err ->
                psdBusy = false
                if (tab != "node" || nodePages.getOrNull(nodePage) != page) return@bgReply
                val d = r?.json?.optJSONObject("psd")?.optJSONObject(src)
                val p = d?.optJSONArray("psd")
                when {
                    r == null -> spectrum.fail("c54x.org injoignable ($err)")
                    r.signIn -> { spectrum.fail("c54x.org demande la connexion pour lire les spectres."); askSignIn() }
                    !r.ok -> spectrum.fail(r.why())
                    d == null -> spectrum.fail(r.json?.optString("erreur")?.takeIf { it.isNotEmpty() } ?: "réponse illisible de c54x.org")
                    p == null || p.length() == 0 -> spectrum.fail("${d.optString("label")} : ${d.optString("error").ifEmpty { "pas de spectre" }}")
                    else -> {
                        val f = d.optJSONArray("freqs")
                        spectrum.push(
                            DoubleArray(p.length()) { p.optDouble(it, -120.0) },
                            f?.optDouble(0, -500.0) ?: -500.0,
                            f?.optDouble(f.length() - 1, 500.0) ?: 500.0,
                            "${if (src == "dl") "BTS" else "MS"} · ARFCN ${d.opt("arfcn") ?: "?"} · %.1f MHz".format(Locale.ROOT, d.optDouble("mhz", 0.0))
                        )
                    }
                }
            }
        }
        if (page == "console" && now - etatAt > 5000) {
            etatAt = now
            bgReply({ C54x.call(this, "etat") }) { r, err -> showEtatC54x(r, err) }
        }
        if (page == "banc" && now - bancAt > 5000) {
            bancAt = now
            bancC54x()
        }
    }

    /** The sign-in, once per screen, when c54x.org asks for it. */
    private fun askSignIn() {
        if (signInAsked || Session.valid(this)) return
        signInAsked = true
        signIn()
    }

    /** A call to c54x.org off the main thread; the reply (or why there is none) on it. */
    private fun bgReply(work: () -> C54x.Reply, done: (C54x.Reply?, String?) -> Unit) {
        thread {
            val r: Pair<C54x.Reply?, String?> = try { Pair(work(), null) } catch (e: Exception) { Pair(null, e.message ?: e.javaClass.simpleName) }
            runOnUiThread { if (!isDestroyed) done(r.first, r.second) }
        }
    }

    private fun showEtatC54x(r: C54x.Reply?, err: String?) {
        val d = r?.json
        if (r == null || !r.ok || d == null) {
            findViewById<TextView>(R.id.vty_hint).text = "c54x.org : ${r?.why() ?: "injoignable ($err)"}"
            findViewById<View>(R.id.btn_vty).isEnabled = false
            return
        }
        // the chain and the core are shown once, in Réseau > Banc; here only what the console needs
        val co = if (C54x.admin(this)) d.optJSONArray("coeur") ?: JSONArray() else JSONArray()
        findViewById<TextView>(R.id.vty_hint).text = if (C54x.admin(this)) "" else
            "Le VTY de ton mobile (comme un telnet) : ses commandes, pas celles du cœur de réseau (réservé à l'administrateur)."
        findViewById<View>(R.id.btn_vty).isEnabled = true
        // the VTYs of the core network, as the console's own terminal lists them
        val v = JSONArray()
        for (i in 0 until co.length()) {
            val c = co.getJSONObject(i)
            if (c.optInt("vty") > 0) v.put(JSONObject().put("nom", c.optString("nom")).put("hote", Session.NODE).put("port", c.optInt("vty")))
        }
        if (!C54x.admin(this)) v.put(JSONObject().put("nom", "Mon mobile").put("mobile", true).put("port", 0))   // POST api/mobile-vty
        else if (d.optInt("mobile_vty") > 0) v.put(JSONObject().put("nom", "mobile").put("hote", Session.NODE).put("port", d.optInt("mobile_vty")))
        if (v.toString() != vty.toString()) {
            vty = v
            vtySel.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
                (0 until v.length()).map { val o = v.getJSONObject(it); if (o.optBoolean("mobile")) o.optString("nom") else "${o.optString("nom")}  (VTY ${o.optInt("port")})" })
        }
    }

    /** The pane "Banc" on c54x.org: the chain, the core, the last command, and one of the console's logs. */
    private fun bancC54x() {
        val st = findViewById<TextView>(R.id.banc_state)
        bgReply({ C54x.call(this, "etat") }) { r, err ->
            val d = r?.json
            if (r == null || !r.ok || d == null) { st.text = "c54x.org : ${r?.why() ?: "injoignable ($err)"}"; return@bgReply }
            val b = d.optJSONObject("banc") ?: JSONObject()
            val en = b.optBoolean("en_cours")
            val et = d.optJSONArray("etapes") ?: JSONArray()
            val vivants = (0 until et.length()).count { val p = et.getJSONObject(it).opt("pid"); p != null && p != JSONObject.NULL }
            st.text = "Le banc (c54x.org) : " + (if (en) "commande en cours (${b.optString("quoi")})"
                else if (vivants > 0) "en marche ($vivants/${et.length()} étapes)" else "arrêté") +
                (if (C54x.admin(this)) "" else "\nDémarrer / arrêter : l'administrateur seulement.")
            val admin = C54x.admin(this)
            findViewById<View>(R.id.btn_banc_start).isEnabled = admin && !en
            findViewById<View>(R.id.btn_banc_stop).isEnabled = admin && !en
            vis(R.id.btn_banc_start, admin); vis(R.id.btn_banc_stop, admin)       // the others: read only
            val sb = StringBuilder("Chaîne\n")
            for (i in 0 until et.length()) {
                val e = et.getJSONObject(i); val p = e.opt("pid")
                sb.append("${if (p != null && p != JSONObject.NULL) "●" else "○"} ${e.optString("nom")}\n")
            }
            sb.append("\nCœur de réseau\n")
            val co = d.optJSONArray("coeur") ?: JSONArray()
            for (i in 0 until co.length()) {
                val c = co.getJSONObject(i)
                sb.append("${if (c.optBoolean("vivant")) "●" else "○"} %-5s %s\n".format(c.optString("nom"), c.optString("proc")))
            }
            val out = b.optString("sortie").trim().lines().takeLast(12).joinToString("\n")
            if (out.isNotEmpty()) sb.append("\nDernière commande du banc\n").append(out)
            findViewById<TextView>(R.id.banc_text).text = sb.toString()
        }
        val sel = findViewById<Spinner>(R.id.banc_log_sel)
        if (bancLogs.length() == 0) {
            bgReply({ C54x.call(this, "journaux") }) { r, _ ->
                val a = r?.array ?: return@bgReply
                // first: the machine and its services (api/infos, the console's « Machine et services »)
                bancLogs = JSONArray().put(JSONObject().put("machine", true).put("nom", "Machine et services").put("groupe", "c54x.org"))
                for (k in 0 until a.length()) bancLogs.put(a.get(k))
                val l = bancLogs
                sel.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
                    (0 until l.length()).map { val o = l.getJSONObject(it); "${o.optString("nom")}  · ${o.optString("groupe")}" })
                bancAt = 0
            }
            return
        }
        val o = bancLogs.optJSONObject(sel.selectedItemPosition.coerceIn(0, bancLogs.length() - 1)) ?: return
        val machine = o.optBoolean("machine")
        val now = SystemClock.elapsedRealtime()
        if (machine && o === machineOf && now - machineAt < 30000) return      // the machine: every 30 s is enough
        if (machine) { machineAt = now; machineOf = o }
        bgReply({ C54x.call(this, if (machine) "infos" else "journal?i=" + Uri.encode(o.opt("i").toString()), null, 10000) }) { r, _ ->
            val d = r?.json ?: return@bgReply
            val txt = d.optString("texte").ifEmpty { d.optString("erreur").ifEmpty { o.optString("absent").ifEmpty { "(journal vide)" } } }
                .replace(Regex("\u001b\\[[0-9;?]*[A-Za-z]"), "").trim().lines().takeLast(if (machine) 400 else 80).joinToString("\n")
            val v = findViewById<TextView>(R.id.banc_log)
            if (v.text.toString() != txt) v.text = txt
        }
    }

    // ── The node ─────────────────────────────────────────────────────────────
    /** The user's choice: a node by its IP or name (LAN, WireGuard...), or c54x.org (empty, or « c54x.org »). */
    private fun setNode(typed: String) {
        var h = typed.trim().replace(Regex("^[a-z]+://"), "").substringBefore('/').substringBefore(':')
        if (h.isEmpty() || h == Session.NODE || h.endsWith("." + Session.NODE)) h = Session.NODE
        prefs.edit().putString("node", h).apply()
        bancLogs = JSONArray()
        refreshNode()
        etatAt = 0
        services.text = ""
        trunk(null)
        if (tab == "frames") ensureFrames()
        if (tab == "node") showNode()
    }

    private fun showEtat(d: JSONObject?, err: String?) {
        val procs = d?.optJSONArray("procs")
        if (procs == null) {
            services.text = "Le service de réglages du nœud (osmo-reglages, port 8090) ne répond pas.\n" +
                "Les services et la console VTY passent par lui."
            findViewById<View>(R.id.btn_vty).isEnabled = false
            return
        }
        val sb = StringBuilder("Services du nœud (${procs.length()})\n\n")
        for (i in 0 until procs.length()) {
            val p = procs.getJSONObject(i)
            val name = p.optString("cmd").substringBefore(' ').substringAfterLast('/')
            sb.append("● %-16s %5s %%  %4d Mo  %d min\n".format(name, p.optString("cpu"), p.optInt("rss"), p.optInt("age") / 60))
        }
        services.text = sb.toString()
        findViewById<View>(R.id.btn_vty).isEnabled = true
        val v = d.optJSONArray("vty") ?: JSONArray()
        if (v.toString() != vty.toString()) {
            vty = v
            val names = (0 until v.length()).map {
                val o = v.getJSONObject(it)
                "${o.optString("invite", o.optString("nom"))}  (${o.optString("hote")}:${o.optInt("port")})"
            }
            vtySel.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        }
    }

    private fun runVty() {
        val cmd = vtyCmd.text.toString().trim()
        val i = vtySel.selectedItemPosition
        if (cmd.isEmpty() || i < 0 || i >= vty.length()) {
            vtyOut.text = "Il faut un démon VTY (liste au-dessus) et une commande.\n${vtyOut.text}"
            return
        }
        val o = vty.getJSONObject(i)
        if (onC54x) {                           // c54x.org: POST api/vty {port, cmd} (« show … » for a non-administrator)
            vtyCmd.setText("")
            val mine = o.optBoolean("mobile")       // HIS mobile: api/mobile-vty {cmd}; the core: api/vty {port, cmd}
            val body = if (mine) JSONObject().put("cmd", cmd) else JSONObject().put("port", o.optInt("port")).put("cmd", cmd)
            bgReply({ C54x.call(this, if (mine) "mobile-vty" else "vty", body, 15000) }) { r, err ->
                val d = r?.json
                val out = d?.optString("texte")?.takeIf { it.isNotEmpty() }?.let { "> $cmd\n$it" }
                    ?: "> $cmd\n${r?.why() ?: "c54x.org injoignable ($err)"}"
                if (r?.signIn == true) askSignIn()
                vtyOut.text = "$out\n\n${vtyOut.text}"
            }
            return
        }
        val body = JSONObject().put("hote", o.optString("hote")).put("port", o.optInt("port"))
            .put("lignes", JSONArray().put(cmd))
        val h = host
        vtyCmd.setText("")
        bg({ http("http://$h:8090/api/console", body, 10000) }) { d, err ->
            val out = d?.optString("sortie")?.takeIf { it.isNotEmpty() } ?: "> $cmd\n${why(d, err)}"
            vtyOut.text = "$out\n\n${vtyOut.text}"
        }
    }

    /** The outbound trunk of the node: read (null) or chosen - "sip" (the SIP
     *  trunk, written in osmo-gtk's tab "Trunk SIP") or "dongle". A node from
     *  before the rename still calls the SIP trunk by an operator's name: asked
     *  again with that name when it refuses, and read back as "sip". */
    private fun trunk(choice: String?) {
        if (onC54x) {
            trunkState.text = "Sortie vers l'extérieur : celle de c54x.org (pas de réglage depuis l'appli)"
            return
        }
        val h = host
        val old = "zadarma"
        bg({
            var d = http("http://$h:8090/api/trunk", if (choice == null) null else JSONObject().put("trunk", choice))
            if (choice == "sip" && d.optString("trunk").isEmpty())
                d = http("http://$h:8090/api/trunk", JSONObject().put("trunk", old))
            d
        }) { d, _ ->
            val t = d?.optString("trunk")?.takeIf { it.isNotEmpty() }?.let { if (it == old) "sip" else it }
            trunkState.text = "Sortie vers l'extérieur : ${when (t) { "sip" -> "trunk SIP"; null -> "indisponible, le service de réglages du nœud ne répond pas"; else -> t }}"
        }
    }

    // ── The bench itself (pane "Banc") ───────────────────────────────────────
    // A good part of what osmo-gtk shows on the node, read over the network with
    // this phone's account: the chain (DSP, QEMU, osmocon, mobile, bridge), the
    // bench service and its two buttons, the core daemons, the HLR subscribers,
    // the end of a log. Node side: osmo-inscription, GET /banc/etat,
    // GET /banc/journal, POST /banc/action (port 8088) - the phone must be
    // associated (user + mdp = its SIP account, as for the proxy).
    private fun banc() {
        val st = findViewById<TextView>(R.id.banc_state)
        if (!enrolled) {
            st.text = "Associez d'abord ce téléphone au nœud (onglet Téléphone : invitation ou QR code)."
            findViewById<TextView>(R.id.banc_text).text = ""
            return
        }
        val h = host
        val q = Proxy.query(this)
        bg({ http("http://$h:8088/banc/etat?$q", null, 8000) }) { d, err -> showBanc(d, err) }
        val demon = BANC_LOGS[findViewById<Spinner>(R.id.banc_log_sel).selectedItemPosition.coerceIn(0, BANC_LOGS.size - 1)]
        bg({ http("http://$h:8088/banc/journal?$q&demon=$demon&n=80", null, 8000) }) { d, _ ->
            val l = d?.optJSONArray("lignes")
            if (d != null && d.optBoolean("ok") && l != null) {
                val txt = (0 until l.length()).joinToString("\n") { l.optString(it) }.ifEmpty { "(journal vide)" }
                val v = findViewById<TextView>(R.id.banc_log)
                if (v.text.toString() != txt) v.text = txt
            }
        }
    }

    private fun showBanc(d: JSONObject?, err: String?) {
        val st = findViewById<TextView>(R.id.banc_state)
        if (d == null || !d.optBoolean("ok")) {
            st.text = "Le nœud ne répond pas (osmo-inscription, port 8088) : ${why(d, err)}"
            return
        }
        val etat = d.optString("banc")
        st.text = "Le banc (${d.optString("noeud")}) : " + when (etat) {
            "active" -> "en marche"; "inactive" -> "arrêté"; "activating" -> "démarre…"
            "deactivating" -> "s'arrête…"; "failed" -> "en échec"; else -> etat.ifEmpty { "?" }
        }
        findViewById<View>(R.id.btn_banc_start).isEnabled = etat != "active"
        findViewById<View>(R.id.btn_banc_stop).isEnabled = etat == "active" || etat == "activating" || etat == "failed"
        val sb = StringBuilder("Chaîne\n")
        val ch = d.optJSONObject("chaine")
        listOf("dsp" to "DSP C54x (ROM TI)", "qemu" to "ARM Calypso (QEMU)", "osmocon" to "osmocon (L1CTL)",
               "mobile" to "mobile (couche 2/3)", "pont" to "pont radio (BTS ↔ DSP)").forEach { (k, t) ->
            sb.append("${if (ch?.optBoolean(k) == true) "●" else "○"} $t\n")
        }
        sb.append("\nCœur de réseau\n")
        val co = d.optJSONArray("coeur") ?: JSONArray()
        for (i in 0 until co.length()) {
            val c = co.getJSONObject(i)
            sb.append("${if (c.optBoolean("actif")) "●" else "○"} %-5s %s\n".format(c.optString("nom"), c.optString("processus")))
        }
        val ab = d.optJSONArray("abonnes") ?: JSONArray()
        sb.append("\nAbonnés du HLR (${ab.length()})\n")
        for (i in 0 until minOf(ab.length(), 40)) {
            val a = ab.getJSONObject(i)
            sb.append("%-10s IMSI %s\n".format(a.optString("msisdn").ifEmpty { "—" }, a.optString("imsi")))
        }
        findViewById<TextView>(R.id.banc_text).text = sb.toString()
    }

    private fun bancAction(action: String) {
        val st = findViewById<TextView>(R.id.banc_state)
        if (onC54x) {                           // c54x.org: POST api/banc {action}, the administrator only
            if (action == "arreter") {
                android.app.AlertDialog.Builder(this).setMessage("Arrêter le banc de c54x.org (osmo-all stop) ?")
                    .setPositiveButton("Arrêter") { _, _ -> bancC54xAction(action) }.setNegativeButton("Annuler", null).show()
            } else bancC54xAction(action)
            return
        }
        if (!enrolled) return
        val h = host
        st.text = "Le banc : …"
        bg({ http("http://$h:8088/banc/action", Proxy.who(this).put("action", action), 10000) }) { d, err ->
            if (d == null || !d.optBoolean("ok")) st.text = "Refusé : ${why(d, err)}"
            bancAt = 0
        }
    }

    private fun bancC54xAction(action: String) {
        val st = findViewById<TextView>(R.id.banc_state)
        st.text = "Le banc : …"
        bgReply({ C54x.call(this, "banc", JSONObject().put("action", action), 15000) }) { r, err ->
            val e = r?.json?.optString("erreur")?.takeIf { it.isNotEmpty() && it != "null" }
            if (r == null || !r.ok || e != null) st.text = "Refusé : ${e ?: r?.why() ?: err}"
            bancAt = 0
        }
    }

    // ── The radio seen by Android ────────────────────────────────────────────
    private fun v(x: Int) = if (x == Int.MAX_VALUE) "—" else x.toString()

    @SuppressLint("MissingPermission")
    private fun refreshCells() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            radioCells.text = "Android ne donne les cellules qu'avec l'autorisation de localisation."
            return
        }
        val tm = getSystemService(TELEPHONY_SERVICE) as TelephonyManager
        val cells = try {
            tm.allCellInfo ?: emptyList()
        } catch (e: SecurityException) {
            emptyList()
        }
        var head = "—"
        var metric = ""
        val sb = StringBuilder()
        for (c in cells) {
            val reg = c.isRegistered
            val line = when (c) {
                is CellInfoLte -> {
                    val i = c.cellIdentity
                    val s = c.cellSignalStrength
                    if (reg) { head = "4G LTE  ${tm.networkOperatorName}"; metric = "${v(s.rsrp)} dBm" }
                    "LTE   PLMN ${i.mccString ?: "?"}-${i.mncString ?: "?"}  TAC ${v(i.tac)}  CI ${v(i.ci)}\n" +
                        "      PCI ${v(i.pci)}  EARFCN ${v(i.earfcn)}\n" +
                        "      RSRP ${v(s.rsrp)}  RSRQ ${v(s.rsrq)}  SNR ${v(s.rssnr)}  RSSI ${v(s.rssi)}"
                }
                is CellInfoNr -> {
                    val i = c.cellIdentity as CellIdentityNr
                    val s = c.cellSignalStrength as CellSignalStrengthNr
                    if (reg) { head = "5G NR  ${tm.networkOperatorName}"; metric = "${v(s.ssRsrp)} dBm" }
                    "NR    PLMN ${i.mccString ?: "?"}-${i.mncString ?: "?"}  TAC ${v(i.tac)}  NCI ${i.nci}\n" +
                        "      PCI ${v(i.pci)}  NR-ARFCN ${v(i.nrarfcn)}\n" +
                        "      SS-RSRP ${v(s.ssRsrp)}  SS-RSRQ ${v(s.ssRsrq)}  SS-SINR ${v(s.ssSinr)}"
                }
                is CellInfoWcdma -> {
                    val i = c.cellIdentity
                    val s = c.cellSignalStrength
                    if (reg) { head = "3G UMTS  ${tm.networkOperatorName}"; metric = "${v(s.dbm)} dBm" }
                    "UMTS  PLMN ${i.mccString ?: "?"}-${i.mncString ?: "?"}  LAC ${v(i.lac)}  CID ${v(i.cid)}\n" +
                        "      PSC ${v(i.psc)}  UARFCN ${v(i.uarfcn)}  RSCP ${v(s.dbm)}"
                }
                is CellInfoGsm -> {
                    val i = c.cellIdentity
                    val s = c.cellSignalStrength
                    if (reg) { head = "2G GSM  ${tm.networkOperatorName}"; metric = "${v(s.dbm)} dBm" }
                    "GSM   PLMN ${i.mccString ?: "?"}-${i.mncString ?: "?"}  LAC ${v(i.lac)}  CID ${v(i.cid)}\n" +
                        "      ARFCN ${v(i.arfcn)}  BSIC ${v(i.bsic)}  RSSI ${v(s.dbm)}"
                }
                else -> c.javaClass.simpleName
            }
            sb.append(if (reg) "● " else "○ ").append(line).append("\n\n")
        }
        radioRat.text = head
        radioMetric.text = metric
        radioCells.text = if (cells.isEmpty()) "Aucune cellule donnée par le modem." else sb.toString()
    }

    // ── The quick start ──────────────────────────────────────────────────────
    /** The permissions this APK declares (the APK « banc » has no SMS nor call log): one never asked is never missing. */
    private val declared by lazy {
        try { packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS).requestedPermissions?.toSet() ?: emptySet() }
        catch (e: Exception) { emptySet<String>() }
    }
    private val ALL_PERMS: Array<String> by lazy { ALL_PERMS0.filter { it in declared }.toTypedArray() }
    private val ALL_PERMS0: Array<String> = arrayOf(
        Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_PHONE_NUMBERS,
        Manifest.permission.CALL_PHONE,
        Manifest.permission.READ_CALL_LOG, Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS,
        Manifest.permission.READ_SMS,       // the messages screen (APK proxy; filtered out where not declared)
        Manifest.permission.ACCESS_FINE_LOCATION
    ) + (if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()) +
        (if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyArray())

    /** Téléphone > Intégration: a tick in front of what is done; what is still missing, in words. */
    private fun quickNote() {
        fun mark(id: Int, done: Boolean) {
            val b = findViewById<TextView>(id)
            val t = b.text.toString().removePrefix("✓ ")
            b.text = if (done) "✓ $t" else t
        }
        val perms = ALL_PERMS.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        mark(R.id.q_perms, perms)
        mark(R.id.natif_title, Bench.nativeActive(this))
        mark(R.id.proxy_title, Proxy.enabled(this))
        mark(R.id.btn_proxy_rcs, rcsAllowed())
        val st = findViewById<TextView>(R.id.q_state)
        st.text = when {
            !enrolled -> "Sans compte sur un nœud, rien ne peut se régler ici."
            !perms -> "Compte : ${prefs.getString("msisdn", "")} sur ${host}. Accordez d'abord les autorisations."
            Bench.native(this) && !Bench.accountEnabled(this) ->
                "Activez le compte « Banc » dans l'écran des comptes téléphoniques, puis revenez ici."
            Bench.nativeActive(this) && !Bench.redirects(this) ->
                "Acceptez aussi la redirection des appels, pour que le clavier natif confie les numéros du banc à « Banc »."
            else -> "Compte : ${prefs.getString("msisdn", "")} sur ${host}. Le reste est à choisir selon l'usage."
        }
        if (enrolled && !onC54x) bg({ Proxy.call(this, "/proxy/bluetooth", null) ?: JSONObject() }) { d, _ ->
            mark(R.id.bt_title, d?.optJSONObject("ligne")?.optBoolean("connecte") == true)
        }
    }

    // ── The invitation QR code ───────────────────────────────────────────────
    // osmo-inscription.py --nouveau-qrcode PSEUDO shows a QR code that carries
    //   osmo://inscription?noeud=<address>&pseudo=<pseudo>&code=<16 characters>
    // Reading it is enough: the node, the pseudo and the invitation are in it.
    private fun scanQr() {
        val opts = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        try {
            GmsBarcodeScanning.getClient(this, opts).startScan()
                .addOnSuccessListener { b ->
                    // [2026-12-19] every QR code of the project, as on the door: the WAN, a node's invitation, c54x.org
                    val t = b.rawValue ?: ""
                    val u = try { Uri.parse(t.trim()) } catch (e: Exception) { null }
                    when {
                        Wan.estLienWan(u) -> Wan.rejoindre(this, t) { wanSay(it) }
                        u != null && u.scheme == "osmo" && u.host == "inscription" -> useInvitation(t)
                        u != null && ((u.scheme == "c54x" && u.host == "login") ||
                            (u.scheme == "https" && u.host == Session.NODE && u.path?.startsWith("/app/login") == true)) ->
                            startActivity(Intent(Intent.ACTION_VIEW, u, this, LoginActivity::class.java))
                        else -> status.text = "QR code inconnu : ni une invitation de nœud, ni celui de c54x.org (menu « 📱 QR appli »), ni celui du WAN"
                    }
                }
                .addOnFailureListener { e -> status.text = "Lecteur de QR code indisponible : ${e.message ?: e.javaClass.simpleName}" }
        } catch (e: Exception) {
            status.text = "Lecteur de QR code indisponible : ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun useInvitation(text: String) {
        val uri = try { Uri.parse(text.trim()) } catch (e: Exception) { null }
        val noeud = uri?.getQueryParameter("noeud") ?: ""
        val code = uri?.getQueryParameter("code") ?: ""
        if (uri == null || uri.scheme != "osmo" || uri.host != "inscription" || noeud.isEmpty() || code.isEmpty()) {
            status.text = "Ce QR code n'est pas une invitation du nœud"
            return
        }
        setNode(noeud)
        uri.getQueryParameter("pseudo")?.takeIf { it.isNotEmpty() }?.let { user.setText(it) }
        secret.setText(code)
        if (user.text.isNotBlank()) enrol() else status.text = "Invitation lue : indiquez un pseudo, puis « S'inscrire »"
    }

    // ── Enrolment ────────────────────────────────────────────────────────────
    private fun enrol() {
        val pseudo = user.text.toString().trim()
        val code = secret.text.toString().trim()
        val h = host
        if (onC54x) {
            status.text = "L'invitation SIP vient d'un nœud local (administrateur). Sur c54x.org, ton mobile et ton numéro " +
                "sont dans l'onglet Téléphone."
            return
        }
        if (pseudo.isEmpty() || code.isEmpty()) {
            status.text = "Il faut un pseudo et l'invitation - ou scannez le QR code"
            return
        }
        status.text = "Inscription…"
        bg({ http("http://$h:8088/inscription", JSONObject().put("code", code).put("pseudo", pseudo), 10000) }) { j, err ->
            if (j == null || !j.optBoolean("ok") || j.optString("sip_user").isEmpty()) {
                status.text = "Inscription refusée : ${why(j, err)}"
            } else {
                prefs.edit()
                    .putString("msisdn", j.optString("msisdn", j.optString("sip_user")))
                    .putString("sip_user", j.optString("sip_user"))
                    .putString("sip_password", j.optString("sip_password"))
                    .putString("sip_domain", j.optString("sip_domain", h))
                    .putInt("sip_port", j.optInt("sip_port", 5060))
                    .putString("sip_transport", j.optString("sip_transport", "udp"))
                    .apply()
                register()
                startForegroundService(Intent(this, ProxyService::class.java))
                // the first number: the phone's settings, once
                telPage = if (prefs.getBoolean("quick_done", false)) "calls" else "integ"
                prefs.edit().putBoolean("quick_done", true).apply()
                show("phone")
            }
        }
    }

    private fun direct() {
        val u = user.text.toString().trim()
        if (onC54x) {
            status.text = "Compte SIP direct : sur un nœud local (administrateur) seulement."
            return
        }
        if (u.isEmpty()) {
            status.text = "Il faut l'adresse du nœud (Compte) et l'identifiant SIP"
            return
        }
        prefs.edit()
            .putString("msisdn", u)
            .putString("sip_user", u)
            .putString("sip_password", secret.text.toString())
            .putString("sip_domain", host)
            .putInt("sip_port", 5060)
            .putString("sip_transport", "udp")
            .apply()
        register()
        show("phone")
    }

    private fun register() {
        val u = prefs.getString("sip_user", "") ?: ""
        val domain = prefs.getString("sip_domain", "") ?: ""
        val f = Factory.instance()
        val identity = f.createAddress("sip:$u@$domain")
        val server = f.createAddress("sip:$domain:${prefs.getInt("sip_port", 5060)}")
        if (identity == null || server == null) {
            log("Compte illisible : $u@$domain")
            return
        }
        server.transport = when (prefs.getString("sip_transport", "udp")) {
            "tls" -> TransportType.Tls
            "tcp" -> TransportType.Tcp
            else -> TransportType.Udp
        }
        if (server.transport == TransportType.Tls) {       // a TLS client needs a TLS listening point (random port)
            val t = core.transports
            if (t.tlsPort == 0) { t.tlsPort = -1; core.transports = t }
        }
        // the c54x.org telephone: Asterisk asks SRTP (SDES) on its TLS transport; a LAN node: plain RTP, as before
        core.setMediaEncryption(if (prefs.getBoolean("sip_srtp", false)) MediaEncryption.SRTP else MediaEncryption.None)
        core.clearAccounts()
        core.clearAllAuthInfo()
        val params = core.createAccountParams()
        params.identityAddress = identity
        params.serverAddress = server
        params.isRegisterEnabled = true
        core.addAuthInfo(f.createAuthInfo(u, null, C54x.telPassword(this), null, null, domain, null))
        val acc = core.createAccount(params)
        core.addAccount(acc)
        core.defaultAccount = acc
    }

    private fun leave() {
        core.calls.forEach { it.terminate() }
        core.clearAccounts()
        core.clearAllAuthInfo()
        val keepNode = prefs.getString("node", "") ?: ""
        val keepMode = mode
        val keepTheme = prefs.getInt("theme", 0)
        if (Proxy.enabled(this)) proxy(false)                    // no account, no proxy
        if (Bench.native(this)) natif(false)
        prefs.edit().clear().putString("node", keepNode).putInt("mode", keepMode).putInt("theme", keepTheme).apply()
        online = "Hors ligne"
        show("phone")
    }

    // ── Calls and SMS ────────────────────────────────────────────────────────
    private fun peer() = Factory.instance().createAddress(
        "sip:${number.text.toString().trim().replace(" ", "")}@${prefs.getString("sip_domain", "")}"
    )

    private fun call() {
        val to = peer()
        if (number.text.isBlank() || to == null) {
            log("Numéro manquant")
            return
        }
        val params = core.createCallParams(null)
        params?.mediaEncryption = Bench.media(this)
        Bench.appDialing = true
        try {
            if (params == null) core.inviteAddress(to) else core.inviteAddressWithParams(to, params)
        } finally {
            Bench.appDialing = false
        }
    }

    private fun sendSms() {
        val num = msgTo.text.toString().trim().replace(" ", "")
        val body = msgText.text.toString()
        val to = Factory.instance().createAddress("sip:$num@${prefs.getString("sip_domain", "")}")
        if (!enrolled) { status.text = "Pas de compte sur un nœud (onglet Téléphone)"; return }
        if (num.isEmpty() || to == null || body.isEmpty()) {
            status.text = "Numéro ou message manquant"
            return
        }
        // SIP MESSAGE, one basic chat room per peer.
        val room = core.getChatRoom(to)
        if (room == null) {
            log("SMS impossible vers $num")
            return
        }
        room.createMessageFromUtf8(body).send()
        log("SMS à $num : $body")
        bubble(num, body, true)
        msgText.setText("")
    }

    // ── The proxy: the bench in the native apps of the phone (Natif.kt) ──────
    private fun natifNote(extra: String = "") {
        val on = Bench.native(this)
        findViewById<TextView>(R.id.natif_state).text = (if (extra.isEmpty()) "" else "$extra\n") + when {
            !on -> "Proxy inactif : appels et SMS du banc s'affichent dans cette appli."
            Bench.accountEnabled(this) -> "Proxy ACTIF : le compte « Banc » est activé dans l'appli Téléphone.\n" +
                (if (Bench.redirects(this)) "Clavier natif : un numéro du banc (3006, 100101, 600…) part tout seul par « Banc »."
                else "Clavier natif : l'appli n'a pas le rôle de redirection des appels ; un numéro du banc partirait " +
                    "par la SIM. Touchez Activer de nouveau et acceptez la demande d'Android.")
            else -> "Proxy demandé, mais le compte « Banc » n'est PAS activé dans l'appli Téléphone : en attendant, " +
                "les appels sonnent dans cette appli. Touchez « Comptes téléphoniques » et activez « Banc » ; " +
                "si ce compte n'y figure pas, ce téléphone ne permet pas les comptes d'appel tiers."
        }
    }

    /** The role that lets the native keypad hand bench numbers to "Banc":
     *  Android asks the user once, in its own dialog. */
    private var roleAsked = false

    private fun askRedirection(say: Boolean = false) {
        try {
            val rm = getSystemService(android.app.role.RoleManager::class.java)
            val role = android.app.role.RoleManager.ROLE_CALL_REDIRECTION
            when {
                rm == null || !rm.isRoleAvailable(role) ->
                    if (say) natifNote("Ce téléphone n'offre pas la redirection des appels : dans le clavier natif, choisissez le compte « Banc » à la main.")
                rm.isRoleHeld(role) -> if (say) natifNote("La redirection est déjà accordée.")
                else -> { roleAsked = true; startActivityForResult(rm.createRequestRoleIntent(role), 5) }
            }
        } catch (e: Exception) {
            if (say) natifNote("Android a refusé la demande : ${e.message ?: e.javaClass.simpleName}. " +
                "Paramètres > Applications > Applications par défaut > Redirection des appels : choisissez Network Monitor.")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        // [2026-12-19] the SMS role refused: Android 15+ refuses it to an app installed from a file (restricted
        // settings). Say how to unlock it, then « Tout autoriser » goes on by itself (onResume).
        if (requestCode == 9 && !SmsBox.isDefault(this)) {
            android.app.AlertDialog.Builder(this)
                .setTitle("Android refuse l'appli SMS")
                .setMessage("Android bloque l'appli SMS par défaut pour une appli installée depuis un fichier.\n\n" +
                    "« Réinstaller par l'appli » : elle se réinstalle elle-même depuis c54x.org, et Android ne bloque plus " +
                    "(compte gardé). Puis retouchez « Tout autoriser ».\n\nSinon « Ouvrir » : ⋮ en haut à droite, " +
                    "« Autoriser les paramètres restreints », puis revenez.")
                .setPositiveButton("Ouvrir") { _, _ ->
                    toutFaits.remove("sms")
                    ouvrir(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
                .setNeutralButton("Réinstaller par l'appli") { _, _ -> tout = false; Installeur.installerProxy(this) { toutDire(it) } }
                .setNegativeButton("Plus tard", null)
                .show()
            return
        }
        if (requestCode == Wan.DEMANDE_VPN) {
            if (resultCode == RESULT_OK) Wan.monter(this) { wanSay(it) }
            else wanSay("VPN refusé : le tunnel WAN reste fermé (rescanner le QR code pour le redemander).")
            return
        }
        if (requestCode == 5) {
            natifNote(if (Bench.redirects(this)) "" else "Redirection non accordée. Paramètres > Applications > Applications par défaut > " +
                "Redirection des appels (ou « Appli de transfert d'appel ») : choisissez Network Monitor.")
            if (integOn()) quickNote()
        }
    }

    private fun openAccounts() {
        try { startActivity(Intent(TelecomManager.ACTION_CHANGE_PHONE_ACCOUNTS)) }
        catch (e: Exception) { natifNote("Ouvrez l'appli Téléphone > Paramètres > Appels > Comptes téléphoniques.") }
    }

    /** The permissions were answered: the activation goes on by itself. */
    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        val granted = results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }
        when (code) {
            2 -> if (granted) proxy(true) else proxyNote("Sans ces autorisations, la SIM ne peut pas être prêtée au banc.")
            3 -> if (granted) natif(true) else natifNote("Sans ces autorisations, les appels du banc ne peuvent pas passer par l'appli Téléphone.")
            6 -> quickNote()
            4 -> if (granted) btPair() else btShow(JSONObject().put("ok", true).put("message", "Sans l'autorisation Bluetooth, l'appli ne peut pas lancer l'association."))
        }
    }

    private fun natif(on: Boolean) {
        if (on) {
            if (!enrolled) return natifNote("Il faut d'abord un compte sur un nœud (onglet Téléphone).")
            val missing = (arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_PHONE_NUMBERS,
                Manifest.permission.CALL_PHONE,
                Manifest.permission.RECORD_AUDIO) +
                (if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()))
                .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) {
                requestPermissions(missing.toTypedArray(), 3)
                return natifNote("Autorisez le micro, le téléphone et les notifications, puis touchez Activer de nouveau.")
            }
            try {
                Bench.register(this)
            } catch (e: Exception) {
                return natifNote("Android a refusé le compte téléphonique : ${e.message ?: e.javaClass.simpleName}")
            }
            prefs.edit().putBoolean("natif", true).apply()
            startForegroundService(Intent(this, ProxyService::class.java))      // keeps the SIP stack alive, app closed
            showCall(null, "")
            log("Proxy : appels et SMS du banc dans les applis du téléphone")
            // The one step Android reserves to the user: the switch of the account.
            // The app opens the screen itself; nothing else to look for.
            // One screen at a time: the account first; the role is asked when the
            // user comes back with the account enabled (onResume).
            if (!Bench.accountEnabled(this)) openAccounts() else askRedirection()
        } else {
            prefs.edit().putBoolean("natif", false).apply()
            Bench.unregister(this)
            log("Proxy désactivé : appels et SMS du banc dans cette appli")
        }
        natifNote()
    }

    // ── Calls over Bluetooth: this phone as a line of the bench ──────────────
    // The node (Asterisk, chan_mobile) plays the hands-free kit; the voice of a
    // call of the SIM then goes to the bench, which no app can do by itself.
    // Everything from here: the node opens a pairing window (it becomes
    // visible and accepts), this phone asks to bond with the node's adapter,
    // Android shows its pairing dialog - the one consent it requires - and the
    // node sets the line up by itself. GET/POST /proxy/bluetooth on the node.
    private var btWatch = 0

    private fun btShow(d: JSONObject?, extra: String = "") {
        val st = findViewById<TextView>(R.id.bt_state)
        if (d == null || !d.optBoolean("ok")) {
            st.text = (if (extra.isEmpty()) "" else "$extra\n") + "Le nœud ne répond pas (osmo-inscription, port 8088)."
            return
        }
        val line = d.optJSONObject("ligne")
        val left = d.optInt("fenetre")
        val node = d.optJSONObject("adaptateur")?.optString("nom") ?: "?"
        val msg = d.optString("message")
        st.text = (if (extra.isEmpty()) "" else "$extra\n") + when {
            left > 0 -> "Le nœud « $node » attend l'association (encore $left s). Acceptez la demande d'association."
            line != null && line.optBoolean("connecte") ->
                "Ligne Bluetooth en place : ${if (line.optString("etat") == "Free") "connectée, libre" else "en appel"}."
            line != null -> "Ligne déclarée, mais ce téléphone est hors de portée du nœud (Bluetooth allumé ?)."
            msg.isNotEmpty() -> msg
            else -> "Aucun téléphone associé au nœud."
        }
    }

    private fun btNote() {
        if (onC54x) { findViewById<TextView>(R.id.bt_state).text = "Ligne Bluetooth : sur un nœud local seulement (pas sur c54x.org)."; return }
        bg({ Proxy.call(this, "/proxy/bluetooth", null) ?: JSONObject() }) { d, _ -> btShow(d) }
    }

    @SuppressLint("MissingPermission")
    private fun btPair() {
        if (!enrolled || onC54x) return btShow(JSONObject().put("ok", true).put("message", "Il faut d'abord un compte sur un nœud local (onglet Téléphone)."))
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 4)
            return
        }
        val adapter = (getSystemService(BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) {
            try { startActivity(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)) } catch (e: Exception) { }
            return btShow(JSONObject().put("ok", true).put("message", "Allumez le Bluetooth, puis touchez de nouveau « Associer »."))
        }
        bg({ Proxy.call(this, "/proxy/bluetooth/associer", Proxy.who(this)) ?: JSONObject() }) { d, _ ->
            val mac = d?.optJSONObject("adaptateur")?.optString("adresse") ?: ""
            if (d == null || !d.optBoolean("ok") || mac.isEmpty()) {
                btShow(d, "Le nœud n'a pas ouvert l'association${d?.optString("error")?.let { if (it.isEmpty()) "" else " : $it" } ?: ""}.")
                return@bg
            }
            // the phone asks: Android shows its pairing dialog
            val asked = try { adapter.getRemoteDevice(mac).createBond() } catch (e: Exception) { false }
            btShow(d, if (asked) "" else "Association non lancée par Android : associez « ${d.optJSONObject("adaptateur")?.optString("nom")} » depuis les réglages Bluetooth.")
            // follow the node while its window is open, then once more
            val me = ++btWatch
            val follow = object : Runnable {
                var n = 0
                override fun run() {
                    if (me != btWatch || isDestroyed || !integOn()) return
                    bg({ Proxy.call(this@MainActivity, "/proxy/bluetooth", null) ?: JSONObject() }) { s, _ ->
                        btShow(s)
                        val busy = (s?.optInt("fenetre") ?: 0) > 0 || (s?.optString("message") ?: "").contains("mise en place")
                        if (++n < 80 && (busy || n < 3)) ui.postDelayed(this, 4000)
                    }
                }
            }
            ui.postDelayed(follow, 3000)
        }
    }

    // ── Lending the SIM to the bench (Proxy.kt) ──────────────────────────────
    private val PROXY_PERMS = arrayOf(
        Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS,
        Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG
    ) + (if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray())

    private fun proxyNote(extra: String = "") {
        val st = findViewById<TextView>(R.id.proxy_state)
        val on = Proxy.enabled(this)
        st.text = (if (extra.isEmpty()) "" else "$extra\n") +
            (if (on) "Proxy ACTIF : les SMS de la SIM vont à ${prefs.getString("proxy_dest", "")} sur le banc.\n" +
                (if (rcsAllowed()) "Messages RCS : relayés aussi (accès aux notifications accordé)."
                else "Messages RCS (« chat » de Google Messages) : NON relayés. Ce ne sont pas des SMS ; " +
                    "touchez le bouton ci-dessus et autorisez Network Monitor pour les relayer.")
            else "Proxy inactif.")
        if (!on || onC54x) return
        bg({ Proxy.call(this, "/proxy", null) ?: JSONObject() }) { d, _ ->
            if (d != null && d.has("actif") && Proxy.enabled(this))
                st.text = "${st.text}\nNœud : ${if (d.optBoolean("actif")) "proxy vu (compte ${d.optString("user")})" else "pas encore vu"} · ${d.optInt("attente")} SMS en attente"
        }
    }

    /** The user gave this app the notification access (needed for RCS). */
    private fun rcsAllowed(): Boolean =
        (Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: "").contains(packageName)

    private fun proxy(on: Boolean) {
        if (on && !BuildConfig.PROXY) return proxyNote("Prêter la SIM au banc demande l'APK « proxy » (SMS, journal d'appels) : " +
            "c54x.org/apk/proxy/. Cet APK-ci ne les demande pas, pour que l'installation passe sans alerte.")
        if (on) {
            if (!enrolled || onC54x) return proxyNote("Il faut d'abord un compte sur un nœud local (administrateur) : c54x.org n'a pas de proxy SIM.")
            val missing = PROXY_PERMS.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) {
                requestPermissions(missing.toTypedArray(), 2)
                return proxyNote("Autorisez les SMS et le téléphone, puis touchez Activer de nouveau.")
            }
            val dest = findViewById<EditText>(R.id.proxy_dest).text.toString().trim().replace(" ", "")
            if (dest.isEmpty()) return proxyNote("Indiquez le numéro du banc qui reçoit les SMS.")
            prefs.edit().putString("proxy_dest", dest).putBoolean("proxy", true).apply()
            bg({ Proxy.announce(this, true) ?: JSONObject() }) { d, _ ->
                if (d == null || !d.optBoolean("ok")) {
                    prefs.edit().putBoolean("proxy", false).apply()
                    proxyNote("Le nœud a refusé : ${d?.optString("error")?.ifEmpty { "il ne répond pas (osmo-inscription, port 8088)" }}")
                } else {
                    startForegroundService(Intent(this, ProxyService::class.java))
                    log("Proxy activé vers $dest")
                    proxyNote()
                }
            }
        } else {
            prefs.edit().putBoolean("proxy", false).apply()      // the service sees it, withdraws and stops
            bg({ Proxy.announce(this, false) ?: JSONObject() }) { _, _ -> }
            log("Proxy désactivé")
            proxyNote()
        }
    }

    // ── Forcing 2G ───────────────────────────────────────────────────────────
    // An ordinary app cannot choose the network type: Android asks for
    // MODIFY_PHONE_STATE (system apps) or CARRIER PRIVILEGES, which a SIM gives
    // to the apps whose signing certificate is in its access rules (ARA-M /
    // ARF, written with pySim on a bench SIM). With them, GSM only and back;
    // without, the hidden "phone info" screen (*#*#4636#*#*), where the
    // preferred network type is chosen by hand.
    private val GSM_ONLY = TelephonyManager.NETWORK_TYPE_BITMASK_GSM or
        TelephonyManager.NETWORK_TYPE_BITMASK_GPRS or TelephonyManager.NETWORK_TYPE_BITMASK_EDGE
    private val REASON_CARRIER = 2          // TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_CARRIER

    private fun certHash(): String = try {
        @Suppress("DEPRECATION")
        val info = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val sig = info.signingInfo?.apkContentsSigners?.firstOrNull()
        if (sig == null) "?" else MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
            .joinToString("") { "%02X".format(it) }
    } catch (e: Exception) { "?" }

    private fun privileged(): Boolean = try {
        (getSystemService(TELEPHONY_SERVICE) as TelephonyManager).hasCarrierPrivileges()
    } catch (e: Exception) { false }

    private fun netNote(extra: String = "") {
        netState.text = (if (extra.isEmpty()) "" else "$extra\n") +
            (if (privileged()) "Privilèges opérateur : oui, l'appli peut forcer la 2G."
            else "Privilèges opérateur : non. « Forcer la 2G » ouvre l'écran caché du téléphone " +
                "(Type de réseau préféré → GSM only). Pour un vrai forçage : règle ARA-M de la SIM, " +
                "certificat SHA-256 ${certHash()}")
    }

    @SuppressLint("MissingPermission", "WrongConstant", "NewApi")
    private fun force2g(on: Boolean) {
        val tm = getSystemService(TELEPHONY_SERVICE) as TelephonyManager
        if (privileged() && Build.VERSION.SDK_INT >= 31) {
            try {
                if (on) {
                    if (!prefs.contains("net_before"))
                        prefs.edit().putLong("net_before", tm.getAllowedNetworkTypesForReason(REASON_CARRIER)).apply()
                    tm.setAllowedNetworkTypesForReason(REASON_CARRIER, GSM_ONLY)
                    log("Réseau : 2G forcée (GSM seul)")
                    netNote("2G forcée : le téléphone ne campe plus que sur le GSM.")
                } else if (prefs.contains("net_before")) {
                    tm.setAllowedNetworkTypesForReason(REASON_CARRIER, prefs.getLong("net_before", GSM_ONLY))
                    prefs.edit().remove("net_before").apply()
                    log("Réseau : retour au choix automatique")
                    netNote("Réseau automatique rétabli.")
                } else netNote("Rien à rétablir : la 2G n'avait pas été forcée par l'appli.")
                return
            } catch (e: Exception) {
                netNote("Forçage refusé par Android : ${e.message ?: e.javaClass.simpleName}")
            }
        }
        // No privileges: the hidden radio-info screen, then the network settings.
        val tries = listOf(
            Intent(Intent.ACTION_MAIN).setClassName("com.android.phone", "com.android.phone.settings.RadioInfo"),
            Intent(Intent.ACTION_MAIN).setClassName("com.android.settings", "com.android.settings.RadioInfo"),
            Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS),
            Intent(Settings.ACTION_WIRELESS_SETTINGS)
        )
        for (i in tries) {
            try {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                netNote(if (on) "Dans l'écran ouvert : Type de réseau préféré → GSM only."
                        else "Dans l'écran ouvert : remettre le type de réseau préféré d'origine.")
                return
            } catch (e: Exception) { /* the next one */ }
        }
        netNote("Aucun écran de réglage réseau accessible sur ce téléphone.")
    }
}

/** A picture that COVERS its bounds, centred, never stretched (a window
 *  background is otherwise deformed to the size of the screen). */
class CoverDrawable(private val bmp: android.graphics.Bitmap) : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val m = android.graphics.Matrix()
    override fun draw(canvas: android.graphics.Canvas) {
        val b = bounds
        val k = maxOf(b.width().toFloat() / bmp.width, b.height().toFloat() / bmp.height)
        m.setScale(k, k)
        m.postTranslate(b.left + (b.width() - bmp.width * k) / 2f, b.top + (b.height() - bmp.height * k) / 2f)
        canvas.drawBitmap(bmp, m, paint)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.OPAQUE
}
