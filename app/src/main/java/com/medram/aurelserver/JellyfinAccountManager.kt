package com.medram.aurelserver

import com.medram.aurelserver.services.Ports
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Environment
import android.util.Log
import com.medram.aurelserver.security.AurelKeystoreCrypto
import com.termux.shared.termux.TermuxConstants
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Manages Jellyfin user account inspection, password security state verification,
 * and service identity and port security mappings.
 */
object JellyfinAccountManager {
    private const val TAG = "JellyfinAccountManager"
    private const val PREF_KNOWN_PASSWORDS = "fishbowl_jellyfin_known_passwords"
    private const val PREF_SECURE_CREDENTIALS = "fishbowl_jellyfin_secure_credentials"

    class JellyfinUser(
        id: String?,
        username: String?,
        @JvmField val hasPassword: Boolean,
        passwordHash: String?,
        knownPlaintextPassword: String?,
        @JvmField val isAdmin: Boolean,
        lastLoginDate: String?,
        lastActivityDate: String?,
        @JvmField val invalidLoginAttempts: Int,
    ) {
        @JvmField val id: String = id ?: ""
        @JvmField val username: String = username ?: ""
        @JvmField val passwordHash: String = passwordHash ?: ""
        @JvmField val knownPlaintextPassword: String = knownPlaintextPassword ?: ""
        @JvmField val lastLoginDate: String = lastLoginDate ?: "Never"
        @JvmField val lastActivityDate: String = lastActivityDate ?: "Never"

        val securityStatusLabel: String
            get() = if (hasPassword) "Password Set (Secure Hash)" else "No Password Set (Blank / Unlocked)"

        val roleLabel: String
            get() = if (isAdmin) "Administrator" else "Standard User"
    }

    class ServiceSecurityMapping(
        @JvmField val id: String,
        @JvmField val displayName: String,
        @JvmField val port: Int,
        @JvmField val roleDescription: String,
        @JvmField val authMechanism: String,
        @JvmField val isPublicExposed: Boolean,
    )

