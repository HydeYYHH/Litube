package com.hhst.youtubelite.data.media

import android.content.Context
import com.hhst.youtubelite.core.CredentialCipher
import com.liskovsoft.youtubeapi.videoinfo.V2.ActionAttestationProvider
import com.liskovsoft.youtubeapi.videoinfo.V2.Account
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountSession
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestError
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestException
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import com.liskovsoft.youtubeapi.videoinfo.V2.VisitorSession
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import com.liskovsoft.youtubeapi.videoinfo.V2.loadVisitorSession
import com.liskovsoft.youtubeapi.videoinfo.V2.transportError
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Persistent credentials are encrypted by the Android host; tests use memory storage. */
interface AuthStore {
    fun read(key: String): String?
    fun write(key: String, value: String?)
}

class PreferencesAuthStore(context: Context) : AuthStore {
    private val prefs = context.getSharedPreferences("media-auth", Context.MODE_PRIVATE)
    override fun read(key: String): String? = prefs.getString(key, null)?.let(CredentialCipher::decrypt)
    override fun write(key: String, value: String?) {
        if (value == null) {
            if (!prefs.contains(key)) return
            check(prefs.edit().remove(key).commit()) { "auth_write_failed" }
        } else if (read(key) != value) {
            check(prefs.edit().putString(key, CredentialCipher.encrypt(value)).commit()) { "auth_write_failed" }
        }
    }
}

class MemoryAuthStore : AuthStore {
    val values = mutableMapOf<String, String>()
    override fun read(key: String): String? = values[key]
    override fun write(key: String, value: String?) {
        if (value == null) values.remove(key) else values[key] = value
    }
}

data class MediaSessionIdentity(val generation: Long, val signedIn: Boolean)

sealed interface AccountRestoration {
    data object Idle : AccountRestoration
    data object Pending : AccountRestoration
    data object Running : AccountRestoration
    data class Failed(val failure: RequestError) : AccountRestoration {
        val canRetry: Boolean get() = failure.kind != RequestFailure.AUTH && failure.kind != RequestFailure.INVALID
    }
}

/** Validated account and device profiles. Request snapshots never perform credential IO. */
object MediaSession {
    internal const val KEY_WEB_COOKIES = "auth:web_cookies"
    internal const val KEY_ACCOUNT_INDEX = "auth:account_index"
    internal const val KEY_ACCOUNT_ID = "auth:account_id"
    internal const val KEY_ACCOUNT_PAGE_ID = "auth:account_page_id"
    internal const val KEY_ACCOUNT_PHOTO = "auth:account_photo"
    internal const val KEY_VISITOR = "visitor:identity"
    internal const val KEY_VISITOR_COOKIE = "visitor:cookie"
    internal const val KEY_VISITOR_PAIR = "visitor:pair"
    internal const val KEY_ANONYMOUS_MODE = "auth:anonymous_mode"
    private val legacyKeys = listOf("auth:client_id", "auth:client_secret", "auth:device_id",
        "auth:refresh_token", "auth:access_token", "auth:access_expires", "auth:accounts", "chat:web_session")
    private val lock = Any()
    private val restoreLock = Any()
    private var store: AuthStore? = null
    private var authenticated = AccountSession()
    private var guest = AccountSession()
    private var pendingRestore: WebSession? = null
    private var restoreSelection: String? = null
    private var optimisticActive = false
    @Volatile private var cachedPhoto: String? = null
    private var restoreAttempted = false
    private var anonymousMode = false
    private var visitorPairVerified = false
    private var operation = 0L
    private var privateMode: () -> Boolean = { false }
    private var language = "en"
    private var region = "US"
    private val _changes = MutableStateFlow(MediaSessionIdentity(0, false))
    val changes: StateFlow<MediaSessionIdentity> = _changes
    private val _account = MutableStateFlow<Account?>(null)
    val account: StateFlow<Account?> = _account
    private val _restoration = MutableStateFlow<AccountRestoration>(AccountRestoration.Idle)
    val restoration: StateFlow<AccountRestoration> = _restoration

    /** Startup only reads host storage. A worker explicitly calls [restore] to validate cookies. */
    fun initialize(store: AuthStore, privateMode: () -> Boolean = { false }) =        initialize(store, null, optimisticRestore = false, privateMode = privateMode)

    fun initialize(store: AuthStore, actionAttestationProvider: ActionAttestationProvider?,
        privateMode: () -> Boolean = { false }) =
        initialize(store, actionAttestationProvider, optimisticRestore = false, privateMode = privateMode)

