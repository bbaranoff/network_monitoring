// THE DOOR OF THE APP: c54x.org, the default node. At start, without a session, this screen comes first:
// « Continuer avec Google », « Continuer avec GitHub » (in the phone's browser, a Custom Tab: Google refuses
// sign-ins in an embedded WebView), or the e-mail and the password mailed at sign-up; and « Créer un compte »,
// which asks the Worker (c54x-auth) directly for that mail. Signed in, the monitor opens (MainActivity).
// Links that land here:
//   c54x://auth?code=K[&nouveau=1]             back from Google / GitHub (see Session.kt)
//   c54x://login?u=<login>                     the login filled in (never the password)
//   https://c54x.org/app/login?u=<login>       the same, App Link: the QR code of the sign-up on c54x.org
//   https://c54x.org/app/login?jeton=J         App Link: the QR code of the signed-in console (« rejoindre le nœud
//   c54x://login?jeton=J                       depuis l'appli »): J (one use, 2 minutes) is sent to the Worker
//                                              (POST _auth/api/jeton), which answers the session of the same user
// « Scanner le QR code de la console » reads that QR code with Google's code scanner (no camera permission).
// « Entrer en visiteur » skips it: c54x.org read only (spectra, frames, logs), as the site's own visitor. A node of
// the LAN / WireGuard is for the administrator of c54x.org only, once signed in (MainActivity, C54x.lanNode).
package org.osmooperator.app

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import org.json.JSONObject
import kotlin.concurrent.thread

class LoginActivity : Activity() {
    private var dark = false
    private lateinit var note: TextView
    private lateinit var email: EditText
    private lateinit var password: EditText
    private lateinit var signupEmail: EditText
    private lateinit var paneSignin: LinearLayout
    private lateinit var paneSignup: LinearLayout
    private lateinit var signupTitle: TextView
    private lateinit var signupText: TextView
    private lateinit var btnSignup: Button
    private lateinit var btnGoogle: Button
    private lateinit var btnGithub: Button
    private lateinit var btnLogin: Button
    private lateinit var btnScan: Button
    private var forgot = false
    private var mailOpen = true
    private var busy = false

    private val ORANGE = Color.rgb(255, 122, 0)

