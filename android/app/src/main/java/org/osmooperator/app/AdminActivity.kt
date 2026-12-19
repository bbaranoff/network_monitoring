// « MES NŒUDS » (2026-12-19, APK « admin » only: declared in src/admin/AndroidManifest.xml).
//
// The interconnection of the nodes of their administrator. The console of each node (osmo-web, administrator only)
// shows an ADMIN QR code: osmo://noeud?h=<its addresses, comma>&j=<its secret jeton>&n=<name>. Scanned here, the node
// is kept (the jeton sealed by the Keystore). On the app port of each node (8081, LAN or WireGuard tunnel):
//   GET  /admin/etat     -> {nom, wan: its 10.99.0.x or null, hub: true for the WAN hub}
//   GET  /admin/code     -> the hub's turning code {code, reste, hub: "https://c54x.org"}
//   POST /admin/agreger  {code, hub} -> the node runs osmo-agreger: it joins the WAN
// « Interconnecter » asks the hub for the code, then each node not yet in the WAN joins it.
package org.osmooperator.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class AdminActivity : Activity() {
    private lateinit var liste: LinearLayout
    private lateinit var etat: TextView
    private lateinit var btnInterco: Button

    data class Noeud(val nom: String, val adresses: List<String>, val jeton: String) {
        @Volatile var info: JSONObject? = null
        @Volatile var joignable: String? = null
    }

    private val noeuds = mutableListOf<Noeud>()
    private fun prefs() = getSharedPreferences("admin", Context.MODE_PRIVATE)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val racine = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 64, 32, 32) }
        racine.addView(TextView(this).apply { text = "Mes nœuds"; textSize = 26f; setTextColor(Color.rgb(255, 122, 0)) })
        racine.addView(TextView(this).apply {
            text = "1. Inscris-toi en admin sur un banc : scanne son QR admin (sa console, « 🛡 QR admin »).\n" +
                "2. Inscris-toi sur un autre banc avec SON QR admin (par exemple c54x.org/web, le hub).\n" +
                "3. « Interconnecter » apparaît : les bancs sont reliés par le WAN (WireGuard + appels entre eux).\n" +
                "L'un des bancs doit être le hub (c54x.org). Le téléphone doit joindre chaque banc : même réseau local, ou le tunnel de l'appli."
            textSize = 14f; setPadding(0, 12, 0, 12)
        })
        racine.addView(bouton("📷 Scanner un QR admin (inscription admin sur un banc)") { scanner() })
        btnInterco = bouton("🔗 Interconnecter les bancs") { interconnecter() }
        racine.addView(btnInterco)
        racine.addView(bouton("↻ Actualiser") { actualiser() })
        racine.addView(bouton("📱 Ouvrir le moniteur (banc, proxy)") {
            startActivity(Intent(this, MainActivity::class.java))
        })
        etat = TextView(this).apply { textSize = 14f; setPadding(0, 16, 0, 8); setTextIsSelectable(true) }
        racine.addView(etat)
        liste = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        racine.addView(liste)
        setContentView(ScrollView(this).apply { addView(racine) })
        charger()
        intent?.data?.let { ajouter(it.toString()) }
        actualiser()
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        i.data?.let { ajouter(it.toString()); actualiser() }
    }

    private fun bouton(t: String, f: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; setOnClickListener { f() }
    }

    // ── the nodes kept ──
    private fun charger() {
        noeuds.clear()
        val a = try { JSONArray(prefs().getString("noeuds", "[]")) } catch (e: Exception) { JSONArray() }
        for (k in 0 until a.length()) {
            val o = a.getJSONObject(k)
            val j = Session.open(o.optString("j")) ?: continue
            val h = o.optJSONArray("h") ?: continue
            noeuds += Noeud(o.optString("n"), (0 until h.length()).map { h.getString(it) }, j)
        }
    }

    private fun garder() {
        val a = JSONArray()
        for (n in noeuds) a.put(JSONObject().put("n", n.nom).put("h", JSONArray(n.adresses)).put("j", Session.seal(n.jeton)))
        prefs().edit().putString("noeuds", a.toString()).apply()
    }

    private fun ajouter(lien: String) {
        val u = try { Uri.parse(lien.trim()) } catch (e: Exception) { null }
        val j = u?.getQueryParameter("j") ?: ""
        val h = (u?.getQueryParameter("h") ?: "").split(',').map { it.trim() }.filter { Regex("^[A-Za-z0-9.:-]+$").matches(it) }
        if (u == null || u.scheme != "osmo" || u.host != "noeud" || j.length < 32 || h.isEmpty()) {
            etat.text = "Ce QR code n'est pas un QR admin de nœud (console du nœud, « 🛡 QR admin »)."
            return
        }
        val nom = u.getQueryParameter("n")?.takeIf { it.isNotEmpty() } ?: h[0]
        noeuds.removeAll { it.nom == nom || it.adresses.any { a -> a in h } }
        noeuds += Noeud(nom, h, j)
        garder()
        etat.text = "✓ Inscrit en admin sur le banc « $nom »."
    }

    private fun scanner() {
        val opts = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        try {
            GmsBarcodeScanning.getClient(this, opts).startScan()
                .addOnSuccessListener { b ->
                    val t = b.rawValue ?: ""
                    val u = try { Uri.parse(t.trim()) } catch (e: Exception) { null }
                    if (Wan.estLienWan(u)) {
                        // the WAN QR code here too: the app's own tunnel, to reach the nodes
                        Wan.rejoindre(this, t) { etat.text = it }
                    } else { ajouter(t); actualiser() }
                }
                .addOnFailureListener { e -> etat.text = "Lecteur de QR code indisponible : ${e.message}" }
        } catch (e: Exception) { etat.text = "Lecteur de QR code indisponible : ${e.message}" }
    }

    // ── talking to a node (its app port 8081, each of its addresses in turn) ──
    private fun appel(n: Noeud, chemin: String, corps: JSONObject? = null, attente: Int = 8000): Pair<Int, JSONObject> {
        var derniere: Exception? = null
        val essais = listOfNotNull(n.joignable) + n.adresses.filter { it != n.joignable }
        for (a in essais) {
            try {
                val c = URL("http://${if (a.contains(':')) a else "$a:8081"}$chemin").openConnection() as HttpURLConnection
                c.connectTimeout = 4000; c.readTimeout = attente
                c.setRequestProperty("X-Jeton-Admin", n.jeton)
                if (corps != null) {
                    c.requestMethod = "POST"; c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(corps.toString().toByteArray()) }
                }
                val code = c.responseCode
                val t = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: "{}"
                n.joignable = a
                return code to (try { JSONObject(t) } catch (e: Exception) { JSONObject().put("erreur", t.take(200)) })
            } catch (e: Exception) { derniere = e }
        }
        throw derniere ?: IllegalStateException("aucune adresse")
    }

    private fun actualiser() {
        dessiner()
        for (n in noeuds) thread {
            n.info = try {
                val (c, d) = appel(n, "/admin/etat")
                if (c == 200) d else JSONObject().put("erreur", d.optString("erreur", "HTTP $c"))
            } catch (e: Exception) { JSONObject().put("erreur", "injoignable (${n.adresses.joinToString()})") }
            runOnUiThread { dessiner() }
        }
    }

    private fun dessiner() {
        liste.removeAllViews()
        // the button only once inscribed as administrator on two benches at least
        btnInterco.visibility = if (noeuds.size >= 2) android.view.View.VISIBLE else android.view.View.GONE
        liste.addView(TextView(this).apply {
            text = when (noeuds.size) {
                0 -> "Inscrit en admin sur aucun banc : scanne un QR admin."
                1 -> "Inscrit en admin sur 1 banc. Scanne le QR admin d'un deuxième banc pour pouvoir les interconnecter."
                else -> "Inscrit en admin sur ${noeuds.size} bancs :"
            }
            textSize = 15f; setPadding(0, 8, 0, 4)
        })
        for (n in noeuds) {
            val i = n.info
            fun actif(v: Any?) = when (v) { true -> "✓ actif"; false -> "✗ arrêté"; "partiel" -> "◐ partiel"; else -> "actif ?" }
            val ligne = when {
                i == null -> "…"
                i.has("erreur") -> "✗ non connecté : " + i.optString("erreur")
                else -> "✓ connecté · ${actif(i.opt("actif"))}" +
                    (if (i.isNull("indicatif")) "" else " · indicatif ${i.optString("indicatif")} · mobiles ${i.optString("numeros")}") + "\n" +
                    when { i.optBoolean("hub") -> "★ hub du WAN (${i.optString("wan")})"; !i.isNull("wan") -> "dans le WAN : ${i.optString("wan")}"; else -> "○ hors WAN" }
            }
            liste.addView(TextView(this).apply {
                text = "${n.nom}\n$ligne"; textSize = 16f; setPadding(0, 18, 0, 18)
                setOnLongClickListener {
                    android.app.AlertDialog.Builder(this@AdminActivity).setTitle("Oublier ${n.nom} ?")
                        .setPositiveButton("Oublier") { _, _ -> noeuds.remove(n); garder(); dessiner() }
                        .setNegativeButton("Annuler", null).show()
                    true
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        // the hub knows every bench of the WAN: connected (tunnel) and active
        val bancs = noeuds.firstNotNullOfOrNull { it.info?.optJSONArray("bancs") } ?: return
        liste.addView(TextView(this).apply { text = "Tous les bancs du WAN (vus par le hub)"; textSize = 18f; setPadding(0, 24, 0, 8) })
        for (k in 0 until bancs.length()) {
            val b = bancs.getJSONObject(k)
            val co = if (b.isNull("contact")) "✗ jamais connecté" else b.getInt("contact").let {
                if (it == 0) "hub" else if (it < 180) "✓ connecté" else "✗ déconnecté (${it / 60} min)" }
            val ac = when (b.opt("actif")) { true -> "✓ actif"; false -> "✗ arrêté"; "partiel" -> "◐ partiel"; else -> "actif ?" }
            liste.addView(TextView(this).apply {
                text = "n${b.optInt("n")} ${b.optString("nom")} · ${b.optString("adresse")}\nindicatif ${b.optString("indicatif")} · mobiles ${b.optString("numeros")} · $co · $ac"
                textSize = 15f; setPadding(0, 10, 0, 10)
            })
        }
    }

    private fun interconnecter() {
        etat.text = "Interconnexion…"
        thread {
            val journal = StringBuilder()
            fun dire(t: String) { journal.append(t).append('\n'); runOnUiThread { etat.text = journal.toString() } }
            try {
                for (n in noeuds) if (n.info == null || n.info!!.has("erreur"))
                    n.info = try { appel(n, "/admin/etat").second } catch (e: Exception) { JSONObject().put("erreur", "injoignable") }
                val hub = noeuds.firstOrNull { it.info?.optBoolean("hub") == true }
                    ?: return@thread dire("Pas de hub parmi tes nœuds : scanne le QR admin du hub (c54x.org/web, « 🛡 QR admin »).")
                val (c, code) = appel(hub, "/admin/code")
                if (c != 200 || !Regex("\\d{6}").matches(code.optString("code")))
                    return@thread dire("Le hub ne donne pas son code : ${code.optString("erreur", "HTTP $c")}")
                dire("Code du hub ${hub.nom} reçu.")
                val faire = noeuds.filter { it !== hub && it.info?.has("erreur") == false && it.info?.isNull("wan") == true }
                for (n in noeuds) if (n !== hub && !faire.contains(n))
                    dire("${n.nom} : " + if (n.info?.has("erreur") == true) "injoignable, passé" else "déjà dans le WAN")
                for (n in faire) {
                    dire("${n.nom} : agrégation…")
                    val (r, d) = try { appel(n, "/admin/agreger", JSONObject().put("code", code.getString("code"))
                        .put("hub", code.optString("hub", "https://c54x.org")), 200000) }
                        catch (e: Exception) { -1 to JSONObject().put("erreur", e.message ?: "injoignable") }
                    if (r == 200 && d.optBoolean("ok")) dire("✓ ${n.nom} dans le WAN : ${d.optJSONObject("etat")?.optString("wan")}")
                    else dire("✗ ${n.nom} : ${d.optString("erreur").ifEmpty { d.optString("sortie").takeLast(300) }}")
                }
                if (faire.isEmpty()) dire("Rien à faire : tous les nœuds joignables sont déjà dans le WAN.")
            } catch (e: Exception) { dire("Erreur : ${e.message}") }
            runOnUiThread { actualiser() }
        }
    }
}