    fun initialize(store: AuthStore, actionAttestationProvider: ActionAttestationProvider?,
        optimisticRestore: Boolean, privateMode: () -> Boolean = { false }) = synchronized(lock) {
        val generation = nextGeneration(snapshot().generation)
        authenticated.invalidate(generation)
        guest.invalidate(generation)
        operation++
        this.store = store
        this.privateMode = privateMode
        legacyKeys.forEach { store.write(it, null) }
        anonymousMode = store.read(KEY_ANONYMOUS_MODE) == "1"
        val visitor = store.read(KEY_VISITOR)?.takeIf(String::isNotBlank)
        val cookie = store.read(KEY_VISITOR_COOKIE).orEmpty()
        val validatedCookie = runCatching { VisitorSession(cookie, visitor ?: "pending").cookies }.getOrNull().orEmpty()
        visitorPairVerified = visitor != null && validatedCookie.isNotEmpty() &&
            store.read(KEY_VISITOR_PAIR) == visitorPairDigest(visitor, validatedCookie)
        val profile = visitor?.takeIf { visitorPairVerified || cookie.isEmpty() }?.let { value ->
            runCatching { VisitorSession(validatedCookie, value) }.getOrNull()
        }
        guest = AccountSession((profile?.requestContext(generation = generation)
            ?: RequestContext(visitorCookie = validatedCookie.takeIf(String::isNotEmpty), generation = generation))
            .copy(language = language, region = region, actionAttestationProvider = actionAttestationProvider))
        authenticated = AccountSession(RequestContext(language = language, region = region, generation = generation,
            actionAttestationProvider = actionAttestationProvider))
        restoreSelection = store.read(KEY_ACCOUNT_ID)
        val savedPageId = store.read(KEY_ACCOUNT_PAGE_ID)?.takeIf(String::isNotBlank)
        cachedPhoto = store.read(KEY_ACCOUNT_PHOTO)?.takeIf(String::isNotBlank)
        pendingRestore = store.read(KEY_WEB_COOKIES)?.let { cookies ->
            runCatching { WebSession(cookies, store.read(KEY_ACCOUNT_INDEX)?.toIntOrNull() ?: 0) }
                .getOrNull()?.takeIf { it.signedIn }
        }
        optimisticActive = false
        val savedSession = pendingRestore
        val savedAccountId = restoreSelection?.takeIf(String::isNotBlank)
        if (optimisticRestore && !anonymousMode && savedSession != null && savedAccountId != null) {
            authenticated.installOptimistic(savedSession, savedAccountId, savedPageId)
            optimisticActive = true
        }
        restoreAttempted = false
        _restoration.value = if (pendingRestore == null) AccountRestoration.Idle else AccountRestoration.Pending
        changed()
    }

    fun coreSession(): AccountSession = synchronized(lock) { activeLocked() }
    fun snapshot(): RequestContext = synchronized(lock) { activeLocked().snapshot() }
    fun freshContext(): RequestContext = snapshot()
    fun privateBrowsing(): Boolean = privateMode()
    fun signedIn(): Boolean = snapshot().signedIn

    fun hasPendingSignIn(): Boolean = synchronized(lock) {
        !optimisticActive && !anonymousMode && pendingRestore != null &&
            (_restoration.value == AccountRestoration.Pending || _restoration.value == AccountRestoration.Running)
    }

    fun optimisticSignedIn(): Boolean = signedIn() || hasPendingSignIn()

    fun cachedAvatar(): String? = synchronized(lock) {
        _account.value?.photo?.takeIf(String::isNotBlank)
            ?: cachedPhoto?.takeIf { hasPendingSignIn() || optimisticActive }
    }

    fun expectedAccountId(): String? = synchronized(lock) {
        snapshot().accountId ?: restoreSelection?.takeIf { hasPendingSignIn() }
    }
    fun updateLocale(language: String, region: String): Boolean = synchronized(lock) {
        val before = activeLocked().snapshot()
        val current = activeLocked().updateLocale(language, region)
        authenticated.updateLocale(current.language, current.region)
        guest.updateLocale(current.language, current.region)
        this.language = current.language
        this.region = current.region
        if (before.generation == current.generation) return false
        changed()
        true
    }
    fun anonymousMode(): Boolean = synchronized(lock) { anonymousMode }
    fun accounts(): List<Account> = synchronized(lock) { authenticated.accounts() }
    fun selectedAccount(): Account? = synchronized(lock) {
        val selected = authenticated.snapshot().accountId
        authenticated.accounts().firstOrNull { it.id == selected }
    }

    /** Validate persisted cookies once per startup; callers can explicitly retry after a failure. */
    fun restore(http: HttpClient, retry: Boolean = false): RequestContext = synchronized(restoreLock) restore@{
        val (saved, wasOptimistic) = synchronized(lock) saved@{
            if (restoreAttempted && (!retry || _restoration.value == AccountRestoration.Idle)) return@saved null to false
            if ((_restoration.value as? AccountRestoration.Failed)?.canRetry == false) return@saved null to false
            restoreAttempted = true
            pendingRestore?.also { _restoration.value = AccountRestoration.Running } to optimisticActive
        }
        if (saved == null) return@restore snapshot()
        install(saved, http, restoring = true, updating = wasOptimistic)
    }

