// THE DEFAULT SMS APP (2026-12-19, APK « proxy » only: the components are declared in src/proxy/AndroidManifest.xml).
//
// Android lets ONE app write the phone's messages: the default SMS app. When Network Monitor is it:
//   - the SMS of the BENCH (SIP MESSAGE from the node) become real SMS of the phone: in the Telephony store,
//     with their notification, shown by any messages screen;
//   - the SMS of the SIM still arrive (SMS_DELIVER): this app stores them and notifies them, as Messages did;
//   - sending: a number of the bench (Bench.isBenchNumber, or the prefix 88) goes by the bench (SIP MESSAGE),
//     every other number by the SIM (SmsManager);
//   - SmsActivity: the conversations and their messages, the screen Android requires of a default SMS app.
// MMS are not handled (WAP_PUSH_DELIVER is received, as Android requires, and left).
// To give the SMS back to Google Messages: Settings > Apps > Default apps > SMS (button in SmsActivity).
package org.osmooperator.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.provider.Telephony
import android.telephony.SmsManager
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.linphone.core.Factory
import kotlin.concurrent.thread

object SmsBox {
    fun isDefault(ctx: Context) = BuildConfig.PROXY && Telephony.Sms.getDefaultSmsPackage(ctx) == ctx.packageName

    /** A received SMS (SIM or bench) into the phone's store, and its notification. */
    fun recu(ctx: Context, de: String, texte: String, banc: Boolean) {
        if (!isDefault(ctx)) return
        try {
            ctx.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, ContentValues().apply {
                put(Telephony.Sms.ADDRESS, de); put(Telephony.Sms.BODY, texte)
                put(Telephony.Sms.DATE, System.currentTimeMillis()); put(Telephony.Sms.READ, 0); put(Telephony.Sms.SEEN, 0)
            })
        } catch (e: Exception) { }
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("sms", "SMS", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(ctx, de.hashCode(),
            Intent(ctx, SmsActivity::class.java).putExtra("adresse", de).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, "sms")
            .setContentTitle(de + if (banc) " (banc)" else "").setContentText(texte)
            .setStyle(Notification.BigTextStyle().bigText(texte))
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(open).setAutoCancel(true).build()
        try { nm.notify(de.hashCode(), n) } catch (e: SecurityException) { }
    }

    /** Sends: by the bench (SIP MESSAGE) for its numbers, else by the SIM. -> null, or why it failed. */
    fun envoyer(ctx: Context, a: String, texte: String): String? {
        val brut = a.replace(" ", "").replace("-", "")
        val num = Bench.sansPrefixe(ctx, brut)
        val parBanc = num != brut || Bench.isBenchNumber(ctx, num)
        val r = try {
            if (parBanc) {
                val c = Bench.core ?: return "l'appli du banc n'est pas lancée"
                val dom = Bench.prefs(ctx).getString("sip_domain", "") ?: ""
                val to = Factory.instance().createAddress("sip:$num@$dom") ?: return "numéro du banc invalide"
                val room = c.getChatRoom(to) ?: return "le banc refuse ce numéro"
                room.createMessageFromUtf8(texte).send()
                null
            } else {
                @Suppress("DEPRECATION")
                val sm = if (android.os.Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
                val parts = sm.divideMessage(texte)
                if (parts.size > 1) sm.sendMultipartTextMessage(num, null, parts, null, null)
                else sm.sendTextMessage(num, null, texte, null, null)
                null
            }
        } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
        if (r == null && isDefault(ctx)) try {
            ctx.contentResolver.insert(Telephony.Sms.Sent.CONTENT_URI, ContentValues().apply {
                put(Telephony.Sms.ADDRESS, if (parBanc) num else brut); put(Telephony.Sms.BODY, texte)
                put(Telephony.Sms.DATE, System.currentTimeMillis()); put(Telephony.Sms.READ, 1)
            })
        } catch (e: Exception) { }
        return r
    }
}

/** The SMS of the SIM, when this app is the default one (only it gets SMS_DELIVER). */
class SmsDeliver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(i) ?: return
        val par = LinkedHashMap<String, StringBuilder>()
        for (m in parts) par.getOrPut(m.originatingAddress ?: "?") { StringBuilder() }.append(m.messageBody ?: "")
        for ((de, t) in par) SmsBox.recu(ctx, de, t.toString(), false)
    }
}

/** MMS: received as Android requires of a default SMS app, not handled. */
class MmsDeliver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) { }
}

/** « Reply with a message » of the call screen. */
class RepondreSms : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        val a = i?.data?.schemeSpecificPart ?: ""
        val t = i?.getStringExtra(Intent.EXTRA_TEXT) ?: ""
        if (a.isNotEmpty() && t.isNotEmpty()) thread { SmsBox.envoyer(this, a, t) }
        stopSelf(id)
        return START_NOT_STICKY
    }
}