    /** Resolves the primary active Jellyfin SQLite database location. */
    @JvmStatic
    fun getJellyfinDatabaseFile(): File {
        val internal = File(TermuxConstants.TERMUX_HOME_DIR, ".local/share/jellyfin/data/jellyfin.db")
        val others = listOf(
            File(MediaStorageManager.DEFAULT_MEDIA_ROOT, "data/jellyfin.db"),
            File(Environment.getExternalStorageDirectory(), "Fishbowl/data/jellyfin.db"),
            File(MediaStorageManager.DEFAULT_MEDIA_ROOT, "Backups/auto_jellyfin_backup.db"),
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "FishBowl_Backups/auto_jellyfin_backup.db"),
        )
        return (listOf(internal) + others).firstOrNull { it.exists() && it.canRead() } ?: internal
    }

    /** Inspects registered Jellyfin users directly from the SQLite database. */
    @JvmStatic
    fun getRegisteredUsers(context: Context?): List<JellyfinUser> {
        val dbFile = getJellyfinDatabaseFile()
        if (!dbFile.exists()) return emptyList()

        val users = ArrayList<JellyfinUser>()
        var db: SQLiteDatabase? = null
        try {
            val conn = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            db = conn
            val query = "SELECT Id, Username, Password, LastLoginDate, LastActivityDate, InvalidLoginAttemptCount FROM Users"
            conn.rawQuery(query, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0)
                    val username = cursor.getString(1)
                    val password = cursor.getString(2)
                    val lastLogin = cursor.getString(3)
                    val lastActivity = cursor.getString(4)
                    val invalidAttempts = cursor.getInt(5)

                    val hasPassword = password != null && password.trim().isNotEmpty()
                    var isAdmin = false

                    // Permissions table for Administrator status
                    try {
                        conn.rawQuery(
                            "SELECT Value FROM Permissions WHERE UserId = ? AND (Kind = 0 OR Kind = 'IsAdministrator')",
                            arrayOf(id),
                        )?.use { perm -> if (perm.moveToFirst()) isAdmin = perm.getInt(0) == 1 }
                    } catch (_: Throwable) {}

                    var knownPlain: String? = null
                    if (!hasPassword) {
                        // No password in the database (e.g. reset via Forgot Password PIN on the web client).
                        removeKnownPassword(context, username)
                    } else {
                        val candidate = getKnownPassword(context, username)
                        if (candidate != null) {
                            if (verifyPasswordHash(candidate, password)) knownPlain = candidate
                            else removeKnownPassword(context, username) // changed or reset in the web client: cached plaintext is stale
                        }
                    }
                    users.add(JellyfinUser(id, username, hasPassword, password, knownPlain, isAdmin, lastLogin, lastActivity, invalidAttempts))
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to read Jellyfin users from db: ${t.message}")
        } finally {
            try { db?.close() } catch (_: Throwable) {}
        }
        return users
    }

    /** Verifies a plaintext password against a PBKDF2-SHA512 hash from jellyfin.db. */
    @JvmStatic
    fun verifyPasswordHash(plainPassword: String?, storedHash: String?): Boolean {
        if (plainPassword == null || storedHash == null || storedHash.trim().isEmpty()) return false
        return try {
            val parts = storedHash.split(Regex("\\$"))
            // Format: $PBKDF2-SHA512$iterations=210000$<saltHex>$<hashHex>
            if (parts.size < 5) return false
            val iterPart = parts[2]
            var iterations = 210000
            if (iterPart.startsWith("iterations=")) iterations = iterPart.substring("iterations=".length).toInt()
            val salt = hexToBytes(parts[3])
            val expectedHash = hexToBytes(parts[4])
            val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
            val spec = PBEKeySpec(plainPassword.toCharArray(), salt, iterations, expectedHash.size * 8)
            MessageDigest.isEqual(expectedHash, skf.generateSecret(spec).encoded)
        } catch (t: Throwable) {
            Log.w(TAG, "verifyPasswordHash failed: ${t.message}")
            false
        }
    }

    private fun hexToBytes(hex: String?): ByteArray {
        if (hex == null) return ByteArray(0)
        val data = ByteArray(hex.length / 2)
        var i = 0
        while (i < hex.length) {
            data[i / 2] = ((Character.digit(hex[i], 16) shl 4) + Character.digit(hex[i + 1], 16)).toByte()
            i += 2
        }
        return data
    }

    private fun bytesToHex(bytes: ByteArray): String = bytes.joinToString("") { String.format(Locale.ROOT, "%02X", it) }

    private fun keyOf(username: String) = username.trim().lowercase(Locale.ROOT)

    /**
     * Retrieves the decrypted password for a given username using Android Keystore.
     * Migrates and purges legacy plaintext entries from ordinary SharedPreferences.
     */
    @JvmStatic
    fun getKnownPassword(context: Context?, username: String?): String? {
        if (context == null || username == null) return null
        val key = keyOf(username)
        try {
            // 1. Encrypted credentials
            val encrypted = context.getSharedPreferences(PREF_SECURE_CREDENTIALS, Context.MODE_PRIVATE).getString(key, null)
            if (!encrypted.isNullOrEmpty()) {
                AurelKeystoreCrypto.decrypt(context, encrypted)?.let { return it }
            }
            // 2. Legacy plaintext entry: migrate it to Keystore encryption
            val legacyPrefs = context.getSharedPreferences(PREF_KNOWN_PASSWORDS, Context.MODE_PRIVATE)
            val legacyPlain = legacyPrefs.getString(key, null)
            if (!legacyPlain.isNullOrEmpty()) {
                storeKnownPassword(context, username, legacyPlain)
                legacyPrefs.edit().remove(key).apply()
                return legacyPlain
            }
        } catch (t: Throwable) {
            Log.w(TAG, "getKnownPassword error: ${t.message}")
        }
        return null
    }

    /** Encrypts and stores the password (hardware-backed Keystore AES-256-GCM); purges legacy plaintext at once. */
    @JvmStatic
    fun storeKnownPassword(context: Context?, username: String?, plainPassword: String?) {
        if (context == null || username == null || plainPassword.isNullOrEmpty()) return
        val key = keyOf(username)
        try {
            val encrypted = AurelKeystoreCrypto.encrypt(context, plainPassword)
            if (encrypted != null) {
                context.getSharedPreferences(PREF_SECURE_CREDENTIALS, Context.MODE_PRIVATE).edit().putString(key, encrypted).apply()
            }
            // No plaintext may remain in the legacy prefs
            context.getSharedPreferences(PREF_KNOWN_PASSWORDS, Context.MODE_PRIVATE).edit().remove(key).apply()
        } catch (t: Throwable) {
            Log.e(TAG, "storeKnownPassword error: ${t.message}")
        }
    }

    @JvmStatic
    fun removeKnownPassword(context: Context?, username: String?) {
        if (context == null || username == null) return
        val key = keyOf(username)
        try {
            context.getSharedPreferences(PREF_SECURE_CREDENTIALS, Context.MODE_PRIVATE).edit().remove(key).apply()
            context.getSharedPreferences(PREF_KNOWN_PASSWORDS, Context.MODE_PRIVATE).edit().remove(key).apply()
        } catch (_: Throwable) {}
    }

    /** Purges all cached encrypted credentials from device storage. */
    @JvmStatic
    fun purgeAllKnownPasswords(context: Context?) {
        if (context == null) return
        try {
            context.getSharedPreferences(PREF_SECURE_CREDENTIALS, Context.MODE_PRIVATE).edit().clear().apply()
            context.getSharedPreferences(PREF_KNOWN_PASSWORDS, Context.MODE_PRIVATE).edit().clear().apply()
        } catch (_: Throwable) {}
    }

    @JvmStatic
    fun hashJellyfinPassword(password: String?): String? {
        if (password == null) return null
        return try {
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
            val hash = skf.generateSecret(PBEKeySpec(password.toCharArray(), salt, 210000, 512)).encoded
            String.format(Locale.ROOT, "\$PBKDF2-SHA512\$iterations=210000\$%s\$%s", bytesToHex(salt), bytesToHex(hash))
        } catch (t: Throwable) {
            Log.e(TAG, "PBKDF2-SHA512 generation failed: ${t.message}", t)
            null
        }
    }

    /** Updates the Password column of a user in jellyfin.db; true when a row changed. */
    private fun updatePassword(username: String, hash: String?): Boolean {
        val dbFile = getJellyfinDatabaseFile()
        if (!dbFile.exists()) return false
        var db: SQLiteDatabase? = null
        try {
            db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
            val cv = ContentValues()
            if (hash != null) cv.put("Password", hash) else cv.putNull("Password")
            cv.put("MustUpdatePassword", 0)
            cv.put("InvalidLoginAttemptCount", 0)
            return db.update("Users", cv, "Username = ?", arrayOf(username.trim())) > 0
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to update password: ${t.message}", t)
        } finally {
            try { db?.close() } catch (_: Throwable) {}
        }
        return false
    }

    /** Sets a user's password directly in jellyfin.db using PBKDF2-SHA512 and caches the known plaintext. */
    @JvmStatic
    fun setPassword(context: Context?, username: String?, newPassword: String?): Boolean {
        if (username == null || username.trim().isEmpty()) return false
        if (!getJellyfinDatabaseFile().exists()) return false
        var hash: String? = null
        if (newPassword != null && newPassword.trim().isNotEmpty()) {
            hash = hashJellyfinPassword(newPassword.trim()) ?: return false
        }
        if (!updatePassword(username, hash)) return false
        Log.i(TAG, "Direct password set successful for user: $username")
        if (newPassword != null && newPassword.trim().isNotEmpty()) storeKnownPassword(context, username.trim(), newPassword.trim())
        else removeKnownPassword(context, username.trim())
        BackupRestoreManager.autoBackupJellyfinDatabase(context)
        return true
    }

    /** Emergency password reset tool: resets the user's password directly to empty/blank. */
    @JvmStatic
    fun resetPasswordToBlank(context: Context?, username: String?): Boolean {
        if (username == null || username.trim().isEmpty()) return false
        if (!updatePassword(username, null)) return false
        Log.i(TAG, "Direct blank-password reset successful for user: $username")
        removeKnownPassword(context, username.trim())
        // Also mirror the change to persistent storage
        BackupRestoreManager.autoBackupJellyfinDatabase(context)
        return true
    }

    /** The service ID to port, role and security access mappings. */
    @JvmStatic
    fun getServiceSecurityMappings(): List<ServiceSecurityMapping> = listOf(
        ServiceSecurityMapping("jellyfin", "Jellyfin Media Server", Ports.jellyfin, "Core Media Engine, Streaming & Transcoding", "Jellyfin User Account / Tokens", true),
        ServiceSecurityMapping("radarr", "Radarr (Movies)", Ports.radarr, "Movie Library Automation & Quality Scoring", "API Key / Forms (Disabled for Local)", false),
        ServiceSecurityMapping("sonarr", "Sonarr (TV Shows)", Ports.sonarr, "TV Series PVR Automation & Season Tracking", "API Key / Forms (Disabled for Local)", false),
        ServiceSecurityMapping("prowlarr", "Prowlarr (Indexers)", Ports.prowlarr, "Unified Torrent & Usenet Indexer Proxy", "API Key / Forms (Disabled for Local)", false),
        ServiceSecurityMapping("transmission", "Transmission Daemon", Ports.transmission, "Headless BitTorrent Download Client", "RPC Loopback Whitelist / No Auth", false),
    )
}