    /** The browser supplies cookies; MSC verifies both the available and active server identities. */
    fun completeSignIn(session: WebSession, http: HttpClient): List<Account> {        install(session, http, restoring = false)
        return accounts()
    }

    fun updateWebSession(session: WebSession, http: HttpClient): RequestContext =
        install(session, http, restoring = false, updating = true)

    private fun install(web: WebSession, http: HttpClient, restoring: Boolean, updating: Boolean = false): RequestContext {
        val (target, ticket, previous) = synchronized(lock) { Triple(authenticated, ++operation, activeLocked()) }
        val previousGeneration = previous.snapshot().generation
        val validated = try {
            val result = if (updating) target.update(web, http) else target.install(web, http)
            result.requireValue()
        } catch (error: Exception) {
            val cancelled = error is CancellationException ||
                (error as? RequestException)?.failure?.kind == RequestFailure.CANCELLED
            if (restoring) synchronized(lock) {
                if (operation == ticket && authenticated === target) {
                    if (cancelled) {
                        restoreAttempted = false
                        _restoration.value = AccountRestoration.Pending
                    } else {
                        val failure = (error as? RequestException)?.failure ?: transportError(error)
                        if (optimisticActive && (failure.kind == RequestFailure.AUTH || failure.kind == RequestFailure.INVALID)) {
                            optimisticActive = false
                            authenticated.clear()
                            guest.invalidate(nextGeneration(maxOf(previousGeneration, authenticated.snapshot().generation)))
                            changed()
                        }
                        _restoration.value = AccountRestoration.Failed(failure)
                    }
                }
            }
            if (cancelled && error !is CancellationException)
                throw CancellationException("Session changed").also { it.initCause(error) }
            throw error
        }
        return synchronized(lock) {
            if (operation != ticket || authenticated !== target || target.snapshot().generation != validated.generation)
                throw CancellationException("Session changed")
            if (restoring) restoreSelection?.let { target.select(it) }
            if (!restoring && anonymousMode) {
                anonymousMode = false
                store?.write(KEY_ANONYMOUS_MODE, null)
            }
            val active = activeLocked()
            if (previous !== active) {
                val floor = nextGeneration(previousGeneration)
                previous.invalidate(floor)
                active.invalidate(floor)
            } else if (active !== guest && active.snapshot().generation <= guest.snapshot().generation) {
                guest.invalidate()
                active.invalidate(nextGeneration(guest.snapshot().generation))
            }
            store?.write(KEY_WEB_COOKIES, web.cookies)
            store?.write(KEY_ACCOUNT_INDEX, web.accountIndex.toString())
            store?.write(KEY_ACCOUNT_ID, target.snapshot().accountId)
            store?.write(KEY_ACCOUNT_PAGE_ID, target.snapshot().onBehalfOfUser)
            val activePhoto = authenticated.accounts().firstOrNull { it.id == target.snapshot().accountId }
                ?.photo?.takeIf(String::isNotBlank)
            cachedPhoto = activePhoto
            store?.write(KEY_ACCOUNT_PHOTO, activePhoto)
            pendingRestore = web
            restoreSelection = target.snapshot().accountId
            optimisticActive = false
            restoreAttempted = true
            _restoration.value = AccountRestoration.Idle
            changed()
            snapshot()
        }
    }

    fun setAnonymousMode(enabled: Boolean): Boolean = synchronized(lock) {
        if (anonymousMode == enabled) return false
        val old = activeLocked()
        operation++
        _restoration.value = AccountRestoration.Idle
        anonymousMode = enabled
        val floor = nextGeneration(old.snapshot().generation)
        old.invalidate(floor)
        val active = activeLocked()
        if (old !== active) active.invalidate(floor)
        if (old !== authenticated && active !== authenticated) authenticated.invalidate(floor)
        store?.write(KEY_ANONYMOUS_MODE, if (enabled) "1" else null)
        changed()
        true
    }

