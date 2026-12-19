package app.bridgealarm

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.PowerManager
import android.provider.Settings

/** The standard full-screen notification always owns locked and sleeping displays. */
internal object AlarmDisplay {
    const val PREFERENCE = "openAlarmOverApps"

    // Only builds declaring Android's special access can offer the extra unlocked-screen option.
    const val available = BuildConfig.ALARM_OVER_APPS

    fun granted(context: Context) =
        available && runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

    /** Set once this install has applied the update rule below. */
    private const val SETTLED = "openAlarmOverAppsSettled"

    /**
     * Before 0.5.7 nothing was stored until a choice was made, and an unset preference meant on.
     * Updating must not change settings, so the first run after an update keeps it on when
     * Android access was already allowed, as it was then. Without that access it was never in
     * effect, so it stays undecided: access granted later for bubbles never turns it on.
     * A fresh install records nothing and stays undecided until the person chooses.
     */
    internal fun settle(stored: Boolean?, updated: Boolean, granted: Boolean): Boolean? =
        stored ?: if (updated && granted) true else null

    private fun choice(context: Context): Boolean? {
        val prefs = context.engine().prefs
        if (!prefs.contains(SETTLED)) {
            val updated =
                runCatching {
                        val info = context.packageManager.getPackageInfo(context.packageName, 0)
                        info.lastUpdateTime > info.firstInstallTime
                    }
                    .getOrDefault(false)
            val stored =
                if (prefs.contains(PREFERENCE)) prefs.getBoolean(PREFERENCE, false) else null
            prefs
                .edit()
                .apply { settle(stored, updated, granted(context))?.let { putBoolean(PREFERENCE, it) } }
                .putBoolean(SETTLED, true)
                .apply()
        }
        return if (prefs.contains(PREFERENCE)) prefs.getBoolean(PREFERENCE, false) else null
    }

    /**
     * Opening over other apps stays off until the person turns it on. Android access granted
     * for another reason, such as bubble reminders, never turns it on by itself.
     */
    fun enabled(context: Context) = available && choice(context) == true && granted(context)

    /** Not decided yet: setup and Home may offer it, and leaving it records off. */
    fun undecided(context: Context) = available && choice(context) == null

    /** Not decided yet, or turned on while Android access is missing: Home offers it. */
    fun wanted(context: Context): Boolean {
        if (!available) return false
        return when (choice(context)) {
            null -> true
            true -> !granted(context)
            false -> false
        }
    }

    /** Records the choice; turning it on only takes effect once Android allows it. */
    fun choose(context: Context, on: Boolean) {
        context.engine().prefs.edit().putBoolean(PREFERENCE, on).apply()
    }

    fun openIfAllowed(context: Context) {
        if (!enabled(context)) return
        // Losing access while the alarm starts must never affect the alert or its audio.
        runCatching {
            // Display over other apps is enough on an unlocked phone. Full-screen notification
            // access only matters on the lock screen and is often off for Play installs.
            if (!context.unlocked() || !granted(context)) return
            if (
                !context
                    .getSystemService(NotificationManager::class.java)
                    .areNotificationsEnabled() || context.channelOff()
            )
                return
            if (
                !context.getSystemService(PowerManager::class.java).isInteractive ||
                    context.getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
                    context.getSystemService(AudioManager::class.java).mode !=
                        AudioManager.MODE_NORMAL
            )
                return
            // Open the normal alarm activity once. Never create a window over another app.
            // Not a user action: a video app in front must not jump to picture-in-picture
            // and float over the challenge.
            context.startActivity(
                RingActivity.intent(context, direct = true)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NO_USER_ACTION),
            )
        }
            .onFailure { android.util.Log.w("AlarmDisplay", "Full screen did not open", it) }
    }
}
