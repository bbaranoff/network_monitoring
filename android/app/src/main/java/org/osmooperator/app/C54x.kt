// c54x.org AS THE NODE: what the app read over http://<node>:PORT on a LAN node, it reads on c54x.org from
// the API of the web console (osmo-web, behind the Worker c54x-auth), with the session of the app:
//   GET  https://m.c54x.org/web/api/spectres    {"sources": {...}, "psd": {"dl": PSD, "ul": PSD}}
//        PSD = {"label", "arfcn", "mhz", "rate", "freqs" (kHz around the carrier), "psd" (dB)} | {"error", "label"}
//   GET  .../api/etat         {"etapes": [{id, nom, pid}], "coeur": [{nom, proc, vty, vivant}], "banc": {quoi, en_cours,
//                              sortie}, "visiteur", "anonyme", ...}   visiteur == false: an ADMINISTRATOR of the bench
//   GET  .../api/journaux     [{i, inst, groupe, nom, absent}]     GET .../api/journal?i=I   {"texte", "source"}
//   GET  .../api/evenements   the frames, as Server-Sent Events ({"type":"packet","data":{...}}, the dashboard's format)
//   POST .../api/vty {port, cmd} {"texte"}   POST .../api/banc {action}   (the administrator; « show ... » for the others)
//   POST .../api/sip {}       HIS SIP account (v0.17, « two sign-ins in one »): {ok, msisdn, sip_user, sip_password,
//                              sip_domain, sip_port, sip_transport: "tls", srtp: true}; 404: no telephone on this node
// The cookie: g_s2 (the session) and g_vis=1 (the read-only visitor of the Worker, no secret in it): without an
// account, or with a session the Worker no longer takes, the reads above still pass.
package org.osmooperator.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object C54x {
    const val WEB = "https://m.c54x.org/web/"
    const val API = WEB + "api/"
    const val UA = "NetworkMonitor-Android/0.23.0"

    class Reply(val code: Int, val text: String) {
        val json: JSONObject? get() = try { JSONObject(text) } catch (e: Exception) { null }
        val array: JSONArray? get() = try { JSONArray(text) } catch (e: Exception) { null }
        /** The Worker sends to its door (302) or says 401: a sign-in is needed for this one. */
        val signIn get() = code == 401 || code in 300..399
        val ok get() = code in 200..299
        fun why(): String = json?.optString("erreur")?.takeIf { it.isNotEmpty() && it != "null" }
            ?: if (signIn) "c54x.org demande la connexion" else if (code == 403) "réservé à l'administrateur du banc"
            else "c54x.org répond HTTP $code"
    }

    /** slot: the session of the app ("") or the second account of « Deux comptes » ("b"), see Session. */
    fun cookie(c: Context, slot: String = ""): String = Session.value(c, slot)?.let { "g_s2=$it; g_vis=1" } ?: "g_vis=1"

    /** GET (body null) or POST on the console's API; off the main thread. */
    fun call(c: Context, path: String, body: JSONObject? = null, timeout: Int = 8000, slot: String = ""): Reply {
        val h = URL(API + path).openConnection() as HttpURLConnection
        h.instanceFollowRedirects = false
        h.connectTimeout = timeout; h.readTimeout = timeout
        h.setRequestProperty("User-Agent", UA)
        h.setRequestProperty("Accept", "application/json")
        h.setRequestProperty("Cookie", cookie(c, slot))
        if (body != null) {
            h.requestMethod = "POST"; h.doOutput = true
            h.setRequestProperty("Content-Type", "application/json")
            h.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = h.responseCode
        val text = try { (if (code in 200..299) h.inputStream else h.errorStream)?.bufferedReader()?.readText() ?: "" } catch (e: Exception) { "" }
        return Reply(code, text)
    }

    // ── the administrator: the only one who may point the app at a LAN / WireGuard node ──────────
    private fun prefs(c: Context) = c.getSharedPreferences("compte", Context.MODE_PRIVATE)

    /** Asks c54x.org who the session is (api/etat: visiteur false = administrator) and keeps the answer.
     *  null: no answer (the last one is kept). Off the main thread. */
    fun refreshAdmin(c: Context): Boolean? {
        if (!Session.valid(c)) { setAdmin(c, false); return false }
        return try {
            val r = call(c, "etat")
            val d = r.json
            if (!r.ok || d == null) null else {
                val a = !d.optBoolean("visiteur", true) && !d.optBoolean("anonyme", true)
                setAdmin(c, a); a
            }
        } catch (e: Exception) { null }
    }

    fun setAdmin(c: Context, a: Boolean) = prefs(c).edit().putBoolean("c54x_admin", a).apply()

    fun admin(c: Context) = prefs(c).getBoolean("c54x_admin", false) && Session.valid(c)

    /** The LAN / WireGuard node, for an administrator who typed one; null: the node is c54x.org.
     *  A UI gate only: a LAN node keeps its own access rules. */
    fun lanNode(c: Context): String? {
        val n = prefs(c).getString("node", "")?.trim() ?: ""
        return if (n.isNotEmpty() && n != Session.NODE && admin(c)) n else null
    }

    // ── the telephone (v0.17): the same sign-in gives the SIP account ──────────────────────────────
    /** Asks c54x.org for the SIP account of the session (POST api/sip) and keeps it in « compte » under the keys of
     *  the enrolment (sip_user, sip_domain...), the password sealed by the Keystore (sip_password_box) and
     *  c54x_tel = true. Never over an account of a LAN node (enrolment, direct account). Off the main thread.
     *  true: a new or changed account (to register); false: nothing new; null: c54x.org has no telephone
     *  (404, older osmo-web: the app keeps its behaviour) or does not answer. */
    fun tel(c: Context): Boolean? {
        val p = prefs(c)
        if (!Session.valid(c) || (p.contains("sip_user") && !p.getBoolean("c54x_tel", false))) return null
        val r = try { call(c, "sip", org.json.JSONObject(), 10000) } catch (e: Exception) { return null }
        val d = r.json
        if (!r.ok || d == null || !d.optBoolean("ok") || d.optString("sip_user").isEmpty()) return null
        val user = d.optString("sip_user")
        val domain = d.optString("sip_domain", Session.NODE)
        val port = d.optInt("sip_port", 5061)
        val transport = d.optString("sip_transport", "tls")
        val pw = d.optString("sip_password")
        val same = p.getBoolean("c54x_tel", false) && p.getString("sip_user", "") == user &&
            p.getString("sip_domain", "") == domain && p.getInt("sip_port", 0) == port &&
            p.getString("sip_transport", "") == transport && telPassword(c) == pw
        if (same) return false
        p.edit().putBoolean("c54x_tel", true)
            .putString("msisdn", d.optString("msisdn", user)).putString("sip_user", user)
            .putString("sip_password_box", Session.seal(pw)).remove("sip_password")
            .putString("sip_domain", domain).putInt("sip_port", port).putString("sip_transport", transport)
            .putBoolean("sip_srtp", d.optBoolean("srtp", false)).apply()
        return true
    }

    /** The SIP password: sealed (the c54x.org telephone) or as an enrolment of a LAN node kept it. */
    fun telPassword(c: Context): String {
        val p = prefs(c)
        return p.getString("sip_password_box", null)?.let { Session.open(it) } ?: p.getString("sip_password", "") ?: ""
    }

    /** Signing out of c54x.org: its telephone goes too (an account of a LAN node stays). */
    fun telForget(c: Context): Boolean {
        val p = prefs(c)
        if (!p.getBoolean("c54x_tel", false)) return false
        p.edit().remove("c54x_tel").remove("msisdn").remove("sip_user").remove("sip_password_box").remove("sip_password")
            .remove("sip_domain").remove("sip_port").remove("sip_transport").remove("sip_srtp").apply()
        return true
    }
}