    fun selectAccount(id: String): Boolean = synchronized(lock) {
        val old = activeLocked()
        val previousGeneration = old.snapshot().generation
        if (!authenticated.select(id)) return false
        operation++
        _restoration.value = AccountRestoration.Idle
        anonymousMode = false
        if (old !== authenticated) {
            old.invalidate()
            authenticated.invalidate(nextGeneration(previousGeneration))
        }
        store?.write(KEY_ANONYMOUS_MODE, null)
        store?.write(KEY_ACCOUNT_ID, authenticated.snapshot().accountId)
        store?.write(KEY_ACCOUNT_PAGE_ID, authenticated.snapshot().onBehalfOfUser)
        val activePhoto = authenticated.accounts().firstOrNull { it.id == authenticated.snapshot().accountId }
            ?.photo?.takeIf(String::isNotBlank)
        cachedPhoto = activePhoto
        store?.write(KEY_ACCOUNT_PHOTO, activePhoto)
        changed()
        true
    }

    fun updateAccounts(accounts: List<Account>, expectedGeneration: Long): Boolean = synchronized(lock) {
        if (snapshot().generation != expectedGeneration || !authenticated.updateAccounts(accounts)) return false
        val activePhoto = authenticated.accounts().firstOrNull { it.id == authenticated.snapshot().accountId }
            ?.photo?.takeIf(String::isNotBlank)
        cachedPhoto = activePhoto
        store?.write(KEY_ACCOUNT_PHOTO, activePhoto)
        changed()
        true
    }

    fun signOut() = synchronized(lock) {
        val previous = snapshot().generation
        operation++
        authenticated.clear()
        guest.invalidate(nextGeneration(maxOf(previous, authenticated.snapshot().generation)))
        pendingRestore = null
        _restoration.value = AccountRestoration.Idle
        restoreSelection = null
        optimisticActive = false
        cachedPhoto = null
        restoreAttempted = true
        anonymousMode = false
        listOf(KEY_WEB_COOKIES, KEY_ACCOUNT_INDEX, KEY_ACCOUNT_ID, KEY_ACCOUNT_PAGE_ID, KEY_ACCOUNT_PHOTO, KEY_ANONYMOUS_MODE).plus(legacyKeys)
            .forEach { store?.write(it, null) }
        changed()
    }

    fun installVisitor(visitor: VisitorSession, expectedGeneration: Long): Boolean = synchronized(lock) {
        val current = snapshot()
        if (current.signedIn || current.generation != expectedGeneration) return false
        guest.installVisitor(visitor)
        store?.write(KEY_VISITOR, visitor.visitorData)
        store?.write(KEY_VISITOR_COOKIE, visitor.cookies)
        visitorPairVerified = visitor.cookies.isNotEmpty()
        store?.write(KEY_VISITOR_PAIR, if (visitorPairVerified) visitorPairDigest(visitor.visitorData, visitor.cookies) else null)
        changed()
        true
    }

    /** Preparation returns a profile; the caller installs it after its current read has finished. */
    internal fun prepareVisitor(context: RequestContext, http: HttpClient): VisitorSession? =
        if (context.signedIn || anonymousHomeIdentityVerified(context)) null
        else loadVisitorSession(context, http).requireValue()

    fun rememberVisitor(value: String?, generation: Long) {
        if (value.isNullOrBlank()) return
        // Player visitor data alone still needs the anonymous document's cookie pair.
        val visitor = runCatching { VisitorSession("", value) }.getOrNull() ?: return
        synchronized(lock) {
            if (guest.snapshot().visitor == null && guest.snapshot().visitorCookie.isNullOrEmpty()) installVisitor(visitor, generation)
        }
    }

    internal fun anonymousHomeIdentityVerified(context: RequestContext): Boolean = synchronized(lock) {
        val current = guest.snapshot()
        visitorPairVerified && !context.visitorCookie.isNullOrEmpty() && !context.visitor.isNullOrBlank() &&
            !context.signedIn && context.generation == current.generation &&
            context.visitor == current.visitor && context.visitorCookie == current.visitorCookie
    }

    internal fun <T> withAnonymousSession(generation: Long, block: () -> T): T = synchronized(lock) {
        if (snapshot().signedIn || snapshot().generation != generation) throw CancellationException("Session changed")
        block()
    }

    internal fun <T> withUnchangedSession(generation: Long, block: () -> T): T = synchronized(lock) {
        if (snapshot().generation != generation) throw CancellationException("Session changed")
        block()
    }

    private fun activeLocked(): AccountSession = if (!anonymousMode && authenticated.snapshot().signedIn) authenticated else guest
    private fun changed() {
        val current = activeLocked().snapshot()
        _account.value = if (current.signedIn) authenticated.accounts().firstOrNull { it.id == current.accountId } else null
        _changes.value = MediaSessionIdentity(current.generation, current.signedIn)
    }
    private fun nextGeneration(value: Long): Long {
        check(value < Long.MAX_VALUE) { "Session generation exhausted" }
        return value + 1
    }
    private fun visitorPairDigest(visitor: String, cookie: String): String =
        MessageDigest.getInstance("SHA-256").digest("$visitor\u0000$cookie".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
}
