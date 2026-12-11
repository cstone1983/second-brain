package io.github.cstone1983.homebrain

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.openid.appauth.TokenResponse
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class SignInRequired(message: String) : IOException(message)

/**
 * Sign-in with Authentik: authorization code + PKCE in a browser tab (AppAuth does PKCE by
 * default), public client, no client secret on the phone. Tokens refresh by themselves; the
 * state is stored encrypted.
 */
class AuthManager(context: Context, private val prefs: Prefs) {
    private val service = AuthorizationService(context.applicationContext)
    private var state: AuthState = load()
    private var loadedBlob: String? = prefs.authBlob

    val signedIn: Boolean get() = state.isAuthorized

    private fun load(): AuthState {
        val json = prefs.authBlob?.let { SecureStore.decrypt(it) } ?: return AuthState()
        return try {
            AuthState.jsonDeserialize(json)
        } catch (e: Exception) {
            AuthState()
        }
    }

    private fun save() {
        val blob = SecureStore.encrypt(state.jsonSerializeString())
        prefs.authBlob = blob
        loadedBlob = blob
    }

    /** The app and the background alert refresh each have an AuthManager; if the other one
     *  refreshed the tokens since, start from its copy so a used refresh token isn't sent again. */
    private fun reloadIfChanged() {
        val blob = prefs.authBlob
        if (blob != loadedBlob) {
            state = load()
            loadedBlob = blob
        }
    }

    suspend fun signInIntent(): Intent {
        val config = suspendCancellableCoroutine<AuthorizationServiceConfiguration> { cont ->
            AuthorizationServiceConfiguration.fetchFromIssuer(Uri.parse(prefs.issuer)) { cfg, ex ->
                if (cfg != null) cont.resume(cfg)
                else cont.resumeWithException(IOException("Couldn't reach the sign-in server: " + (ex?.errorDescription ?: ex?.message ?: "no answer")))
            }
        }
        state = AuthState(config)
        val request = AuthorizationRequest.Builder(config, prefs.clientId, ResponseTypeValues.CODE, Uri.parse(REDIRECT))
            .setScope(SCOPES)
            .build()
        return service.getAuthorizationRequestIntent(request)
    }

    suspend fun finishSignIn(data: Intent?) {
        if (data == null) throw IOException("Sign-in was cancelled")
        val response = AuthorizationResponse.fromIntent(data)
        val error = AuthorizationException.fromIntent(data)
        state.update(response, error)
        if (response == null) throw IOException(error?.errorDescription ?: error?.error ?: "Sign-in was cancelled")
        suspendCancellableCoroutine<Unit> { cont ->
            service.performTokenRequest(response.createTokenExchangeRequest()) { tokens, ex ->
                state.update(tokens, ex)
                if (tokens != null) cont.resume(Unit)
                else cont.resumeWithException(IOException(ex?.errorDescription ?: ex?.error ?: "Token exchange failed"))
            }
        }
        save()
    }

    /**
     * A fresh access token, renewing it first if it has expired (or [force], after the API said no).
     *
     * Only Authentik saying the sign-in itself is no longer good (invalid_grant and the like) asks
     * for a new sign-in. Anything else (no connection, a timeout, the sign-in server busy or
     * answering oddly) is a passing problem: the sign-in is kept and the next call tries again.
     * The renewal is a plain token request rather than AppAuth's, so a phone clock a few minutes
     * off can't fail the ID token check and look like a sign-out; the app only uses the access token.
     */
    suspend fun token(force: Boolean = false): String = refreshLock.withLock {
        reloadIfChanged()
        if (!state.isAuthorized) throw SignInRequired("Please sign in")
        val current = state.accessToken
        if (!force && current != null && !state.needsTokenRefresh) return@withLock current
        if (state.refreshToken == null) throw SignInRequired("Please sign in again")
        renew()
        state.accessToken ?: throw SignInRequired("Please sign in again")
    }

    private suspend fun renew() = withContext(Dispatchers.IO) {
        val request = try {
            state.createTokenRefreshRequest()
        } catch (e: IllegalStateException) {
            throw SignInRequired("Please sign in again")
        }
        val form = FormBody.Builder()
        for ((k, v) in request.requestParameters) form.add(k, v)
        form.add("client_id", request.clientId)
        val call = Request.Builder().url(request.configuration.tokenEndpoint.toString())
            .header("Accept", "application/json").post(form.build()).build()
        val (code, text) = try {
            http.newCall(call).execute().use { r -> r.code to (r.body?.string() ?: "") }
        } catch (e: IOException) {
            throw IOException("No connection to the sign-in server")
        }
        val json = try {
            JSONObject(text)
        } catch (e: JSONException) {
            null
        }
        if (code in 200..299 && json != null && json.has("access_token")) {
            val tokens = try {
                TokenResponse.Builder(request).fromResponseJson(json).build()
            } catch (e: Exception) {
                throw IOException("The sign-in server answered oddly; trying again later")
            }
            state.update(tokens, null)
            save()
            return@withContext
        }
        val error = json?.s("error") ?: ""
        if (code in 400..499 && error in SIGNED_OUT_ERRORS) {
            // The refresh token is spent or revoked: this one really needs a new sign-in.
            state.update(null as TokenResponse?, AuthorizationException.TokenRequestErrors.byString(error))
            save()
            throw SignInRequired("Please sign in again")
        }
        throw IOException("The sign-in server is busy (HTTP $code); trying again later")
    }

    fun signOut() {
        state = AuthState()
        prefs.authBlob = null
        loadedBlob = null
    }

    fun dispose() = service.dispose()

    companion object {
        /** One token refresh at a time across the whole app. */
        private val refreshLock = Mutex()
        private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
        /** Token endpoint errors that mean the sign-in is over, not that something is passing. */
        private val SIGNED_OUT_ERRORS = setOf("invalid_grant", "invalid_client", "unauthorized_client", "unsupported_grant_type")
        const val REDIRECT = "io.github.cstone1983.homebrain:/oauth2redirect"
        const val SCOPES = "openid profile email offline_access"
    }
}
