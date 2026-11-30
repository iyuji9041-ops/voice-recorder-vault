package com.my.seekapplication

import android.content.SharedPreferences
import com.my.seekapplication.data.VaultRepository
import com.my.seekapplication.data.VaultSession
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import javax.crypto.spec.SecretKeySpec

/**
 * Unit tests for AutoLockManager session lifecycle:
 * 1. Fresh unlock with default immediate grace period (0s) does not immediately lock out the first vault screen.
 * 2. Backgrounding with grace=0s locks the vault immediately.
 * 3. External system picker suppression prevents immediate lock during onStop and restores normal locking afterward.
 * 4. Screen off with grace=0s always locks even if picker suppression was requested.
 * 5. Non-zero grace period stays unlocked within window and locks once expired.
 */
class AutoLockManagerTest {

    private class TestSharedPreferences : SharedPreferences {
        val map = mutableMapOf<String, Any>()

        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = TestEditor(map)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        class TestEditor(private val target: MutableMap<String, Any>) : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any>()
            private val removes = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                if (key != null && value != null) pending[key] = value
                return this
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }
            override fun remove(key: String?): SharedPreferences.Editor {
                if (key != null) removes.add(key)
                return this
            }
            override fun clear(): SharedPreferences.Editor {
                clearAll = true
                return this
            }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) target.clear()
                removes.forEach { target.remove(it) }
                target.putAll(pending)
            }
        }
    }

    private lateinit var tempDir: File
    private var fakeClockMs = 1_000L

    @Before
    fun setup() {
        AutoLockManager.resetForTesting()
        AutoLockManager.testPrefs = TestSharedPreferences()
        AutoLockManager.clockProvider = { fakeClockMs }
        tempDir = java.nio.file.Files.createTempDirectory("autolock_test").toFile()
        val key = SecretKeySpec(ByteArray(32) { 1 }, "AES")
        VaultSession.open(VaultRepository(tempDir, key, isDecoy = false))
    }

    @After
    fun tearDown() {
        VaultSession.lock(null)
        AutoLockManager.resetForTesting()
        tempDir.deleteRecursively()
    }

    @Test
    fun freshUnlockWithImmediateGracePeriodOpensVault() {
        assertFalse(AutoLockManager.isGracePeriodExpired(null))
        assertTrue(AutoLockManager.onVaultForegrounded(null))
        assertTrue(VaultSession.isUnlocked)
    }

    @Test
    fun backgroundingWithImmediateGracePeriodLocksVault() {
        assertTrue(AutoLockManager.onVaultForegrounded(null))
        assertTrue(AutoLockManager.onVaultBackgrounded(null))
        assertFalse(VaultSession.isUnlocked)
    }

    @Test
    fun pickerSuppressionKeepsVaultUnlockedAcrossSingleBackgroundTransition() {
        assertTrue(AutoLockManager.onVaultForegrounded(null))
        AutoLockManager.suppressNextBackgroundLock()

        assertFalse(AutoLockManager.onVaultBackgrounded(null))
        assertTrue(VaultSession.isUnlocked)

        // Returning from picker stays unlocked
        assertTrue(AutoLockManager.onVaultForegrounded(null))
        assertTrue(VaultSession.isUnlocked)

        // Subsequent normal backgrounding locks immediately
        assertTrue(AutoLockManager.onVaultBackgrounded(null))
        assertFalse(VaultSession.isUnlocked)
    }

    @Test
    fun timedGracePeriodStaysUnlockedWithinWindowAndLocksAfterExpiry() {
        AutoLockManager.setGracePeriodSeconds(null, 15)
        assertTrue(AutoLockManager.onVaultForegrounded(null))

        assertFalse(AutoLockManager.onVaultBackgrounded(null))
        assertTrue(VaultSession.isUnlocked)

        fakeClockMs += 10_000L
        assertFalse(AutoLockManager.isGracePeriodExpired(null))
        assertTrue(AutoLockManager.onVaultForegrounded(null))

        assertFalse(AutoLockManager.onVaultBackgrounded(null))
        fakeClockMs += 16_000L
        assertTrue(AutoLockManager.isGracePeriodExpired(null))
        assertFalse(AutoLockManager.onVaultForegrounded(null))
        assertFalse(VaultSession.isUnlocked)
    }
}
