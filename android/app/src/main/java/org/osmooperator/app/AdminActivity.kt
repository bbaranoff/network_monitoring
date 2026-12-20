// « MES NŒUDS » (2026-12-19, APK « admin » only: declared in src/admin/AndroidManifest.xml).
//
// The interconnection of the nodes of their administrator. The console of each node (osmo-web, administrator only)
// shows an ADMIN QR code: osmo://noeud?h=<its addresses, comma>&j=<its secret jeton>&n=<name>. Scanned here, the node
// is kept (the jeton sealed by the Keystore). On the app port of each node (8081, LAN or WireGuard tunnel):
//   GET  /admin/etat     -> {nom, wan: its 10.99.0.x or null, hub: true for the WAN hub}
//   GET  /admin/code     -> the hub's turning code {code, reste, hub: "https://c54x.org"}
//   POST /admin/agreger  {code, hub} -> the node runs osmo-agreger: it joins the WAN
// « Interconnecter » asks the hub for the code, then each node not yet in the WAN joins it.
// [2026-12-20] ALL BY WIREGUARD: the hub's admin QR code also puts the phone in the tunnel (its code, Wan.rejoindre);
// a node's 10.99.0.x (/admin/etat « wan ») is kept with its addresses and tried first while the tunnel is up, so the
// app talks to the nodes - and has them join each other - through the WAN, not over their public or local address.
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
    private lateinit var btnScan: Button

    data class Noeud(val nom: String, var adresses: List<String>, val jeton: String) {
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
            text = "1. Ouvre la page web de ton premier banc, connecté en admin : la boîte « 🛡 QR admin ». Scanne-la.\n" +
                "2. « ➕ Connecter un autre banc » : scanne le QR admin de la page web de l'autre banc ; il est relié au premier.\n" +
                "3. ✕ sur un banc relié : la liaison est défaite.\n" +
                "Les liaisons passent par le hub (c54x.org) : son QR admin doit être l'un des deux. Le QR admin du hub met aussi le téléphone dans le tunnel WireGuard : les bancs sont ensuite joints par le WAN (10.99.0.x)."
            textSize = 14f; setPadding(0, 12, 0, 12)
        })
        // [2026-12-19] the first bench, then « connect another bench »: each by the admin QR code of its web page
        btnScan = bouton("") { scanner() }
        racine.addView(btnScan)
        racine.addView(bouton("↻ Actualiser") { actualiser() })
        racine.addView(bouton("📱 Ouvrir le moniteur (banc, proxy)") {
            startActivity(Intent(this, MainActivity::class.java))
        })
        etat = TextView(this).apply { textSize = 14f; setPadding(0, 16, 0, 8); setTextIsSelectable(true) }
        racine.addView(etat)
        liste = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        racine.addView(liste)
        setContentView(ScrollView(this).apply { addView(racine) })
        Perms.demander(this)
        charger()
        intent?.data?.let { apresScan(it.toString()) }
        actualiser()
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        i.data?.let { apresScan(it.toString()) }
    }

    @Deprecated("Activity result API not used in this app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == Wan.DEMANDE_VPN)
            if (resultCode == RESULT_OK) Wan.monter(this) { etat.text = it } else etat.text = "VPN refusé : pas de tunnel WAN."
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

    private fun ajouter(lien: String): Boolean {
        val u = try { Uri.parse(lien.trim()) } catch (e: Exception) { null }
        val j = u?.getQueryParameter("j") ?: ""
        // the addresses: public (https://name/banc), WireGuard (10.99.0.x), local - tried in that order
        val h = (u?.getQueryParameter("h") ?: "").split(',').map { it.trim() }
            .filter { Regex("^(https://[A-Za-z0-9.-]+(:\\d+)?(/[A-Za-z0-9_-]+)?|[A-Za-z0-9.:-]+)$").matches(it) }
        if (u == null || u.scheme != "osmo" || u.host != "noeud" || j.length < 32 || h.isEmpty()) {
            etat.text = "Ce QR code n'est pas un QR admin de banc (sa page web, en admin : « 🛡 QR admin »)."
            return false
        }
        val nom = u.getQueryParameter("n")?.takeIf { it.isNotEmpty() } ?: h[0]
        noeuds.removeAll { it.nom == nom || it.adresses.any { a -> a in h } }
        noeuds += Noeud(nom, h, j)
        garder()
        etat.text = "✓ Inscrit en admin sur le banc « $nom »."
        return true
    }

    /** An admin QR code scanned (or opened): the bench is kept; a second one is linked at once; and the QR admin of the
     *  hub (c54x.org) also gives the phone its WireGuard (2026-12-20): with the admin jeton the app asks the hub for its
     *  turning code (/admin/code), then joins the WAN like the osmo://wan QR code (Wan.rejoindre). */
    private fun apresScan(t: String) {
        if (!ajouter(t)) return actualiser()
        val n = noeuds.last()
        if (noeuds.size >= 2) interconnecter() else actualiser()
        if (Wan.configure(this) && !Wan.estClient(this)) return tunnelAvec(JSONObject()) { etat.text = it }
        thread {
            val (c, d) = try { appel(n, "/admin/code") } catch (e: Exception) { return@thread }
            if (c != 200 || !Regex("\\d{6}").matches(d.optString("code"))) return@thread    // not the hub: no tunnel from this one
            tunnelAvec(d) { etat.text = it }
        }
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
                    } else apresScan(t)
                }
                .addOnFailureListener { e -> etat.text = "Lecteur de QR code indisponible : ${e.message}" }
        } catch (e: Exception) { etat.text = "Lecteur de QR code indisponible : ${e.message}" }
    }

    // ── talking to a node (its app port 8081, each of its addresses in turn) ──
    private fun appel(n: Noeud, chemin: String, corps: JSONObject? = null, attente: Int = 8000): Pair<Int, JSONObject> {
        var derniere: Exception? = null
        // [2026-12-20] through WireGuard first: with the app's tunnel up, the node's 10.99.0.x before anything else
        val wg = if (Wan.etat == com.wireguard.android.backend.Tunnel.State.UP) n.adresses.filter { it.startsWith("10.99.") } else emptyList()
        val essais = (wg + listOfNotNull(n.joignable) + n.adresses).distinct()
        for (a in essais) {
            try {
                val base = if (a.startsWith("https://")) a else "http://${if (a.contains(':')) a else "$a:8081"}"
                val c = URL("$base$chemin").openConnection() as HttpURLConnection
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

    /** A node in the WAN: its 10.99.0.x is kept among its addresses, so the app reaches it through the tunnel. */
    @Synchronized private fun retenirWg(n: Noeud, etat: JSONObject) {
        val wan = if (etat.isNull("wan")) "" else etat.optString("wan").substringBefore('/')
        if (!Regex("^10\\.99\\.0\\.\\d{1,3}$").matches(wan) || wan in n.adresses) return
        n.adresses = listOf(wan) + n.adresses
        runOnUiThread { garder() }
    }

    /** No tunnel on the phone yet: the hub's code (just asked) gives it, like the osmo://wan QR code. */
    private fun tunnelAvec(code: JSONObject, dire: (String) -> Unit) {
        // a client's tunnel (c54x.org account) is replaced by the admin's, which reaches every bench
        if (Wan.estClient(this) && code.has("code")) Wan.oublier(this)
        if (Wan.configure(this)) {
            if (Wan.etat != com.wireguard.android.backend.Tunnel.State.UP) runOnUiThread { Wan.monter(this, dire) }
            return
        }
        val hub = code.optString("hub", "https://c54x.org").removePrefix("https://").removePrefix("http://").substringBefore('/')
        runOnUiThread { Wan.rejoindre(this, "osmo://wan?c=${code.optString("code")}&h=$hub", dire) }
    }

    private fun actualiser() {
        dessiner()
        for (n in noeuds) thread {
            n.info = try {
                val (c, d) = appel(n, "/admin/etat")
                if (c == 200) d.also { retenirWg(n, it) } else JSONObject().put("erreur", d.optString("erreur", "HTTP $c"))
            } catch (e: Exception) { JSONObject().put("erreur", "injoignable (${n.adresses.joinToString()})") }
            runOnUiThread { dessiner() }
        }
    }

    private fun dessiner() {
        liste.removeAllViews()
        // the button only once inscribed as administrator on two benches at least
        btnScan.text = if (noeuds.isEmpty()) "📷 Scanner le QR admin du premier banc (sa page web)"
            else "➕ Connecter un autre banc (scanner le QR admin de sa page web)"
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
            val ligne = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 10, 0, 10) }
            ligne.addView(TextView(this).apply {
                text = "n${b.optInt("n")} ${b.optString("nom")} · ${b.optString("adresse")}\nindicatif ${b.optString("indicatif")} · mobiles ${b.optString("numeros")} · $co · $ac"
                textSize = 15f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val n = b.optInt("n")
            // [2026-12-20] 🔓 / 🔒: this bench open or not to the clients of c54x.org (their tunnel, the hub's firewall)
            if (n >= 2) ligne.addView(Button(this).apply {
                val ouvert = b.optBoolean("ouvert")
                text = if (ouvert) "🔓" else "🔒"; isAllCaps = false
                contentDescription = if (ouvert) "ouvert aux clients" else "fermé aux clients"
                setOnClickListener { ouvrir(n, !ouvert) }
            })
            if (n >= 2) ligne.addView(Button(this).apply {
                text = "✕"; isAllCaps = false
                setOnClickListener { oublierLiaison(n, "n$n ${b.optString("nom")} (indicatif ${b.optString("indicatif")})") }
            })
            liste.addView(ligne)
        }
    }

    /** 🔓/🔒: opens or closes bench n to the clients of c54x.org (the hub: /admin/ouvrir, its firewall). */
    private fun ouvrir(n: Int, ouvert: Boolean) {
        val hub = noeuds.firstOrNull { it.info?.optBoolean("hub") == true } ?: return
        etat.text = if (ouvert) "Ouverture du banc n$n aux clients…" else "Fermeture du banc n$n aux clients…"
        thread {
            val t = try {
                val (c, d) = appel(hub, "/admin/ouvrir", JSONObject().put("n", n).put("ouvert", ouvert), 20000)
                if (c == 200 && d.optBoolean("ok"))
                    if (ouvert) "🔓 Banc n$n ouvert : les clients de c54x.org le joignent par leur tunnel (en utilisateurs)."
                    else "🔒 Banc n$n fermé aux clients : ils n'ont plus que c54x.org."
                else "✗ ${d.optString("erreur", "HTTP $c")}"
            } catch (e: Exception) { "✗ hub injoignable : ${e.message}" }
            runOnUiThread { etat.text = t; actualiser() }
        }
    }

    /** ✕: the hub undoes the link of bench n (its tunnel peer, its trunks); asked first. */
    private fun oublierLiaison(n: Int, quoi: String) {
        val hub = noeuds.firstOrNull { it.info?.optBoolean("hub") == true } ?: return
        android.app.AlertDialog.Builder(this).setTitle("Défaire la liaison ?")
            .setMessage("Le banc $quoi ne sera plus relié au WAN (le hub retire son tunnel et ses lignes d'appel). " +
                "Pour le relier de nouveau : « Connecter un autre banc » et son QR admin.")
            .setPositiveButton("Défaire") { _, _ ->
                etat.text = "Retrait du banc n$n…"
                thread {
                    val t = try {
                        val (c, d) = appel(hub, "/admin/retirer", JSONObject().put("n", n), 40000)
                        if (c == 200 && d.optBoolean("ok"))
                            "✓ Liaison du banc n$n défaite." + if (d.optBoolean("lignes_a_la_main"))
                                " (Des lignes écrites à la main pour lui restent dans la configuration Asterisk du hub.)" else ""
                        else "✗ ${d.optString("erreur", "HTTP $c")}"
                    } catch (e: Exception) { "✗ hub injoignable : ${e.message}" }
                    runOnUiThread { etat.text = t; actualiser() }
                }
            }
            .setNegativeButton("Annuler", null).show()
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
                tunnelAvec(code) { dire(it) }                // the phone in the tunnel too, to reach the nodes by WireGuard
                val faire = noeuds.filter { it !== hub && it.info?.has("erreur") == false && it.info?.isNull("wan") == true }
                for (n in noeuds) if (n !== hub && !faire.contains(n))
                    dire("${n.nom} : " + if (n.info?.has("erreur") == true) "injoignable, passé" else "déjà dans le WAN")
                for (n in faire) {
                    dire("${n.nom} : agrégation…")
                    val (r, d) = try { appel(n, "/admin/agreger", JSONObject().put("code", code.getString("code"))
                        .put("hub", code.optString("hub", "https://c54x.org")), 200000) }
                        catch (e: Exception) { -1 to JSONObject().put("erreur", e.message ?: "injoignable") }
                    if (r == 200 && d.optBoolean("ok")) {
                        d.optJSONObject("etat")?.let { retenirWg(n, it) }
                        dire("✓ ${n.nom} dans le WAN (WireGuard) : ${d.optJSONObject("etat")?.optString("wan")}")
                    }
                    else dire("✗ ${n.nom} : ${d.optString("erreur").ifEmpty { d.optString("sortie").takeLast(300) }}")
                }
                if (faire.isEmpty()) dire("Rien à faire : tous les nœuds joignables sont déjà dans le WAN.")
            } catch (e: Exception) { dire("Erreur : ${e.message}") }
            runOnUiThread { actualiser() }
        }
    }
}
