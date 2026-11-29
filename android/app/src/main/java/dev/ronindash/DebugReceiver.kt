package dev.ronindash

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo

/**
 * Bench testing from a computer over USB. Only adb (the shell user holds android.permission.DUMP) can send it, and it
 * does nothing in a release build.
 *   adb shell am broadcast -n dev.ronindash/.DebugReceiver --ei bright 10
 *   adb shell am broadcast -n dev.ronindash/.DebugReceiver --es hex "5A F1 0A 00 …"   (plain 20-byte frame)
 *   adb shell am broadcast -n dev.ronindash/.DebugReceiver --ez status true
 *   adb shell am broadcast -n dev.ronindash/.DebugReceiver --es replay /sdcard/Download/frames_ride3a.csv --ef from 195 --ef to 400
 *   adb shell am broadcast -n dev.ronindash/.DebugReceiver --ez replayStop true
 *   adb shell am broadcast -n dev.ronindash/.DebugReceiver --es navTitle "300 m" --es navText "Turn left onto 100 Feet Rd"
 *   adb shell am broadcast -n dev.ronindash/.DebugReceiver --ez navOff true
 */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        if (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        // Navigation as if Google Maps had posted it (screen recordings, bench tests without driving a route).
        if (i.hasExtra("navTitle") || i.getBooleanExtra("navOff", false)) {
            val n = if (i.getBooleanExtra("navOff", false)) null
                else NavParser.parse(i.getStringExtra("navTitle") ?: "", i.getStringExtra("navText") ?: "", i.getStringExtra("navSub") ?: "")
            Bike.nav.value = n; Bike.service?.onNav(n); return
        }
        val s = Bike.service ?: run { Bike.log("[adb] not connected"); return }
        when {
            i.hasExtra("replay") -> s.replay(i.getStringExtra("replay") ?: "", i.getFloatExtra("from", 0f).toDouble(), i.getFloatExtra("to", 1e9f).toDouble())
            i.getBooleanExtra("replayStop", false) -> s.stopReplay()
            i.hasExtra("bright") -> i.getIntExtra("bright", -1).let { s.send("brightness $it", Protocol.brightness(it)) }
            i.hasExtra("hex") -> Protocol.fromHex(i.getStringExtra("hex") ?: "")?.let { s.send("adb", it) } ?: Bike.log("[adb] bad hex")
            i.getBooleanExtra("status", false) -> s.send("status", Protocol.status(Bike.missedCalls.value, Bike.unreadMessages.value))
            i.hasExtra("mark") -> Bike.log("[mark] ${i.getStringExtra("mark")}")
        }
    }
}
