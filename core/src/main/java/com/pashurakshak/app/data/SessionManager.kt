package com.pashurakshak.app.data

import android.content.Context
import android.util.Base64
import org.json.JSONObject

/**
 * Login session backed by the shared-backend (email OTP + PIN/password).
 *
 * The role is fixed per install: the farmer app (applicationId
 * com.pashurakshak.app) is always FARMER, the vet app (com.pashurakshak.vet)
 * is always VET. Sessions are backend-signed tokens sent as
 * `Authorization: Bearer <token>` on every API call.
 */
object SessionManager {

    enum class Role(val label: String) {
        FARMER("Farmer"),
        VET("Vet"),
    }

    private const val PREFS_NAME = "pashurakshak_session"
    private const val KEY_SESSION_TOKEN = "sessionToken"
    private const val KEY_UID = "uid"
    private const val KEY_PHONE = "phone"
    private const val KEY_ROLE = "role"
    private const val KEY_NAME = "name"
    private const val KEY_EMAIL = "email"
    private const val KEY_PREFERRED_LANGUAGE = "preferredLanguage"
    private const val KEY_ANIMAL_COUNT = "animalCount"
    private const val KEY_VILLAGE = "village"
    private const val KEY_PINCODE = "pincode"
    private const val KEY_PROFILE_COMPLETE = "profileComplete"
    private const val KEY_PREVIOUS_UID = "previousUid"

    private const val VET_PACKAGE = "com.pashurakshak.vet"

    private var prefs: SecureSessionPreferences? = null

    /** Parsed backend token expiry (epoch millis); 0 means unknown. */
    private var tokenExpiresAtMs: Long = 0L

    /**
     * Set when an expired/invalid session was discarded at startup, so the next
     * successful login wipes the previous user's local DB/photos before use.
     */
    @Volatile
    var needsLocalDataWipe: Boolean = false
        private set

    /**
     * Account that owned the local rows before the current sign-in.
     *
     * Kept after an expired/rejected session so queued offline writes survive a
     * re-login by the same account, while a different account still triggers the
     * local wipe in [AuthRepository.establishSession].
     */
    var previousUid: String? = null
        private set

    /** Role of this install — set once from the applicationId at startup. */
    var appRole: Role = Role.FARMER
        private set

    var sessionToken: String? = null
        private set

    var uid: String? = null
        private set

    var phone: String? = null
        private set

    var role: Role? = null
        private set

    var name: String? = null
        private set

    var email: String? = null
        private set

    var preferredLanguage: String? = null
        private set

    var animalCount: Int = 0
        private set

    var village: String? = null
        private set

    var pincode: String? = null
        private set

    /** Farmer profile saved (register/login returned one). Drives onboarding skip. */
    var profileComplete: Boolean = false
        private set

    val isLoggedIn: Boolean
        get() = role != null &&
            uid != null &&
            sessionToken != null &&
            (tokenExpiresAtMs == 0L || System.currentTimeMillis() < tokenExpiresAtMs)

    val isSessionExpired: Boolean
        get() = sessionToken != null &&
            tokenExpiresAtMs > 0L &&
            System.currentTimeMillis() >= tokenExpiresAtMs

    val farmerId: String
        get() = uid ?: "anonymous-farmer"

    val vetId: String
        get() = uid ?: "all-vets"

    fun initialize(context: Context) {
        val stored = SecureSessionPreferences(context.applicationContext, PREFS_NAME)
        prefs = stored
        appRole = if (context.packageName == VET_PACKAGE) Role.VET else Role.FARMER
        sessionToken = stored.getString(KEY_SESSION_TOKEN, null)
        uid = stored.getString(KEY_UID, null)
        phone = stored.getString(KEY_PHONE, null)
        name = stored.getString(KEY_NAME, null)
        email = stored.getString(KEY_EMAIL, null)
        preferredLanguage = stored.getString(KEY_PREFERRED_LANGUAGE, null)
        animalCount = stored.getInt(KEY_ANIMAL_COUNT, 0)
        village = stored.getString(KEY_VILLAGE, null)
        pincode = stored.getString(KEY_PINCODE, null)
        profileComplete = stored.getBoolean(KEY_PROFILE_COMPLETE, false)
        val storedRole = stored.getString(KEY_ROLE, null)?.let { runCatching { Role.valueOf(it) }.getOrNull() }
        tokenExpiresAtMs = sessionToken?.let(::tokenExpiryMillis) ?: 0L
        val storedUid = stored.getString(KEY_UID, null)
        previousUid = stored.getString(KEY_PREVIOUS_UID, null) ?: storedUid
        val hadStoredSession = sessionToken != null || uid != null || storedRole != null
        // Sessions without a valid backend token must re-login.
        if (sessionToken == null || storedRole == null || isSessionExpired) {
            // An expired token is not a new account: remember the owner so a
            // re-login by the same farmer keeps queued offline writes, while a
            // different account still wipes the previous user's rows.
            if (hadStoredSession && storedUid != null) previousUid = storedUid
            needsLocalDataWipe = false
            clearInMemory()
            prefs?.clearAll()
            prefs?.putString(KEY_PREVIOUS_UID, previousUid)
        } else {
            role = storedRole
            needsLocalDataWipe = false
        }
    }

