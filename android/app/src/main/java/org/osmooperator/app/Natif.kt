// THE BENCH IN THE NATIVE APPS OF THE PHONE.
//
// With the proxy on, the calls of the bench number no longer show in this
// app: they ring in the normal Phone app (Google's), with its call screen and
// its call log, and the normal dialer can place a call through the bench.
// Android has a mechanism made for it: this app registers a "calling account"
// (PhoneAccount, CAPABILITY_CALL_PROVIDER) and a ConnectionService; Telecom
// then drives the native UI and tells us what the user does. The voice is
// still carried by this app (SIP, Linphone) - which is why it crosses.
// The user enables the account ONCE: Phone app > Settings > Calls > Calling
// accounts (the "Comptes téléphoniques" button opens that screen).
//
// SMS cannot follow: only the default SMS app may write to the system SMS
// store, so a bench SMS cannot appear in Google Messages. With the proxy on
// it comes as a system notification instead of a bubble in this app.
package org.osmooperator.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import org.linphone.core.Call
import org.linphone.core.Core
import org.linphone.core.CoreListenerStub
import org.linphone.core.Factory
import org.linphone.core.Reason

object Bench {
    /** The SIP stack, shared by the activity and the Telecom service. */
    var core: Core? = null
    private var app: Context? = null
    private var hooked = false
    private var notifId = 100

    /** The SIP call that just rang, waiting for the Connection Telecom will ask for. */
    var pendingIncoming: Call? = null
    /** When a call of the bench last made this phone ring (see CallReceiver). */
    @Volatile var benchRang = 0L

    /** A call is ringing or going on on this phone (the SIM, or the bench). */
    fun simBusy(ctx: Context): Boolean = try {
        @Suppress("DEPRECATION")
        ctx.getSystemService(android.telephony.TelephonyManager::class.java).callState !=
            android.telephony.TelephonyManager.CALL_STATE_IDLE
    } catch (e: Exception) { false }
    val links = HashMap<Call, BenchConnection>()

    fun prefs(ctx: Context) = ctx.getSharedPreferences("compte", Context.MODE_PRIVATE)

    /** The media of a call: SRTP for the c54x.org telephone (Asterisk asks it), plain RTP on a LAN node. */
    fun media(ctx: Context) = if (prefs(ctx).getBoolean("sip_srtp", false)) org.linphone.core.MediaEncryption.SRTP
        else org.linphone.core.MediaEncryption.None
    fun native(ctx: Context) = prefs(ctx).getBoolean("natif", false)

    /** The native Phone app really has the calls: proxy on AND the account enabled
     *  by the user. Until then the calls stay in this app - Telecom silently
     *  ignores an incoming call on a disabled account, it would ring nowhere. */
    fun nativeActive(ctx: Context) = native(ctx) && accountEnabled(ctx)

    /** The numbers of the bench, as typed in the native keypad: the enrolled
     *  phones (3000-3999), the GSM mobiles (1001xx), the service numbers
     *  (100, 200, 500, 600, 700). "numeros_banc" in the preferences to change it. */
    /** [2026-12-19] THE PREFIX OF THE BENCH: « 88 » in front = out by the bench, whatever the number (88600 = the echo
     *  test, 883001, 880612345678), typed in the normal dialer; « * » too (*600). NOT 77: on the node 77 already means
     *  « out by the smartphone's SIM (Bluetooth) ». « prefixe_banc » in the preferences to change it. A code ending
     *  with # stays the operator's (*#06#, *21*...#). Taken off wherever a number reaches the bench: the redirection,
     *  the account « Banc » chosen in the dialer, the app's call. */
    fun sansPrefixe(ctx: Context, brut: String): String {
        val pre = prefs(ctx).getString("prefixe_banc", "88") ?: "88"
        val p = listOf(pre, "*").firstOrNull { it.isNotEmpty() && brut.length > it.length && brut.startsWith(it) }
            ?: return brut
        val reste = brut.substring(p.length)
        return if (!brut.endsWith("#") && reste.all { it.isDigit() || it == '+' }) reste else brut
    }

