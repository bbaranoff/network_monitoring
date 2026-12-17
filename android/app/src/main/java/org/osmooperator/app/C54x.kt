// c54x.org AS THE NODE: what the app read over http://<node>:PORT on a LAN node, it reads on c54x.org from
// the API of the web console (osmo-web, behind the Worker c54x-auth), with the session of the app:
//   GET  https://m.c54x.org/web/api/spectres    {"sources": {...}, "psd": {"dl": PSD, "ul": PSD}}
//        PSD = {"label", "arfcn", "mhz", "rate", "freqs" (kHz around the carrier), "psd" (dB)} | {"error", "label"}
//   GET  .../api/etat         {"etapes": [{id, nom, pid}], "coeur": [{nom, proc, vty, vivant}], "banc": {quoi, en_cours,
//                              sortie}, "visiteur", "anonyme", ...}   visiteur == false: an ADMINISTRATOR of the bench
//   GET  .../api/journaux     [{i, inst, groupe, nom, absent}]     GET .../api/journal?i=I   {"texte", "source"}
//   GET  .../api/evenements   the frames, as Server-Sent Events ({"type":"packet","data":{...}}, the dashboard's format)
//   POST .../api/vty {port, cmd} {"texte"}   POST .../api/banc {action}   (the administrator; « show ... » for the others)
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
    const val UA = "NetworkMonitor-Android/0.14.0"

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

    fun cookie(c: Context): String = Session.value(c)?.let { "g_s2=$it; g_vis=1" } ?: "g_vis=1"

    /** GET (body null) or POST on the console's API; off the main thread. */
    fun call(c: Context, path: String, body: JSONObject? = null, timeout: Int = 8000): Reply {
        val h = URL(API + path).openConnection() as HttpURLConnection
        h.instanceFollowRedirects = false
        h.connectTimeout = timeout; h.readTimeout = timeout
        h.setRequestProperty("User-Agent", UA)
        h.setRequestProperty("Accept", "application/json")
        h.setRequestProperty("Cookie", cookie(c))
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
}
