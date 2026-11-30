package com.my.seekapplication

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import com.my.seekapplication.data.VaultSession
import java.util.concurrent.atomic.AtomicInteger

/**
 * AutoLockManager: Manages automatic session termination and RAM key zeroization
 * upon backgrounding, screen turn-off (ACTION_SCREEN_OFF), or grace period expiration.
 */
object AutoLockManager {

    private const val TAG = "AutoLockManager"
    private const val PREFS_NAME = "VaultSecurityPrefs"
    private const val KEY_GRACE_PERIOD = "autolock_grace_period_seconds"

    const val ACTION_VAULT_LOCKED = "com.my.seekapplication.ACTION_VAULT_LOCKED"

    private val activeVaultActivitiesCount = AtomicInteger(0)
    private var backgroundTimestamp = 0L
    private var isScreenOff = false

    @Volatile
    private var suppressNextBackgroundLock = false

    internal var testPrefs: SharedPreferences? = null
    internal var clockProvider: () -> Long = { SystemClock.elapsedRealtime() }

    internal fun resetForTesting() {
        activeVaultActivitiesCount.set(0)
        backgroundTimestamp = 0L
        isScreenOff = false
        suppressNextBackgroundLock = false
        testPrefs = null
        clockProvider = { SystemClock.elapsedRealtime() }
    }

    private fun getPrefs(context: Context?): SharedPreferences {
        return testPrefs ?: context!!.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun getGracePeriodSeconds(context: Context?): Int {
        return getPrefs(context).getInt(KEY_GRACE_PERIOD, 0) // Default: 0 (Immediate)
    }

    fun setGracePeriodSeconds(context: Context?, seconds: Int) {
        getPrefs(context).edit().putInt(KEY_GRACE_PERIOD, seconds).apply()
    }

    /**
     * Suppresses the immediate background auto-lock once when an external system picker
     * or permission prompt temporarily stops the foreground vault activity.
     */
    fun suppressNextBackgroundLock() {
        suppressNextBackgroundLock = true
    }

    fun isGracePeriodExpired(context: Context?): Boolean {
        if (!VaultSession.isUnlocked) return true

        val graceSeconds = getGracePeriodSeconds(context)
        if (graceSeconds == 0 && isScreenOff) {
            return true
        }

        if (backgroundTimestamp > 0L) {
            if (graceSeconds == 0) {
                return true
            }
            val elapsedMs = clockProvider() - backgroundTimestamp
            val graceMs = graceSeconds * 1000L
            if (elapsedMs >= graceMs) {
                return true
            }
        }

        return false
    }

    internal fun onVaultForegrounded(context: Context?): Boolean {
        if (!VaultSession.isUnlocked || isGracePeriodExpired(context)) {
            lockVault(context)
            return false
        }
        isScreenOff = false
        backgroundTimestamp = 0L
        suppressNextBackgroundLock = false
        activeVaultActivitiesCount.incrementAndGet()
        return true
    }

    internal fun onVaultBackgrounded(context: Context?): Boolean {
        val remaining = activeVaultActivitiesCount.decrementAndGet()
        if (remaining <= 0) {
            activeVaultActivitiesCount.set(0)
            if (suppressNextBackgroundLock) {
                suppressNextBackgroundLock = false
                backgroundTimestamp = 0L
                return false
            }
            backgroundTimestamp = clockProvider()
            val graceSec = getGracePeriodSeconds(context)
            if (graceSec == 0) {
                lockVault(context)
                return true
            }
        }
        return false
    }

    fun onActivityStarted(activity: Activity) {
        if (!onVaultForegrounded(activity)) {
            finishActivitySafely(activity)
        }
    }

    fun onActivityResumed(activity: Activity) {
        if (!VaultSession.isUnlocked || isGracePeriodExpired(activity)) {
            lockAndFinish(activity)
            return
        }
        suppressNextBackgroundLock = false
        backgroundTimestamp = 0L
    }

    fun onActivityStopped(activity: Activity) {
        if (onVaultBackgrounded(activity)) {
            finishActivitySafely(activity)
        }
    }

    fun onScreenOff(context: Context) {
        isScreenOff = true
        suppressNextBackgroundLock = false
        backgroundTimestamp = clockProvider()
        val graceSec = getGracePeriodSeconds(context)
        if (graceSec == 0) {
            lockVault(context)
        }
    }

    fun lockVault(context: Context?) {
        VaultSecurityManager.lockVault(context)
        backgroundTimestamp = 0L
        isScreenOff = false
        suppressNextBackgroundLock = false
        activeVaultActivitiesCount.set(0)

        // Broadcast to finish all open vault activities
        if (context != null) {
            try {
                val intent = Intent(ACTION_VAULT_LOCKED)
                intent.setPackage(context.packageName)
                context.sendBroadcast(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Error broadcasting lock event: ${e.message}")
            }
        }
    }

    private fun finishActivitySafely(activity: Activity) {
        if (!activity.isFinishing && !activity.isDestroyed) {
            activity.finish()
        }
    }

    fun lockAndFinish(activity: Activity) {
        lockVault(activity)
        finishActivitySafely(activity)
    }
}
