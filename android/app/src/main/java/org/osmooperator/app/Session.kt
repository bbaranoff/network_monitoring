// The c54x.org session of the app: c54x.org is the DEFAULT NODE. Signing in (Google, GitHub, or the e-mail
// and the password mailed at sign-up) goes through the Worker in front of c54x.org/web (c54x-auth):
//   GET  https://c54x.org/web/_auth/api/config                     {google, github, mail}
//   POST https://c54x.org/web/_auth/api/signup   {email}           {ok, email} | {ok:false, error}
//   POST https://c54x.org/web/_auth/api/login    {user, password}  {ok, session, email, expires, ...}
//   GET  https://c54x.org/web/_auth/app?provider=google|github&challenge=C   in the browser (Custom Tab), which
//        comes back to c54x://auth?code=K; then
//   POST https://c54x.org/web/_auth/api/exchange {code: K, verifier: V}  {ok, session, email, expires}
//        (C = base64url(SHA-256(V)): a code caught by another app is useless without V, which never leaves the phone)
// The session is the value of the g_s2 cookie (12 h): the monitor (the web console m.c54x.org/web/ in a WebView)
// gets it as that cookie. Kept in the app's private preferences, encrypted by a key of the Android Keystore.
// No secret of the OAuth apps is in the app: Google and GitHub stay on the Worker's side.
package org.osmooperator.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.webkit.CookieManager
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object Session {
    const val NODE = "c54x.org"
    const val SITE = "https://c54x.org"
    const val AUTH = "$SITE/web/_auth/"
    const val MONITOR = "https://m.c54x.org/web/"
    private const val KEY = "c54x_session"
    private const val UA = C54x.UA

    private fun prefs(c: Context) = c.getSharedPreferences("session", Context.MODE_PRIVATE)

    // ── the key of the Android Keystore (AES-GCM), never exported ─────────────
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return g.generateKey()
    }

    /** Sealed by the key of the Keystore (the SIP password of the c54x.org telephone uses it too). */
    fun seal(text: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(c.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    fun open(box: String): String? = try {
        val (iv, ct) = box.split(":", limit = 2)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        String(c.doFinal(Base64.decode(ct, Base64.NO_WRAP)))
    } catch (e: Exception) { null }

    // ── the session ───────────────────────────────────────────────────────────
    // v0.23 - TWO ACCOUNTS AT ONCE: a slot names the session: "" (the app's account, as before) or "b" (the second
    // account of the split Téléphone screen, « Deux comptes »), each sealed under its own key of these preferences.
    private fun slotKey(slot: String) = if (slot.isEmpty()) "g_s2" else "g_s2_$slot"

    /** The value of g_s2 (address|expiry|signature), or null when there is none or it is over. */
    fun value(c: Context, slot: String = ""): String? {
        val v = prefs(c).getString(slotKey(slot), null)?.let { open(it) } ?: return null
        val exp = v.split("|").getOrNull(1)?.toLongOrNull() ?: return null
        return if (exp > System.currentTimeMillis() + 60_000) v else null
    }

    fun valid(c: Context, slot: String = "") = value(c, slot) != null
    fun email(c: Context, slot: String = ""): String = value(c, slot)?.substringBefore('|') ?: ""
    fun expires(c: Context, slot: String = ""): Long = value(c, slot)?.split("|")?.getOrNull(1)?.toLongOrNull() ?: 0L

    fun save(c: Context, d: JSONObject, slot: String = ""): Boolean {
        val v = d.optString("session")
        if (v.split("|").size != 3) return false
        if (slot.isNotEmpty()) { prefs(c).edit().putString(slotKey(slot), seal(v)).apply(); return true }
        prefs(c).edit().putString("g_s2", seal(v)).putBoolean("nouveau", d.optBoolean("nouveau", false)).apply()
        c.getSharedPreferences("compte", Context.MODE_PRIVATE).edit().putBoolean("sans_compte", false)
            .putString("c54x_login", v.substringBefore('|')).apply()
        return true
    }

    fun clear(c: Context, slot: String = "") {
        if (slot.isNotEmpty()) { prefs(c).edit().remove(slotKey(slot)).apply(); return }
        prefs(c).edit().remove("g_s2").remove("nouveau").apply()
        try { CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush() } catch (e: Exception) { }
    }

    /** The session as the cookie of the console, for the WebView (c54x.org and m.c54x.org). */
    fun applyCookie(c: Context) {
        val v = value(c) ?: return
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        val age = ((expires(c) - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
        cm.setCookie(SITE, "g_s2=$v; Domain=c54x.org; Path=/web; Max-Age=$age; Secure; HttpOnly")
        cm.setCookie("https://m.c54x.org", "g_s2=$v; Domain=c54x.org; Path=/web; Max-Age=$age; Secure; HttpOnly")
        // the marker of the site (no secret, as the Worker sets it): the menu of every c54x.org page in the app shows
        // « signed in » (web console, 📱 QR appli, sign out) instead of « sign in / sign up »
        cm.setCookie(SITE, "c54x_in=1; Domain=c54x.org; Path=/; Max-Age=$age; Secure; SameSite=Lax")
        cm.flush()
    }

    /** The slot the sign-in screen saves into: asked by MainActivity, kept across the browser's round trip
     *  (Google / GitHub) for 15 minutes; "" by default. */
    fun setLoginSlot(c: Context, slot: String) =
        prefs(c).edit().putString("login_slot", slot).putLong("login_slot_at", System.currentTimeMillis()).apply()

    fun loginSlot(c: Context): String {
        val p = prefs(c)
        return if (System.currentTimeMillis() - p.getLong("login_slot_at", 0) < 15 * 60_000) p.getString("login_slot", "") ?: "" else ""
    }

    // ── PKCE for Google / GitHub ──────────────────────────────────────────────
    private fun b64u(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    /** A new verifier, kept until the browser comes back; its challenge goes in the URL. */
    fun newChallenge(c: Context): String {
        val v = b64u(ByteArray(32).also { SecureRandom().nextBytes(it) })
        prefs(c).edit().putString("verifier", v).putLong("verifier_at", System.currentTimeMillis()).apply()
        return b64u(MessageDigest.getInstance("SHA-256").digest(v.toByteArray()))
    }

    fun takeVerifier(c: Context): String? {
        val p = prefs(c)
        val v = p.getString("verifier", null)
        val fresh = System.currentTimeMillis() - p.getLong("verifier_at", 0) < 15 * 60_000
        p.edit().remove("verifier").remove("verifier_at").apply()
        return if (fresh) v else null
    }

    // ── the Worker's JSON ─────────────────────────────────────────────────────
    /** Status and body of a call to _auth/api/... (off the main thread). */
    fun api(path: String, body: JSONObject? = null): Pair<Int, JSONObject> {
        val c = URL(AUTH + path).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 20000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept", "application/json")
        if (body != null) {
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
        val j = try { JSONObject(text) } catch (e: Exception) { JSONObject().put("ok", false) }
        return Pair(code, j)
    }

    /** Signing out on c54x.org too (the console stops the visitor's mobile); off the main thread,
     *  with the value taken before clear(), which the caller does on the main thread. */
    fun signOutRemote(v: String?) {
        if (v != null) try {
            val h = URL(AUTH + "signout").openConnection() as HttpURLConnection
            h.instanceFollowRedirects = false; h.connectTimeout = 8000; h.readTimeout = 8000
            h.setRequestProperty("User-Agent", UA); h.setRequestProperty("Cookie", "g_s2=$v")
            h.responseCode
        } catch (e: Exception) { }
    }
}
