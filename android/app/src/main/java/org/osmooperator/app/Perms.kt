// [2026-12-19] THE PERMISSIONS FIRST: asked at the very opening of the app (door, monitor, admin), before any
// scan, enrolment or call - otherwise what follows is refused. Only those this APK declares (banc / proxy / admin).
package org.osmooperator.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build

object Perms {
    private val TOUTES: Array<String> = arrayOf(
        Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_PHONE_NUMBERS,
        Manifest.permission.CALL_PHONE, Manifest.permission.READ_CALL_LOG, Manifest.permission.RECEIVE_SMS,
        Manifest.permission.SEND_SMS, Manifest.permission.READ_SMS, Manifest.permission.ACCESS_FINE_LOCATION
    ) + (if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()) +
        (if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyArray())

    fun manquantes(a: Activity): List<String> {
        val declarees = try {
            a.packageManager.getPackageInfo(a.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions?.toSet() ?: emptySet()
        } catch (e: Exception) { emptySet<String>() }
        return TOUTES.filter { it in declarees && a.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    }

    /** Asks Android for the missing ones, all at once (once per opening of the app). */
    @Volatile private var demande = false
    fun demander(a: Activity, code: Int = 77) {
        if (demande) return
        val m = manquantes(a)
        if (m.isEmpty()) return
        demande = true
        a.requestPermissions(m.toTypedArray(), code)
    }
}
