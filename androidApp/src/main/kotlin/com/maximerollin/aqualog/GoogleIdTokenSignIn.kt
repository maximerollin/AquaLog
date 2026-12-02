package com.maximerollin.aqualog

import android.app.Activity
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException

/**
 * A Google ID token from the system sheet, which names the app and lists the phone's accounts. The browser page it
 * replaces shows the Supabase project domain instead. Supabase still owns the session: it verifies the token.
 */
fun interface GoogleIdTokenProvider {
    /** [hashedNonce] is the SHA-256 hex of the nonce later sent to Supabase, which checks it against the token. */
    suspend fun idToken(hashedNonce: String): GoogleIdTokenResult
}

sealed interface GoogleIdTokenResult {
    data class Token(val idToken: String) : GoogleIdTokenResult
    data object Cancelled : GoogleIdTokenResult

    /** No sheet could be shown (no activity, no Play services, unregistered signature…): the browser takes over. */
    data class Unavailable(val reason: String) : GoogleIdTokenResult
}

class CredentialManagerGoogleIdTokenProvider(
    private val webClientId: String,
    private val currentActivity: () -> Activity?,
) : GoogleIdTokenProvider {
    override suspend fun idToken(hashedNonce: String): GoogleIdTokenResult {
        // The sheet needs an activity to attach to; the application context cannot show it.
        val activity = currentActivity() ?: return GoogleIdTokenResult.Unavailable("No activity in the foreground")
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(GetSignInWithGoogleOption.Builder(webClientId).setNonce(hashedNonce).build())
            .build()
        return try {
            val credential = CredentialManager.create(activity).getCredential(activity, request).credential
            if (credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                GoogleIdTokenResult.Token(GoogleIdTokenCredential.createFrom(credential.data).idToken)
            } else {
                GoogleIdTokenResult.Unavailable("Unexpected credential type ${credential.type}")
            }
        } catch (_: GetCredentialCancellationException) {
            GoogleIdTokenResult.Cancelled
        } catch (error: GetCredentialException) {
            GoogleIdTokenResult.Unavailable(error.type)
        } catch (error: GoogleIdTokenParsingException) {
            GoogleIdTokenResult.Unavailable(error.message ?: "Unreadable Google ID token")
        }
    }
}
