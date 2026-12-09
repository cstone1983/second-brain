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

    /** A fresh access token, refreshing it first if it has expired. */
    suspend fun token(): String = refreshLock.withLock {
        reloadIfChanged()
        if (!state.isAuthorized) throw SignInRequired("Please sign in")
        suspendCancellableCoroutine { cont ->
            state.performActionWithFreshTokens(service) { access, _, ex ->
                if (access != null) {
                    save()
                    cont.resume(access)
                } else if (ex != null && ex.type == AuthorizationException.TYPE_GENERAL_ERROR &&
                    ex.code == AuthorizationException.GeneralErrors.NETWORK_ERROR.code
                ) {
                    cont.resumeWithException(IOException("No connection"))
                } else {
                    cont.resumeWithException(SignInRequired(ex?.errorDescription ?: "Please sign in again"))
                }
            }
        }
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
        const val REDIRECT = "io.github.cstone1983.homebrain:/oauth2redirect"
        const val SCOPES = "openid profile email offline_access"
    }
}
