// THE APP INSTALLS THE PROXY ITSELF (2026-12-19): no « restricted settings ».
//
// Android 13+ blocks some settings (notification access, SMS…) for an APK opened from a downloaded file (browser,
// file manager). An APK installed by an app through PackageInstaller sessions - the way stores install - is not
// blocked. So: the app downloads https://c54x.org/apk/network-monitor-proxy-<version>.apk (version.json) and installs
// it over itself (same applicationId and key: the account is kept; the proxy's versionCode is the banc's + 1).
// Android asks twice: « allow this source » (once), then « update? ».
package org.osmooperator.app

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import org.json.JSONObject
import java.net.URL
import kotlin.concurrent.thread

object Installeur {
    const val SITE = "https://c54x.org"

    fun installerProxy(act: Activity, dire: (String) -> Unit) {
        if (!act.packageManager.canRequestPackageInstalls()) {
            dire("Android demande d'autoriser Network Monitor à installer des applis : activez, puis revenez et retouchez le bouton.")
            try { act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}"))) } catch (e: Exception) { }
            return
        }
        dire("Téléchargement de l'APK proxy…")
        val app = act.applicationContext
        thread {
            val r = try {
                val v = JSONObject(URL("$SITE/apk/version.json").readText()).getString("version")
                // the APK « admin » reinstalls itself (it has everything); the others install the proxy
                val url = "$SITE/apk/network-monitor-${if (BuildConfig.ADMIN) "admin" else "proxy"}-$v.apk"
                val pi = app.packageManager.packageInstaller
                val p = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                p.setAppPackageName(app.packageName)
                if (android.os.Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                val id = pi.createSession(p)
                pi.openSession(id).use { s ->
                    val c = URL(url).openConnection(); c.connectTimeout = 15000; c.readTimeout = 60000
                    val n = c.contentLengthLong
                    c.getInputStream().use { inp -> s.openWrite("proxy.apk", 0, n).use { out ->
                        val buf = ByteArray(1 shl 16); var tot = 0L; var dernier = -1L
                        while (true) {
                            val k = inp.read(buf); if (k < 0) break
                            out.write(buf, 0, k); tot += k
                            val pc = if (n > 0) tot * 100 / n else -1
                            if (pc / 10 != dernier) { dernier = pc / 10; act.runOnUiThread { dire("Téléchargement de l'APK proxy $v : $pc %") } }
                        }
                        s.fsync(out)
                    } }
                    val retour = PendingIntent.getBroadcast(app, id, Intent(app, InstallRetour::class.java),
                        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    s.commit(retour.intentSender)
                }
                "Installation de la version proxy $v : confirmez « Mettre à jour » (si Play Protect intervient : « Installer quand même »)."
            } catch (e: Exception) { "Installation impossible : ${e.message ?: e.javaClass.simpleName}" }
            act.runOnUiThread { dire(r) }
        }
    }
}

/** The answer of the installer: the confirmation screen to show, or the end. */
class InstallRetour : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val c = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                ctx.startActivity(c.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> android.widget.Toast.makeText(ctx, "Installation : " + (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "échec"),
                android.widget.Toast.LENGTH_LONG).show()
        }
    }
}