    fun isBenchNumber(ctx: Context, num: String): Boolean {
        // given by the node (GET /numeros, see refreshNumbers); the fallback only
        // serves until the first answer
        val pattern = prefs(ctx).getString("numeros_banc", null) ?: "3\\d{3}|1001\\d{2}|[1-7]00"
        return try { Regex(pattern).matches(num) } catch (e: Exception) { false }
    }

    /** The node says which numbers are its own: its accounts, its services,
     *  its GSM mobiles. Nothing fixed here - a new account is known a minute later. */
    fun refreshNumbers(ctx: Context) {
        val m = Proxy.call(ctx, "/numeros", null)?.optString("motif") ?: return
        if (m.isEmpty()) return
        try { Regex(m) } catch (e: Exception) { return }
        if (m != prefs(ctx).getString("numeros_banc", null)) prefs(ctx).edit().putString("numeros_banc", m).apply()
    }

    /** Calls dialled by the app itself (its keypad, or for the native keypad):
     *  they are shown in the app, not handed to the native Phone app. */
    @Volatile var appDialing = false
    val appCalls: MutableSet<Call> = java.util.Collections.synchronizedSet(HashSet<Call>())

    /** The number the native keypad was dialling, called by the app over SIP.
     *  Main thread. The call screen of the app opens (full-screen notification:
     *  a service may not start an activity by itself). */
    fun dialInApp(ctx: Context, num0: String) {
        val num = sansPrefixe(ctx, num0)
        val c = core
        val domain = prefs(ctx).getString("sip_domain", "") ?: ""
        val to = if (c == null) null else Factory.instance().createAddress("sip:$num@$domain")
        if (c == null || to == null) {
            notify(ctx, "Appel par le banc impossible", "$num : ouvrez Network Monitor (l'appli n'est pas lancée).")
            return
        }
        val params = c.createCallParams(null)
        params?.mediaEncryption = media(ctx)
        appDialing = true
        val call = try {
            if (params == null) c.inviteAddress(to) else c.inviteAddressWithParams(to, params)
        } finally {
            appDialing = false
        }
        if (call == null) {
            notify(ctx, "Appel par le banc refusé", "Numéro « $num » : le nœud ($domain) ne l'a pas accepté.")
            return
        }
        appCalls.add(call)
        val open = PendingIntent.getActivity(ctx, 2,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("appel", "Appels du banc", NotificationManager.IMPORTANCE_HIGH))
        val n = Notification.Builder(ctx, "appel")
            .setContentTitle("Appel par le banc : $num")
            .setContentText("Touchez pour voir l'appel et raccrocher")
            .setSmallIcon(android.R.drawable.sym_call_outgoing)
            .setCategory(Notification.CATEGORY_CALL)
            .setFullScreenIntent(open, true)
            .setContentIntent(open).setOngoing(true)
            .build()
        try { nm.notify(43, n) } catch (e: SecurityException) { }
        try { ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)) } catch (e: Exception) { }
    }

    /** A call through the native Phone app, on the account of the bench. */
    @android.annotation.SuppressLint("MissingPermission")
    fun place(ctx: Context, num: String) {
        try {
            telecom(ctx).placeCall(Uri.fromParts(PhoneAccount.SCHEME_TEL, num, null), Bundle().apply {
                putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle(ctx))
            })
        } catch (e: Exception) {
            notify(ctx, "Appel par le banc impossible", "$num : ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** True when the app holds the call-redirection role (asked at activation). */
    fun redirects(ctx: Context): Boolean = try {
        val rm = ctx.getSystemService(android.app.role.RoleManager::class.java)
        rm != null && rm.isRoleHeld(android.app.role.RoleManager.ROLE_CALL_REDIRECTION)
    } catch (e: Exception) { false }

    // ── Ringing in this app (no native UI for the call) ─────────────────────
    private var ringtone: android.media.Ringtone? = null

    fun ring(ctx: Context, from: String) {
        stopRing()
        try {
            val uri = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_RINGTONE)
            ringtone = android.media.RingtoneManager.getRingtone(ctx.applicationContext, uri)?.also { it.play() }
        } catch (e: Exception) { }
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("appel", "Appels du banc", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(ctx, 1,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, "appel")
            .setContentTitle("Appel entrant de $from")
            .setContentText("Touchez pour répondre dans Network Monitor")
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setCategory(Notification.CATEGORY_CALL)
            .setFullScreenIntent(open, true)              // wakes the screen and shows the app
            .setContentIntent(open).setOngoing(true)
            .build()
        try { nm.notify(42, n) } catch (e: SecurityException) { }
    }

    fun stopRing() {
        try { ringtone?.stop() } catch (e: Exception) { }
        ringtone = null
        app?.getSystemService(NotificationManager::class.java)?.cancel(42)
    }

    fun handle(ctx: Context) =
        PhoneAccountHandle(ComponentName(ctx.applicationContext, BenchConnectionService::class.java), "banc")

    private fun telecom(ctx: Context) = ctx.getSystemService(Context.TELECOM_SERVICE) as TelecomManager

    /** Declare the bench number as a calling account of the phone. */
    fun register(ctx: Context) {
        val num = prefs(ctx).getString("msisdn", "") ?: ""
        val acc = PhoneAccount.builder(handle(ctx), "Banc $num")
            .setCapabilities(PhoneAccount.CAPABILITY_CALL_PROVIDER)
            .addSupportedUriScheme(PhoneAccount.SCHEME_TEL)
            .setAddress(Uri.fromParts(PhoneAccount.SCHEME_TEL, num, null))
            .setShortDescription("Numéro $num du nœud osmo-operator")
            .build()
        telecom(ctx).registerPhoneAccount(acc)
    }

    fun unregister(ctx: Context) {
        try { telecom(ctx).unregisterPhoneAccount(handle(ctx)) } catch (e: Exception) { }
    }

    /** True once the user enabled the account in the Phone app.
     *
     *  The list of call-capable accounts first: it only holds ENABLED accounts
     *  and asks for READ_PHONE_STATE, which the app has. getPhoneAccount() alone
     *  was wrong: since Android 12 it wants READ_PHONE_NUMBERS for an account
     *  that is not self-managed, and without it throws (or returns null) - the
     *  account looked disabled while it was enabled, and even the default one,
     *  so the calls kept ringing in this app instead of the Phone app. */
    @android.annotation.SuppressLint("MissingPermission")
    fun accountEnabled(ctx: Context): Boolean {
        val h = handle(ctx)
        val listed = try { telecom(ctx).callCapablePhoneAccounts.contains(h) } catch (e: Exception) { false }
        if (listed) return true
        return try { telecom(ctx).getPhoneAccount(h)?.isEnabled == true } catch (e: Exception) { false }
    }

    /** Hook the SIP stack once: its calls go to Telecom while the proxy is on. */
    fun hook(ctx: Context, c: Core) {
        app = ctx.applicationContext
        core = c
        if (hooked) return
        hooked = true
        c.addListener(object : CoreListenerStub() {
            // [2026-12-19] an SMS of the bench: a real SMS of the phone when this app is the default SMS app (Sms.kt)
            override fun onMessageReceived(core: Core, chatRoom: org.linphone.core.ChatRoom, message: org.linphone.core.ChatMessage) {
                val a = app ?: return
                SmsBox.recu(a, message.fromAddress.username ?: "?", message.utf8Text ?: "", true)
            }
            override fun onCallStateChanged(core: Core, call: Call, state: Call.State?, message: String) {
                val a = app ?: return
                if ((state == Call.State.Released || state == Call.State.End || state == Call.State.Error) && appCalls.contains(call))
                    a.getSystemService(NotificationManager::class.java)?.cancel(43)
                // THE SIM IS ALREADY RINGING OR IN A CALL: the bench rings its phones
                // for a call received by this very SIM (Bluetooth line) - this phone
                // must not ring a second time for it, through its bench account.
                if (state == Call.State.IncomingReceived && simBusy(a)) {
                    call.decline(Reason.Busy)
                    return
                }
                if (!nativeActive(a)) return                   // not ours: the app shows and rings the call
                // dialled from the app itself: no connection in Telecom, the app shows it
                if (call.dir == Call.Dir.Outgoing && !links.containsKey(call)) return
                when (state) {
                    Call.State.IncomingReceived -> {
                        val num = call.remoteAddress.username ?: "inconnu"
                        benchRang = System.currentTimeMillis()
                        pendingIncoming = call
                        try {
                            telecom(a).addNewIncomingCall(handle(a), Bundle().apply {
                                putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS,
                                    Uri.fromParts(PhoneAccount.SCHEME_TEL, num, null))
                            })
                        } catch (e: Exception) {
                            // account not enabled in the Phone app: the call would ring nowhere
                            pendingIncoming = null
                            call.decline(Reason.NotImplemented)
                            notify(a, "Appel du banc manqué ($num)",
                                "Activez le compte « Banc » dans l'appli Téléphone (Comptes téléphoniques).")
                        }
                    }
                    Call.State.StreamsRunning -> links[call]?.setActive()
                    Call.State.Error -> finish(call, DisconnectCause(DisconnectCause.ERROR, message))
                    Call.State.End, Call.State.Released -> finish(call, DisconnectCause(DisconnectCause.REMOTE))
                    else -> {}
                }
            }
        })
    }

    private fun finish(call: Call, cause: DisconnectCause) {
        if (pendingIncoming === call) pendingIncoming = null
        val c = links.remove(call) ?: return
        if (c.state != Connection.STATE_DISCONNECTED) c.setDisconnected(cause)
        c.destroy()
    }

    /** A bench SMS, or a notice, as a system notification (proxy on). */
    fun notify(ctx: Context, title: String, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("banc", "SMS et avis du banc", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, "banc")
            .setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentIntent(open).setAutoCancel(true)
            .build()
        try { nm.notify(notifId++, n) } catch (e: SecurityException) { }
    }
}

