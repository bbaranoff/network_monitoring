// THE WIREGUARD OF THE APP (2026-12-19): the phone in the tunnel of the WAN (10.99.0.0/24), configured by a QR code.
//
// The admin console of the hub (c54x.org/web, « Agréger un nœud au WAN ») shows a QR code:
//     osmo://wan?c=<code of 6 digits, turns every 5 min>&h=<the hub, c54x.org>
// Scanning it: the app makes ITS key pair here (the private key never leaves the phone, sealed by the Keystore),
// sends the public half with the code to https://<h>/noeud/telephone (osmo-agregation on the hub), and gets
// 10.99.0.N (N >= 10), the hub's key and endpoint. The tunnel is then brought up by the official WireGuard
// library (GoBackend, a VpnService: Android asks the user once). Only 10.99.0.0/24 goes in the tunnel; the rest of
// the phone's traffic does not change. The nodes are then reachable at their 10.99.0.x (10.99.0.2 = the bench).
//
// [2026-12-20] THE CLIENT OF c54x.org (signed in, no QR code): the app asks the hub's console for its tunnel with its
// session (POST m.c54x.org/web/api/wan {cle, nom}); the hub gives an address of 10.99.0.128..254. Such a client
// reaches nothing through it by default; only the benches the administrator of c54x.org opened (« Mes nœuds », 🔓)
// let it in, as a user (spectra, bench, enrolment, SIP). Signing out forgets this tunnel.
package org.osmooperator.app

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.net.VpnService
import android.os.Build
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import com.wireguard.config.Interface
import com.wireguard.config.Peer
import com.wireguard.crypto.Key
import com.wireguard.crypto.KeyPair
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object Wan {
    const val DEMANDE_VPN = 8
    private var backend: GoBackend? = null
    @Volatile var etat: Tunnel.State = Tunnel.State.DOWN

    private val tunnel = object : Tunnel {
        override fun getName() = "banc"
        override fun onStateChange(s: Tunnel.State) { etat = s }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("compte", Context.MODE_PRIVATE)
    fun configure(ctx: Context) = prefs(ctx).contains("wan_adresse")
    fun adresse(ctx: Context) = prefs(ctx).getString("wan_adresse", "") ?: ""
    fun estLienWan(u: Uri?) = u != null && u.scheme == "osmo" && u.host == "wan"
    /** The tunnel was given to a client of c54x.org (not by the admin's code). */
    fun estClient(ctx: Context) = prefs(ctx).getBoolean("wan_client", false)
    /** The benches the administrator opened to the clients, as the hub said: « n3 10.99.0.3, ... ». */
    fun ouverts(ctx: Context) = prefs(ctx).getString("wan_ouverts", "") ?: ""

    /** A signed-in client of c54x.org: its tunnel, asked with the session (off the main thread). null: done; else why not. */
    fun client(ctx: Context): String? {
        if (!Session.valid(ctx)) return "pas connecté à c54x.org"
        return try {
            val kp = KeyPair()
            val r = C54x.call(ctx, "wan", JSONObject().put("cle", kp.publicKey.toBase64())
                .put("nom", "${Build.MANUFACTURER} ${Build.MODEL}".take(40)), 20000)
            val d = r.json
            if (!r.ok || d == null || !d.optBoolean("ok")) return "WAN : " + r.why()
            val ouv = d.optJSONArray("noeuds")
            val liste = (0 until (ouv?.length() ?: 0)).joinToString(", ") {
                val o = ouv!!.getJSONObject(it); "n${o.optInt("n")} ${o.optString("adresse")}" }
            prefs(ctx).edit()
                .putString("wan_cle_box", Session.seal(kp.privateKey.toBase64()))
                .putString("wan_adresse", d.getString("adresse"))
                .putString("wan_hub_cle", d.getString("hub_cle"))
                .putString("wan_endpoint", d.getString("endpoint"))
                .putString("wan_reseau", d.optString("reseau", "10.99.0.0/24"))
                .putBoolean("wan_client", true)
                .putString("wan_ouverts", liste)
                .apply()
            null
        } catch (e: Exception) { "WAN : ${e.message ?: e.javaClass.simpleName}" }
    }

    /** The QR code osmo://wan: the key pair, the hub's answer, then the tunnel. dire: one line for the user (UI thread). */
    fun rejoindre(act: Activity, lien: String, dire: (String) -> Unit) {
        val u = try { Uri.parse(lien.trim()) } catch (e: Exception) { null }
        val code = u?.getQueryParameter("c") ?: ""
        val hub = (u?.getQueryParameter("h") ?: "").filter { it.isLetterOrDigit() || it in ".:-" }
        if (!estLienWan(u) || !Regex("\\d{6}").matches(code) || hub.isEmpty())
            return dire("Ce QR code n'est pas celui du WAN (console du hub, « Agréger un nœud au WAN »).")
        dire("WAN : inscription auprès de $hub…")
        thread {
            val r = try {
                val kp = KeyPair()
                val c = URL("https://$hub/noeud/telephone").openConnection() as HttpURLConnection
                c.connectTimeout = 10000; c.readTimeout = 30000
                c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use {
                    it.write(JSONObject().put("code", code).put("cle", kp.publicKey.toBase64())
                        .put("nom", "${Build.MANUFACTURER} ${Build.MODEL}".take(40)).toString().toByteArray())
                }
                val s = if (c.responseCode in 200..299) c.inputStream else c.errorStream
                val d = JSONObject(s?.bufferedReader()?.readText() ?: "{}")
                if (!d.optBoolean("ok")) "Le hub a refusé : ${d.optString("erreur").ifEmpty { "HTTP ${c.responseCode}" }}"
                else {
                    prefs(act).edit()
                        .putString("wan_cle_box", Session.seal(kp.privateKey.toBase64()))
                        .putString("wan_adresse", d.getString("adresse"))
                        .putString("wan_hub_cle", d.getString("hub_cle"))
                        .putString("wan_endpoint", d.getString("endpoint"))
                        .putString("wan_reseau", d.optString("reseau", "10.99.0.0/24"))
                        .putBoolean("wan_client", false).remove("wan_ouverts")
                        .apply()
                    null
                }
            } catch (e: Exception) {
                "Hub injoignable : ${e.message ?: e.javaClass.simpleName}"
            }
            act.runOnUiThread {
                if (r != null) dire(r) else { dire("WAN : adresse ${adresse(act)} reçue, montée du tunnel…"); monter(act, dire) }
            }
        }
    }

    /** Brings the tunnel up (asks Android once for the VPN, DEMANDE_VPN comes back to the activity). */
    fun monter(act: Activity, dire: (String) -> Unit = {}) {
        if (!configure(act)) return
        val demande = VpnService.prepare(act)
        if (demande != null) {
            dire("Android demande l'autorisation du VPN : touchez OK (seul le réseau 10.99.0.x passe par le tunnel).")
            try { act.startActivityForResult(demande, DEMANDE_VPN) } catch (e: Exception) { dire("VPN refusé : ${e.message}") }
            return
        }
        val app = act.applicationContext
        thread {
            val r = try {
                val p = prefs(app)
                val priv = Session.open(p.getString("wan_cle_box", "") ?: "") ?: throw IllegalStateException("clé du tunnel illisible")
                val cfg = Config.Builder()
                    .setInterface(Interface.Builder()
                        .parsePrivateKey(Key.fromBase64(priv).toBase64())
                        .parseAddresses(p.getString("wan_adresse", "") + "/32")
                        .build())
                    .addPeer(Peer.Builder()
                        .parsePublicKey(p.getString("wan_hub_cle", ""))
                        .parseEndpoint(p.getString("wan_endpoint", ""))
                        .parseAllowedIPs(p.getString("wan_reseau", "10.99.0.0/24"))
                        .parsePersistentKeepalive("25")
                        .build())
                    .build()
                val b = backend ?: GoBackend(app).also { backend = it }
                b.setState(tunnel, Tunnel.State.UP, cfg)
                null
            } catch (e: Exception) {
                "Tunnel WAN : ${e.message ?: e.javaClass.simpleName}"
            }
            act.runOnUiThread { dire(r ?: "✓ Tunnel WAN monté : ${adresse(app)} (les nœuds en 10.99.0.x, le banc en 10.99.0.2)") }
        }
    }

    fun descendre(ctx: Context) {
        val b = backend ?: return
        thread { try { b.setState(tunnel, Tunnel.State.DOWN, null) } catch (e: Exception) { } }
    }

    fun oublier(ctx: Context) {
        descendre(ctx)
        prefs(ctx).edit().remove("wan_cle_box").remove("wan_adresse").remove("wan_hub_cle").remove("wan_endpoint")
            .remove("wan_reseau").remove("wan_client").remove("wan_ouverts").apply()
    }
}
