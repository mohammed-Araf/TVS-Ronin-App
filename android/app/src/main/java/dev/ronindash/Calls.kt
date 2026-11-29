package dev.ronindash

import android.Manifest
import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Answer / reject / hang up, for phone calls and WhatsApp calls, in one place: the I button (BikeService) and the call
 * buttons in Test & log use exactly the same code, so the buttons in the app prove what the bike's button will do.
 *
 * Phone calls go through Android's TelecomManager. WhatsApp calls can't be answered that way (WhatsApp runs its own calls),
 * so we press the buttons on WhatsApp's own call notification instead (Answer / Decline / Hang up), read by NotifListener.
 */
object Calls {
    enum class Kind { RINGING, OUTGOING, ACTIVE }

    /** A WhatsApp call in progress, from its notification. */
    data class Voip(
        val kind: Kind, val name: String, val key: String,
        val answer: PendingIntent?, val decline: PendingIntent?, val hangUp: PendingIntent?,
    )

    val voip = MutableStateFlow<Voip?>(null)

    private val WHATSAPP = setOf("com.whatsapp", "com.whatsapp.w4b")

    /** A WhatsApp call notification → what kind of call, who, and its buttons. Null = not a WhatsApp call notification. */
    fun parse(sbn: StatusBarNotification): Voip? {
        if (sbn.packageName !in WHATSAPP) return null
        val n = sbn.notification ?: return null
        val ex = n.extras
        val acts = n.actions.orEmpty()
        fun act(re: Regex) = acts.firstOrNull { re.containsMatchIn(it.title?.toString().orEmpty()) }?.actionIntent
        // Android 12+ call-style notifications carry the buttons as extras; older/other layouts only as titled actions.
        val callType = ex.getInt("android.callType", 0)                       // 1 incoming, 2 ongoing, 3 screening
        if (n.category != Notification.CATEGORY_CALL && callType == 0) return null
        val answer = pi(ex, "android.answerIntent") ?: act(Regex("(?i)answer|accept"))
        val decline = pi(ex, "android.declineIntent") ?: act(Regex("(?i)decline|reject"))
        val hangUp = pi(ex, "android.hangUpIntent") ?: act(Regex("(?i)hang ?up|end call|^end$|leave"))
        val person = (ex.get("android.callPerson") as? android.app.Person)?.name?.toString()
        val name = (person ?: ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()).orEmpty().trim()
        val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().lowercase()
        val kind = when {
            callType == 1 || answer != null -> Kind.RINGING
            "calling" in text || "ringing" in text -> Kind.OUTGOING
            else -> Kind.ACTIVE
        }
        return Voip(kind, name, sbn.key, answer, decline ?: hangUp, hangUp ?: decline)
    }

    @Suppress("DEPRECATION")
    private fun pi(ex: android.os.Bundle, k: String): PendingIntent? =
        if (Build.VERSION.SDK_INT >= 33) ex.getParcelable(k, PendingIntent::class.java) else ex.getParcelable(k) as? PendingIntent

    fun isCallNotification(sbn: StatusBarNotification) = parse(sbn) != null

    /** Phone call state straight from Android (works without the bike connected). */
    @Suppress("DEPRECATION")
    fun phoneState(ctx: Context): String = try {
        when (ctx.getSystemService(TelephonyManager::class.java).callState) {
            TelephonyManager.CALL_STATE_RINGING -> TelephonyManager.EXTRA_STATE_RINGING
            TelephonyManager.CALL_STATE_OFFHOOK -> TelephonyManager.EXTRA_STATE_OFFHOOK
            else -> TelephonyManager.EXTRA_STATE_IDLE
        }
    } catch (_: SecurityException) { TelephonyManager.EXTRA_STATE_IDLE }

    fun ringing(phone: String) = phone == TelephonyManager.EXTRA_STATE_RINGING || voip.value?.kind == Kind.RINGING
    fun onCall(phone: String) = phone == TelephonyManager.EXTRA_STATE_OFFHOOK ||
        voip.value?.kind.let { it == Kind.OUTGOING || it == Kind.ACTIVE }
    fun idle(phone: String) = phone == TelephonyManager.EXTRA_STATE_IDLE && voip.value == null

    private fun has(ctx: Context, p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    /** Answers whichever call is ringing (a ringing phone call first). Returns what happened, also written to the log. */
    fun answer(ctx: Context, from: String): String {
        val phone = phoneState(ctx)
        val r = when {
            phone == TelephonyManager.EXTRA_STATE_RINGING ->
                if (!has(ctx, Manifest.permission.ANSWER_PHONE_CALLS)) "can't answer: phone permission missing"
                else { ctx.getSystemService(TelecomManager::class.java).acceptRingingCall(); "answered the phone call" }
            voip.value?.kind == Kind.RINGING -> press(ctx, voip.value?.answer, "answered the WhatsApp call", "WhatsApp's Answer button")
            else -> "nothing ringing"
        }
        return log(from, r)
    }

    /** Rejects a ringing call (phone first, then WhatsApp). */
    fun reject(ctx: Context, from: String): String {
        val phone = phoneState(ctx)
        val r = when {
            phone == TelephonyManager.EXTRA_STATE_RINGING -> endPhone(ctx, "rejected the phone call")
            voip.value?.kind == Kind.RINGING -> press(ctx, voip.value?.decline, "declined the WhatsApp call", "WhatsApp's Decline button")
            else -> "nothing ringing"
        }
        return log(from, r)
    }

    /** Ends the call you're on (phone first, then WhatsApp), including one you're making that hasn't been picked up yet. */
    fun hangUp(ctx: Context, from: String): String {
        val phone = phoneState(ctx)
        val v = voip.value
        val r = when {
            phone == TelephonyManager.EXTRA_STATE_OFFHOOK -> endPhone(ctx, "hung up the phone call")
            v != null && v.kind != Kind.RINGING -> press(ctx, v.hangUp, "hung up the WhatsApp call", "WhatsApp's Hang up button")
            else -> "no call to hang up"
        }
        return log(from, r)
    }

    private fun endPhone(ctx: Context, ok: String): String {
        if (!has(ctx, Manifest.permission.ANSWER_PHONE_CALLS)) return "can't end the call: phone permission missing"
        @Suppress("DEPRECATION") val done = ctx.getSystemService(TelecomManager::class.java).endCall()
        return if (done) ok else "Android refused to end the call"
    }

    private fun press(ctx: Context, p: PendingIntent?, ok: String, what: String): String {
        if (p == null) return "$what not found on the notification"
        return try {
            if (Build.VERSION.SDK_INT >= 34) {
                val o = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                p.send(ctx, 0, null, null, null, null, o.toBundle())
            } else p.send()
            ok
        } catch (e: Exception) { "$what failed: ${e.message}" }
    }

    private fun log(from: String, r: String): String { Bike.log("[call] $from: $r"); return r }
}