    /** Stores a fresh backend session (token + user + optional farmer profile). */
    fun establishSession(
        token: String,
        userId: String,
        userPhone: String?,
        role: Role,
        name: String?,
        email: String?,
        language: String?,
        animalCount: Int = 0,
        village: String?,
        pincode: String?,
        profileComplete: Boolean,
    ) {
        this.sessionToken = token
        this.uid = userId
        this.phone = userPhone
        this.role = role
        this.name = name
        this.email = email
        this.preferredLanguage = language
        this.animalCount = animalCount
        this.village = village
        this.pincode = pincode
        this.profileComplete = profileComplete
        this.tokenExpiresAtMs = tokenExpiryMillis(token)
        this.needsLocalDataWipe = false
        this.previousUid = null
        prefs?.edit {
            putString(KEY_PREVIOUS_UID, null)
            putString(KEY_SESSION_TOKEN, token)
            putString(KEY_UID, userId)
            putString(KEY_PHONE, userPhone)
            putString(KEY_ROLE, role.name)
            putString(KEY_NAME, name)
            putString(KEY_EMAIL, email)
            putString(KEY_PREFERRED_LANGUAGE, language)
            putInt(KEY_ANIMAL_COUNT, animalCount)
            putString(KEY_VILLAGE, village)
            putString(KEY_PINCODE, pincode)
            putBoolean(KEY_PROFILE_COMPLETE, profileComplete)
        }
    }

    fun setFarmerProfile(
        name: String,
        email: String,
        preferredLanguage: String,
        animalCount: Int,
        village: String,
        pincode: String,
    ) {
        this.name = name
        this.email = email
        this.preferredLanguage = preferredLanguage
        this.animalCount = animalCount
        this.village = village
        this.pincode = pincode
        this.profileComplete = true
        prefs?.edit {
            putString(KEY_NAME, name)
            putString(KEY_EMAIL, email)
            putString(KEY_PREFERRED_LANGUAGE, preferredLanguage)
            putInt(KEY_ANIMAL_COUNT, animalCount)
            putString(KEY_VILLAGE, village)
            putString(KEY_PINCODE, pincode)
            putBoolean(KEY_PROFILE_COMPLETE, true)
        }
    }

    fun logout() {
        clearInMemory()
        prefs?.clearAll()
        previousUid = null
    }

    /**
     * The backend rejected the stored session token (expired, revoked, or the
     * server's signing secret was rotated). Keep the account id and every local
     * row — including unsynced reports — but drop the credentials so the app
     * sends the user back through login instead of retrying a doomed request
     * forever.
     *
     * A re-login by the same account resumes the queued writes; signing in as a
     * different account still wipes the old rows in AuthRepository.
     */
    fun invalidateSession() {
        if (uid != null) {
            previousUid = uid
            prefs?.putString(KEY_PREVIOUS_UID, uid)
        }
        sessionToken = null
        role = null
        tokenExpiresAtMs = 0L
        prefs?.edit {
            remove(KEY_SESSION_TOKEN)
            remove(KEY_ROLE)
        }
    }

    private fun clearInMemory() {
        sessionToken = null
        role = null
        uid = null
        phone = null
        name = null
        email = null
        preferredLanguage = null
        animalCount = 0
        village = null
        pincode = null
        profileComplete = false
        tokenExpiresAtMs = 0L
    }

    /**
     * Backend tokens are `base64url(payload).signature` with exp in epoch millis.
     * Returns 0 for tokens we cannot parse (the server still validates them).
     */
    private fun tokenExpiryMillis(token: String): Long {
        val payload = token.substringBefore('.', missingDelimiterValue = "")
        if (payload.isBlank()) return 0L
        return runCatching {
            val json = JSONObject(
                String(
                    Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING),
                    Charsets.UTF_8,
                ),
            )
            val raw = json.optLong("exp", 0L)
            when {
                raw <= 0L -> 0L
                raw < 10_000_000_000L -> raw * 1000L
                else -> raw
            }
        }.getOrDefault(0L)
    }
}