/** The conversations (list), one conversation (with « adresse »), and the compose box (sms:/smsto: links). */
class SmsActivity : Activity() {
    private lateinit var corps: LinearLayout
    private var adresse: String? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val d = intent?.data
        adresse = intent?.getStringExtra("adresse")
            ?: d?.schemeSpecificPart?.substringBefore('?')?.replace(" ", "")?.takeIf { it.isNotEmpty() }
        val racine = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 48, 24, 24) }
        corps = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        racine.addView(ScrollView(this).apply { addView(corps) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(racine)
        // [2026-12-19] reading the phone's messages: READ_SMS (asked here), or being the default SMS app
        val manque = arrayOf(android.Manifest.permission.READ_SMS, android.Manifest.permission.SEND_SMS,
            android.Manifest.permission.RECEIVE_SMS).filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (manque.isNotEmpty() && !SmsBox.isDefault(this)) {
            corps.addView(titre("Messages"))
            corps.addView(TextView(this).apply { text = "Pour lire et envoyer les SMS, Android demande l'autorisation : touchez « Autoriser »." })
            requestPermissions(manque.toTypedArray(), 1)
            return
        }
        if (!SmsBox.isDefault(this)) racine.addView(Button(this).apply {
            text = "Recevoir les SMS du banc comme de vrais SMS : devenir l'appli SMS par défaut"; isAllCaps = false
            setOnClickListener {
                val rm = getSystemService(android.app.role.RoleManager::class.java)
                try { startActivityForResult(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_SMS), 2) }
                catch (e: Exception) { android.widget.Toast.makeText(this@SmsActivity, "Android refuse : ${e.message}", android.widget.Toast.LENGTH_LONG).show() }
            }
        }, 0)
        if (adresse == null) liste(racine) else fil(racine, adresse!!, intent?.getStringExtra("sms_body") ?: "")
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        recreate()
    }

    @Deprecated("Activity API")
    override fun onActivityResult(code: Int, res: Int, data: Intent?) {
        super.onActivityResult(code, res, data)
        if (code == 2) recreate()
    }

    private fun titre(t: String) = TextView(this).apply { text = t; textSize = 20f; setPadding(0, 0, 0, 16) }

    private fun liste(racine: LinearLayout) {
        corps.addView(titre(if (SmsBox.isDefault(this)) "Messages (SIM et banc)" else "Messages"))
        val vus = LinkedHashMap<String, String>()
        try {
            contentResolver.query(Telephony.Sms.CONTENT_URI, arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY),
                null, null, Telephony.Sms.DATE + " DESC")?.use { c ->
                while (c.moveToNext() && vus.size < 200) {
                    val a = c.getString(0) ?: continue
                    if (a !in vus) vus[a] = c.getString(1) ?: ""
                }
            }
        } catch (e: Exception) { corps.addView(TextView(this).apply { text = "Messages illisibles : ${e.message}" }) }
        for ((a, t) in vus) corps.addView(TextView(this).apply {
            text = "$a\n${t.take(80)}"; textSize = 16f; setPadding(0, 18, 0, 18)
            setOnClickListener { startActivity(Intent(this@SmsActivity, SmsActivity::class.java).putExtra("adresse", a)) }
        })
        val nouveau = EditText(this).apply { hint = "Nouveau message : numéro (banc : 3XXX, N001XX, ou 88 + numéro)"; inputType = android.text.InputType.TYPE_CLASS_PHONE }
        racine.addView(nouveau)
        racine.addView(Button(this).apply {
            text = "Écrire"; isAllCaps = false
            setOnClickListener { nouveau.text.toString().trim().takeIf { it.isNotEmpty() }?.let {
                startActivity(Intent(this@SmsActivity, SmsActivity::class.java).putExtra("adresse", it)) } }
        })
        racine.addView(Button(this).apply {
            text = "Rendre les SMS à une autre appli (applis par défaut)"; isAllCaps = false; alpha = 0.7f
            setOnClickListener { try { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) } catch (e: Exception) { } }
        })
    }

    private fun fil(racine: LinearLayout, a: String, brouillon: String) {
        corps.addView(titre(a))
        try {
            contentResolver.query(Telephony.Sms.CONTENT_URI, arrayOf(Telephony.Sms.BODY, Telephony.Sms.TYPE, Telephony.Sms.DATE),
                Telephony.Sms.ADDRESS + "=?", arrayOf(a), Telephony.Sms.DATE + " ASC")?.use { c ->
                while (c.moveToNext()) bulle(c.getString(0) ?: "", c.getInt(1) != Telephony.Sms.MESSAGE_TYPE_INBOX)
            }
            if (SmsBox.isDefault(this)) contentResolver.update(Telephony.Sms.Inbox.CONTENT_URI,
                ContentValues().apply { put(Telephony.Sms.READ, 1); put(Telephony.Sms.SEEN, 1) }, Telephony.Sms.ADDRESS + "=?", arrayOf(a))
        } catch (e: Exception) { }
        val texte = EditText(this).apply { hint = "Message"; setText(brouillon) }
        racine.addView(texte)
        racine.addView(Button(this).apply {
            text = "Envoyer"; isAllCaps = false
            setOnClickListener {
                val t = texte.text.toString()
                if (t.isEmpty()) return@setOnClickListener
                isEnabled = false
                thread {
                    val r = SmsBox.envoyer(this@SmsActivity, a, t)
                    runOnUiThread {
                        isEnabled = true
                        if (r == null) { bulle(t, true); texte.setText("") }
                        else android.widget.Toast.makeText(this@SmsActivity, "Non envoyé : $r", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        })
    }

    private fun bulle(t: String, moi: Boolean) {
        corps.addView(TextView(this).apply {
            text = t; textSize = 16f; setPadding(24, 14, 24, 14)
            setBackgroundColor(if (moi) Color.rgb(255, 122, 0) else Color.rgb(60, 60, 60))
            setTextColor(if (moi) Color.BLACK else Color.WHITE)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = if (moi) Gravity.END else Gravity.START; topMargin = 10
        })
    }
}