    override fun onCreate(savedInstanceState: Bundle?) {
        val prefs = getSharedPreferences("compte", MODE_PRIVATE)
        val th = prefs.getInt("theme", 0).let { if (it == 3) 1 else it }
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        dark = th == 1 || (th == 2 && night)
        setTheme(if (dark) R.style.Telco else R.style.TelcoLight)
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(CoverDrawable(BitmapFactory.decodeResource(resources,
            if (dark) R.drawable.fond_sombre else R.drawable.fond_clair)))
        setContentView(build())
        email.setText(prefs.getString("c54x_login", "") ?: "")
        config()
        if (savedInstanceState == null) Perms.demander(this)   // [2026-12-19] the permissions first, then the rest
        if (savedInstanceState == null) handle(intent)      // not again on a rotation: a jeton or a code serves once
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    // ── the screen ────────────────────────────────────────────────────────────
    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()
    private val fg get() = if (dark) Color.rgb(241, 245, 255) else Color.rgb(31, 31, 31)

    private fun pill(fill: Int, stroke: Int = 0): RippleDrawable {
        val shape = GradientDrawable().apply {
            cornerRadius = dp(24f).toFloat(); setColor(fill)
            if (stroke != 0) setStroke(dp(1f), stroke)
        }
        return RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 122, 0)), shape, null)
    }

    private fun bigButton(label: String, fill: Int, text: Int, icon: Int = 0, stroke: Int = 0) = Button(this).apply {
        this.text = label; isAllCaps = false; textSize = 16f; setTextColor(text)
        typeface = Typeface.DEFAULT_BOLD
        background = pill(fill, stroke)
        minHeight = dp(52f); stateListAnimator = null
        setPadding(dp(18f), 0, dp(18f), 0)
        if (icon != 0) {
            val d = getDrawable(icon)!!.mutate(); d.setBounds(0, 0, dp(20f), dp(20f))
            setCompoundDrawablesRelative(d, null, null, null); compoundDrawablePadding = dp(12f)
        }
        gravity = Gravity.CENTER
    }

    private fun field(hint: String, type: Int) = EditText(this).apply {
        this.hint = hint; inputType = type; textSize = 16f; isSingleLine = true
        setTextColor(fg); setHintTextColor(if (dark) Color.rgb(160, 172, 200) else Color.rgb(110, 110, 110))
        background = GradientDrawable().apply {
            cornerRadius = dp(14f).toFloat()
            setColor(if (dark) Color.argb(120, 8, 20, 42) else Color.argb(200, 255, 255, 255))
            setStroke(dp(1f), Color.argb(140, 255, 122, 0))
        }
        setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
    }

    private fun link(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 15f; setTextColor(if (dark) Color.rgb(255, 179, 122) else Color.rgb(216, 95, 0))
        setPadding(dp(4f), dp(10f), dp(4f), dp(10f)); setOnClickListener { onClick() }
    }

    private fun label(t: String, size: Float = 15f, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(fg); if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun LinearLayout.add(v: View, top: Float = 10f) {
        addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) })
    }

    private fun build(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22f), dp(24f), dp(22f), dp(22f))
            background = GradientDrawable().apply {
                cornerRadius = dp(28f).toFloat()
                setColor(if (dark) Color.argb(200, 13, 28, 51) else Color.argb(225, 255, 246, 239))
            }
            elevation = dp(6f).toFloat()
        }
        card.addView(TextView(this).apply {
            text = "c54x.org"; textSize = 36f; typeface = Typeface.DEFAULT_BOLD; setTextColor(ORANGE)
        })
        // the default node, put forward
        val badge = TextView(this).apply {
            text = "★  nœud par défaut"; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
            setPadding(dp(12f), dp(4f), dp(12f), dp(4f))
            background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(ORANGE) }
        }
        card.addView(badge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })
        card.add(label("Le moniteur du banc GSM de c54x.org : connecte-toi, il s'ouvre.", 15f), 12f)
        note = TextView(this).apply {
            textSize = 15f; setTextColor(fg); visibility = View.GONE
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(Color.argb(50, 255, 122, 0)) }
        }
        card.add(note, 14f)

        // [2026-12-17] FIRST: the QR code of c54x.org (signed in on the site: menu « 📱 QR appli », or the console's
        // « Rejoindre le nœud »): open the app, « Scanner », that's all: the same account, nothing to type.
        btnScan = bigButton("📷 Scanner un QR code (c54x.org ou ton nœud)", ORANGE, Color.rgb(17, 17, 17), 0, ORANGE)
        btnScan.setOnClickListener { scan() }
        card.add(btnScan, 18f)
        card.add(label("Le QR de c54x.org (menu « 📱 QR appli ») ou celui de la console de n'importe quel nœud (« Rejoindre ce nœud », sur http://IP-du-nœud:8080) : scanne-le, c'est tout.", 13f).apply { alpha = 0.8f }, 6f)
        // [2026-12-19] OR its node by hand, from the first screen: IP, identifiant, mot de passe
        card.add(bigButton("🖧 Mon nœud : IP, identifiant, mot de passe", Color.TRANSPARENT, fg, 0, ORANGE).apply { setOnClickListener { ownNode() } }, 12f)

        btnGoogle = bigButton("Continuer avec Google", Color.WHITE, Color.rgb(31, 31, 31), R.drawable.logo_google, Color.rgb(218, 220, 224))
        btnGoogle.setOnClickListener { oauth("google") }
        card.add(btnGoogle, 18f)
        btnGithub = bigButton("Continuer avec GitHub", Color.rgb(36, 41, 47), Color.WHITE, R.drawable.logo_github)
        btnGithub.setOnClickListener { oauth("github") }
        card.add(btnGithub)

        // e-mail and password
        paneSignin = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        paneSignin.add(label("ou avec l'identifiant et le mot de passe reçus par mail :", 14f).apply { alpha = 0.85f }, 18f)
        email = field("identifiant (ton adresse e-mail)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        paneSignin.add(email)
        password = field("mot de passe", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD).apply {
            imeOptions = EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { login(); true } else false }
        }
        paneSignin.add(password)
        btnLogin = bigButton("Se connecter", ORANGE, Color.WHITE, R.drawable.logo_mail)
        btnLogin.setOnClickListener { login() }
        paneSignin.add(btnLogin, 14f)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(link("Créer un compte") { mode(signup = true, lost = false) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(link("Mot de passe oublié ?") { mode(signup = true, lost = true) }.apply { gravity = Gravity.END },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        paneSignin.add(row, 4f)
        card.add(paneSignin, 0f)

        // sign-up (and password forgotten): the address only, the Worker mails the login and a password
        paneSignup = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        signupTitle = label("Créer un compte", 20f, true)
        paneSignup.add(signupTitle, 20f)
        signupText = label("", 14f).apply { alpha = 0.9f }
        paneSignup.add(signupText, 6f)
        signupEmail = field("ton adresse e-mail", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS).apply {
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_SEND) { signup(); true } else false }
        }
        paneSignup.add(signupEmail, 12f)
        btnSignup = bigButton("Recevoir mon identifiant", ORANGE, Color.WHITE, R.drawable.logo_mail)
        btnSignup.setOnClickListener { signup() }
        paneSignup.add(btnSignup, 14f)
        paneSignup.add(link("J'ai déjà un compte : me connecter") { mode(signup = false, lost = false) }, 4f)
        card.add(paneSignup, 0f)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(18f), dp(28f), dp(18f), dp(28f))
        }
        root.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.add(link("Entrer en visiteur, sans compte : c54x.org en lecture seule (spectres, trames, journaux)") { withoutAccount() }.apply {
            gravity = Gravity.CENTER; textSize = 14f
            setShadowLayer(6f, 0f, 0f, if (dark) Color.BLACK else Color.WHITE)
        }, 14f)
        // [2026-12-19] its own node, without a c54x.org account: an IP (LAN, WireGuard) and the app opens on it
        root.add(link("Mon nœud : entrer son IP (réseau local, WireGuard), sans compte c54x.org") { ownNode() }.apply {
            gravity = Gravity.CENTER; textSize = 14f
            setShadowLayer(6f, 0f, 0f, if (dark) Color.BLACK else Color.WHITE)
        }, 6f)
        return ScrollView(this).apply {
            isFillViewport = true; fitsSystemWindows = true
            addView(root)
        }
    }

    private fun mode(signup: Boolean, lost: Boolean) {
        forgot = lost
        paneSignin.visibility = if (signup) View.GONE else View.VISIBLE
        paneSignup.visibility = if (signup) View.VISIBLE else View.GONE
        signupTitle.text = if (lost) "Mot de passe oublié" else "Créer un compte"
        signupText.text = if (lost) "Donne l'adresse de ton compte : un nouveau mot de passe t'est envoyé par mail. " +
            "Celui que tu as reste bon tant que le nouveau n'a pas servi."
        else "Une adresse e-mail suffit : c54x.org t'envoie par mail ton identifiant et un mot de passe, " +
            "gratuitement. Avec le compte, un mobile émulé (MS) t'est offert : sa SIM et son numéro sur le réseau.\n" +
            "Google ou GitHub (ci-dessus) créent aussi le compte, en un geste."
        btnSignup.text = if (!mailOpen) "Bientôt ouvert" else if (lost) "Recevoir un nouveau mot de passe" else "Recevoir mon identifiant"
        if (signup && signupEmail.text.isBlank()) signupEmail.setText(email.text)
        say("")
    }

    private fun say(t: String) {
        note.text = t
        note.visibility = if (t.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun busy(on: Boolean) {
        busy = on
        listOf(btnGoogle, btnLogin, btnSignup, btnScan).forEach { it.isEnabled = !on; it.alpha = if (on) 0.6f else 1f }
        btnGithub.isEnabled = !on && btnGithub.tag != "off"
    }

    // ── the Worker ────────────────────────────────────────────────────────────
    private fun call(path: String, body: JSONObject?, done: (Int, JSONObject?) -> Unit) {
        thread {
            val r = try { Session.api(path, body) } catch (e: Exception) { Pair(-1, null) }
            runOnUiThread { if (!isDestroyed) done(r.first, r.second) }
        }
    }

    /** Which ways in are open: GitHub and the mail only when the Worker has them. */
    private fun config() {
        call("api/config", null) { code, d ->
            if (code != 200 || d == null) return@call
            if (!d.optBoolean("github", true)) {
                btnGithub.tag = "off"; btnGithub.isEnabled = false; btnGithub.alpha = 0.5f
                btnGithub.text = "GitHub (bientôt)"
            }
            mailOpen = d.optBoolean("mail", true)
            if (!mailOpen) btnSignup.text = "Bientôt ouvert"
        }
    }

    private fun oauth(provider: String) {
        if (busy) return
        val ch = Session.newChallenge(this)
        val uri = Uri.parse(Session.AUTH + "app?provider=$provider&challenge=$ch")
        // a Custom Tab without the androidx library: the extras of the protocol, the browser does the rest
        val i = Intent(Intent.ACTION_VIEW, uri)
            .putExtras(Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })
            .putExtra("android.support.customtabs.extra.TOOLBAR_COLOR", ORANGE)
            .putExtra("android.support.customtabs.extra.TITLE_VISIBILITY", 1)
        try { startActivity(i) } catch (e: Exception) { say("Aucun navigateur pour la connexion $provider.") }
        say("Connexion ${if (provider == "google") "Google" else "GitHub"} dans le navigateur… elle revient ici d'elle-même.")
    }

    private fun login() {
        if (busy) return
        val u = email.text.toString().trim()
        val p = password.text.toString()
        if (u.isEmpty() || p.isEmpty()) return say("Il faut l'identifiant et le mot de passe (reçus par mail).")
        busy(true); say("Connexion…")
        call("api/login", JSONObject().put("user", u).put("password", p)) { code, d ->
            busy(false)
            if (code == 200 && d != null && d.optBoolean("ok") && Session.save(this, d)) {
                password.setText("")
                return@call done(d.optString("numero"))
            }
            say(when (code) {
                401 -> "Identifiant ou mot de passe incorrect."
                429 -> "Trop d'essais : attends un quart d'heure."
                -1 -> "c54x.org ne répond pas : vérifie la connexion Internet."
                else -> "La connexion a échoué ($code)."
            })
        }
    }

    private fun signup() {
        if (busy) return
        val e = signupEmail.text.toString().trim().lowercase()
        if (!Regex("^[^\\s@]+@[^\\s@]+\\.[a-z0-9-]{2,}$").matches(e)) return say("Cette adresse e-mail ne semble pas valide.")
        busy(true); say("Envoi…")
        val lost = forgot
        call("api/signup", JSONObject().put("email", e)) { code, d ->
            busy(false)
            if (code == 200 && d != null && d.optBoolean("ok")) {
                mode(signup = false, lost = false)
                email.setText(e); password.setText(""); password.requestFocus()
                getSharedPreferences("compte", MODE_PRIVATE).edit().putString("c54x_login", e).apply()
                return@call say("✉  ${if (lost) "Un nouveau mot de passe" else "Ton identifiant et ton mot de passe"} " +
                    "${if (lost) "a été envoyé" else "ont été envoyés"} à $e (regarde aussi dans les spams). " +
                    "Saisis le mot de passe ci-dessous : il est valable tout de suite.")
            }
            say(when (code) {
                400 -> "Cette adresse n'est pas acceptée."
                429 -> "Trop de mails demandés : réessaie dans un quart d'heure."
                502 -> "Le mail n'a pas pu partir. Réessaie plus tard, ou utilise Google."
                503 -> "L'inscription par mail ouvre très bientôt : en attendant, Google ou GitHub."
                -1 -> "c54x.org ne répond pas : vérifie la connexion Internet."
                else -> "L'inscription a échoué ($code)."
            })
        }
    }

    // ── the QR code of the console ────────────────────────────────────────────
    private fun scan() {
        if (busy) return
        val opts = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        try {
            GmsBarcodeScanning.getClient(this, opts).startScan()
                .addOnSuccessListener { b ->
                    val u = try { Uri.parse((b.rawValue ?: "").trim()) } catch (e: Exception) { null }
                    val ours = u != null && ((u.scheme == "https" && u.host == Session.NODE && u.path?.startsWith("/app/login") == true) ||
                        (u.scheme == "c54x" && u.host == "login") || (u.scheme == "osmo" && (u.host == "inscription" || u.host == "wan")))
                    if (ours) handle(Intent(Intent.ACTION_VIEW, u))
                    else say("Ce QR code n'est ni celui de c54x.org (menu « 📱 QR appli ») ni une invitation d'un nœud (« Rejoindre ce nœud » de sa console).")
                }
                .addOnFailureListener { e -> say("Lecteur de QR code indisponible : ${e.message ?: e.javaClass.simpleName}. " +
                    "L'appareil photo du téléphone ouvre aussi le QR code de la console dans l'appli.") }
        } catch (e: Exception) {
            say("Lecteur de QR code indisponible : ${e.message ?: e.javaClass.simpleName}. " +
                "L'appareil photo du téléphone ouvre aussi le QR code de la console dans l'appli.")
        }
    }

    /** The jeton of the console's QR code: one use, 2 minutes; the Worker answers the session of that user. */
    private fun jeton(j: String) {
        if (!Regex("^[A-Za-z0-9_-]{32}$").matches(j)) return say("Ce QR code n'est pas valide : affiches-en un nouveau dans la console.")
        busy(true); say("Connexion à c54x.org…")
        call("api/jeton", JSONObject().put("jeton", j)) { c, d ->
            busy(false)
            if (c == 200 && d != null && d.optBoolean("ok") && Session.save(this, d)) {
                Toast.makeText(this, "Connecté à c54x.org", Toast.LENGTH_SHORT).show()
                return@call done("")
            }
            say(when (c) {
                400 -> "Ce QR code a expiré ou a déjà servi : affiches-en un nouveau dans la console (il vaut 2 minutes)."
                429 -> "Trop d'essais : attends un quart d'heure."
                -1 -> "c54x.org ne répond pas : vérifie la connexion Internet."
                else -> "La connexion a échoué ($c)."
            })
        }
    }

    // ── the links ─────────────────────────────────────────────────────────────
    private fun handle(i: Intent?) {
        val u = i?.data ?: return
        // [2026-12-19] an invitation of a node (its QR code): that node becomes the app's, without a c54x.org
        // account; MainActivity enrols at once (prefs « invitation », useInvitation)
        // [2026-12-19] the QR code of the WAN (osmo://wan): the built-in WireGuard, set up by MainActivity (Wan.kt)
        if (Wan.estLienWan(u)) {
            getSharedPreferences("compte", MODE_PRIVATE).edit().putString("wan_lien", u.toString()).apply()
            return withoutAccount()
        }
        if (u.scheme == "osmo" && u.host == "inscription") {
            val noeud = u.getQueryParameter("noeud")?.trim() ?: ""
            if (noeud.isEmpty() || u.getQueryParameter("code").isNullOrEmpty()) return say("Cette invitation n'a pas d'adresse de nœud ou de code.")
            val p = getSharedPreferences("compte", MODE_PRIVATE)
            // [2026-12-19] the same link handed again by Android (an invitation serves once): the app, as it is
            if (u.getQueryParameter("code") in (p.getStringSet("invitations_faites", emptySet()) ?: emptySet())) return withoutAccount()
            p.edit().putString("node", noeud).putString("invitation", u.toString()).apply()
            return withoutAccount()
        }
        val isLogin = (u.scheme == "c54x" && u.host == "login") ||
            (u.scheme == "https" && u.host == Session.NODE && u.path?.startsWith("/app/login") == true)
        if (isLogin) u.getQueryParameter("jeton")?.let { return jeton(it.trim()) }
        when {
            u.scheme == "c54x" && u.host == "auth" -> {
                val code = u.getQueryParameter("code") ?: return
                val v = Session.takeVerifier(this) ?: return say("Connexion expirée : recommence.")
                busy(true); say("Connexion…")
                call("api/exchange", JSONObject().put("code", code).put("verifier", v)) { c, d ->
                    busy(false)
                    if (c == 200 && d != null && d.optBoolean("ok") && Session.save(this, d)) done("")
                    else say(if (c == -1) "c54x.org ne répond pas." else "Connexion expirée : recommence.")
                }
            }
            (u.scheme == "c54x" && u.host == "login") || (u.scheme == "https" && u.path?.startsWith("/app/login") == true) -> {
                val login = u.getQueryParameter("u")?.trim()?.take(254) ?: ""
                mode(signup = false, lost = false)
                if (login.isNotEmpty()) {
                    email.setText(login); password.setText(""); password.requestFocus()
                    say("Identifiant : $login\nSaisis le mot de passe reçu par mail.")
                }
            }
        }
    }

    private fun done(numero: String) {
        val m = Intent(this, MainActivity::class.java).putExtra("moniteur", true)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (numero.isNotEmpty()) m.putExtra("numero", numero)
        startActivity(m)
        finish()
    }

    /** The node typed here (« 192.168.1.20 », « 10.99.0.2 », a name): kept as the node of the app (C54x.lanNode),
     *  then the app opens on it without a c54x.org account - the node has its own enrolment. */
    private fun ownNode() {
        val prefs = getSharedPreferences("compte", MODE_PRIVATE)
        val field = EditText(this).apply {
            hint = "192.168.1.20"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(); setText(prefs.getString("node", "")?.takeIf { it != Session.NODE } ?: "")
        }
        val ident = EditText(this).apply { hint = "identifiant (ex. 3004 ou 200101)"; inputType = InputType.TYPE_CLASS_TEXT; setSingleLine() }
        val mdp = EditText(this).apply { hint = "mot de passe"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; setSingleLine() }
        android.app.AlertDialog.Builder(this)
            .setTitle("L'adresse de ton nœud")
            .setMessage("L'IP (ou le nom) de la machine du banc, sur ton réseau local ou en WireGuard (10.99.0.x). " +
                "Avec l'identifiant et le mot de passe SIP de ton compte sur ce nœud, l'appli s'y inscrit tout de suite ; " +
                "sans eux, elle ouvre le nœud en lecture (spectre, trames).")
            .setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(20f), dp(8f), dp(20f), 0); addView(field)
                addView(ident); addView(mdp)
            })
            .setPositiveButton("Ouvrir") { _, _ ->
                val h = field.text.toString().trim().replace(Regex("^[a-z]+://"), "").substringBefore('/').substringBefore(':')
                if (h.isEmpty()) {
                    Toast.makeText(this, "Une adresse, par exemple 192.168.1.20", Toast.LENGTH_LONG).show()
                } else {
                    val e = prefs.edit().putString("node", h)
                    val u = ident.text.toString().trim()
                    if (u.isNotEmpty()) e.putString("direct_user", u).putString("direct_mdp", Session.seal(mdp.text.toString()))
                    e.apply()
                    withoutAccount()
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun withoutAccount() {
        getSharedPreferences("compte", MODE_PRIVATE).edit().putBoolean("sans_compte", true).apply()
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }
}