/** One call of the bench, as the native Phone app sees it. */
class BenchConnection(private val call: Call?) : Connection() {
    private fun over(cause: Int) {
        if (call != null) Bench.links.remove(call)
        setDisconnected(DisconnectCause(cause))
        destroy()
    }

    // With the phone paired to the node as a hands-free line (tab Proxy),
    // Android sends the sound of EVERY call to the Bluetooth - a call of the
    // bench would be heard on the node, not here. Once per call, the sound is
    // brought back to the earpiece (the user can still choose another route).
    private var routed = false
    override fun onCallAudioStateChanged(state: android.telecom.CallAudioState?) {
        if (!routed && state != null && state.route == android.telecom.CallAudioState.ROUTE_BLUETOOTH) {
            routed = true
            @Suppress("DEPRECATION")
            setAudioRoute(android.telecom.CallAudioState.ROUTE_EARPIECE)
            return
        }
        // [2026-12-19] THE BUTTONS OF THE NATIVE CALL SCREEN (loudspeaker, earpiece, headset, Bluetooth): Telecom
        // changes its route, but the voice is linphone's - it kept the earpiece. The same device is given to the call.
        val c = call ?: return
        val t = when (state?.route) {
            android.telecom.CallAudioState.ROUTE_SPEAKER -> org.linphone.core.AudioDevice.Type.Speaker
            android.telecom.CallAudioState.ROUTE_EARPIECE -> org.linphone.core.AudioDevice.Type.Earpiece
            android.telecom.CallAudioState.ROUTE_WIRED_HEADSET -> org.linphone.core.AudioDevice.Type.Headset
            android.telecom.CallAudioState.ROUTE_BLUETOOTH -> org.linphone.core.AudioDevice.Type.Bluetooth
            else -> return
        }
        try {
            val core = Bench.core ?: return
            val d = core.audioDevices.firstOrNull { it.type == t && it.hasCapability(org.linphone.core.AudioDevice.Capabilities.CapabilityPlay) }
                ?: (if (t == org.linphone.core.AudioDevice.Type.Headset)
                    core.audioDevices.firstOrNull { it.type == org.linphone.core.AudioDevice.Type.Headphones } else null)
                ?: return
            c.outputAudioDevice = d
            if (t != org.linphone.core.AudioDevice.Type.Speaker) {
                core.audioDevices.firstOrNull { it.type == t && it.hasCapability(org.linphone.core.AudioDevice.Capabilities.CapabilityRecord) }
                    ?.let { c.inputAudioDevice = it }
            }
        } catch (e: Exception) { }
        // the mute button of the native screen, too
        if (state != null) try { c.microphoneMuted = state.isMuted } catch (e: Exception) { }
    }

    override fun onAnswer() { call?.accept() }
    override fun onReject() { call?.decline(Reason.Declined); over(DisconnectCause.REJECTED) }
    override fun onDisconnect() { call?.terminate(); over(DisconnectCause.LOCAL) }
    override fun onAbort() { call?.terminate(); over(DisconnectCause.CANCELED) }
    override fun onPlayDtmfTone(c: Char) { call?.sendDtmf(c) }
    override fun onHold() { call?.pause(); setOnHold() }
    override fun onUnhold() { call?.resume(); setActive() }
}

/** THE NATIVE KEYPAD AND THE BENCH. Without it, a bench number typed in the
 *  normal dialer leaves by the SIM (or asks which account to use). With the
 *  call-redirection role, Telecom shows us every outgoing number first: a
 *  number of the bench is handed to the "Banc" account, everything else goes
 *  on untouched. (Emergency numbers never come here: Telecom keeps them.) */
class BenchRedirect : android.telecom.CallRedirectionService() {
    override fun onPlaceCall(handle: Uri, initialPhoneAccount: PhoneAccountHandle, allowInteractiveResponse: Boolean) {
        val brut = (handle.schemeSpecificPart ?: "").replace(" ", "").replace("-", "")
        val num = Bench.sansPrefixe(this, brut)
        val prefixe = num != brut
        val banc = Bench.handle(this)
        if (Bench.nativeActive(this) && initialPhoneAccount != banc && (prefixe || Bench.isBenchNumber(this, num))) {
            // [2026-12-19] THE NORMAL PHONE SCREEN: the call is handed to the account « Banc » (BenchConnectionService),
            // the native in-call screen shows it. ColorOS / realme / OnePlus only (seen: they start the call on the SIM
            // anyway), or « appel_dans_appli » in the preferences: the app's own call screen, as before.
            val m = Build.MANUFACTURER.lowercase()
            val colorOs = m.contains("oppo") || m.contains("realme") || m.contains("oneplus")
            if (!colorOs && !Bench.prefs(this).getBoolean("appel_dans_appli", false)) {
                return redirectCall(Uri.fromParts(PhoneAccount.SCHEME_TEL, num, null), banc, false)
            }
            // NOT redirectCall(): some systems (ColorOS 12, seen with dumpsys
            // telecom) start the call on the SIM without waiting for the answer,
            // and the new account is ignored. The call of the SIM is CANCELLED,
            // and the same number is placed again, on the account of the bench.
            // ... and NOT through Telecom either: ColorOS sends a call placed on
            // the account of the bench back to the SIM (tested). The app places
            // it itself, over SIP, and shows it on its own call screen.
            cancelCall()
            val app = applicationContext
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ Bench.dialInApp(app, num) }, 400)
        } else {
            placeCallUnmodified()
        }
    }
}

class BenchConnectionService : ConnectionService() {
    private fun wire(c: BenchConnection, address: Uri?) {
        c.setAddress(address, TelecomManager.PRESENTATION_ALLOWED)
        c.setAudioModeIsVoip(true)                       // the voice is ours (SIP), not the modem's
        c.connectionCapabilities = Connection.CAPABILITY_HOLD or Connection.CAPABILITY_SUPPORT_HOLD or
            Connection.CAPABILITY_MUTE
    }

    /** The bench calls: Telecom asks for the object behind the ringing screen. */
    override fun onCreateIncomingConnection(account: PhoneAccountHandle?, request: ConnectionRequest): Connection {
        val call = Bench.pendingIncoming
            ?: return Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR, "appel déjà fini"))
        Bench.pendingIncoming = null
        @Suppress("DEPRECATION")
        val from = request.extras?.getParcelable<Uri>(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS) ?: request.address
        val c = BenchConnection(call)
        wire(c, from)
        c.setRinging()
        Bench.links[call] = c
        return c
    }

    /** The native dialer places a call through the "Banc" account. */
    override fun onCreateOutgoingConnection(account: PhoneAccountHandle?, request: ConnectionRequest): Connection {
        // Said out loud: when the native dialer hands us a call, and when it fails,
        // a notification tells it - otherwise nothing shows why a call went nowhere.
        val core = Bench.core ?: run {
            Bench.notify(this, "Appel par le banc impossible", "Ouvrez Network Monitor : l'appli n'est pas lancée.")
            return Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR, "l'appli du banc est fermée"))
        }
        val num = Bench.sansPrefixe(this, (request.address?.schemeSpecificPart ?: "").replace(" ", "").replace("-", ""))
        Bench.notify(this, "Appel par le banc", "Vers $num, par le compte « Banc »")
        val domain = Bench.prefs(this).getString("sip_domain", "") ?: ""
        val to = Factory.instance().createAddress("sip:$num@$domain")
        val call = (if (num.isEmpty() || to == null) null else core.inviteAddress(to)) ?: run {
            Bench.notify(this, "Appel par le banc refusé", "Numéro « $num » : le nœud ($domain) ne l'a pas accepté.")
            return Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR, "numéro refusé par le nœud"))
        }
        val c = BenchConnection(call)
        wire(c, request.address)
        c.setDialing()
        Bench.links[call] = c
        return c
    }

    override fun onCreateIncomingConnectionFailed(account: PhoneAccountHandle?, request: ConnectionRequest?) {
        Bench.pendingIncoming?.decline(Reason.Busy)
        Bench.pendingIncoming = null
    }
}

/** [2026-12-19] *#*#100#*#* in the normal dialer: « my number on the bench ». The *#100# of the GSM mobiles (USSD
 *  own-msisdn of the HLR) cannot be had here: Android gives every code ending with # to the SIM's operator. The
 *  *#*#...#*#* codes are the only ones the dialer hands to an app (SECRET_CODE, host = the digits). */
class CodeSecret : android.content.BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val p = Bench.prefs(ctx)
        val num = p.getString("msisdn", "") ?: ""
        val noeud = p.getString("sip_domain", null) ?: p.getString("node", "") ?: ""
        if (num.isEmpty()) Bench.notify(ctx, "Pas de numéro du banc", "Network Monitor n'est inscrit sur aucun nœud : scannez le QR code d'invitation.")
        else Bench.notify(ctx, "Ton numéro du banc : $num", "Sur le nœud $noeud. Pour l'appeler depuis le banc : $num.")
        android.widget.Toast.makeText(ctx, if (num.isEmpty()) "Pas de numéro du banc" else "Ton numéro du banc : $num", android.widget.Toast.LENGTH_LONG).show()
    }
}
