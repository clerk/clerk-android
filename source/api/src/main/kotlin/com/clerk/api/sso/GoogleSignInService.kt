package com.clerk.api.sso

import androidx.credentials.Credential
import androidx.credentials.CustomCredential
import androidx.credentials.exceptions.GetCredentialException
import com.clerk.api.Clerk
import com.clerk.api.auth.createGoogleOneTapSignUp
import com.clerk.api.auth.createSignUp
import com.clerk.api.credentials.CredentialFlowException
import com.clerk.api.credentials.classifyGetCredentialFailure
import com.clerk.api.log.ClerkLogger
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.catchingClerkResult
import com.clerk.api.signin.SignIn
import com.clerk.api.signup.SignUp
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential

internal class GoogleSignInService(
  @Suppress("DEPRECATION")
  val googleCredentialManager: GoogleCredentialManager = GoogleCredentialManagerImpl()
) {

  suspend fun signInWithGoogle(
    transferable: Boolean = true,
    unsafeMetadata: Map<String, Any>? = null,
  ): ClerkResult<OAuthResult, ClerkErrorResponse> =
    catchingClerkResult(onException = { ClerkLogger.e("Google sign-in failed: ${it.message}") }) {
      try {
        val result = googleCredentialManager.getSignInWithGoogleCredential()
        handleSignInResult(result.credential, transferable, unsafeMetadata)
      } catch (e: GetCredentialException) {
        ClerkLogger.e("Error retrieving Google ID token: ${e.message}")
        classifyGetCredentialFailure(e, credentialTypes = listOf(SignIn.CredentialType.GOOGLE))
      } catch (e: CredentialFlowException) {
        ClerkLogger.e("Google sign-in cannot start: ${e.message}")
        ClerkResult.unknownFailure(e)
      }
    }

  suspend fun signUpWithGoogle(): ClerkResult<OAuthResult, ClerkErrorResponse> =
    catchingClerkResult(onException = { ClerkLogger.e("Google sign-up failed: ${it.message}") }) {
      try {
        val result = googleCredentialManager.getSignInWithGoogleCredential()
        handleSignUpResult(result.credential)
      } catch (e: GetCredentialException) {
        ClerkLogger.e("Error retrieving Google ID token: ${e.message}")
        classifyGetCredentialFailure(e, credentialTypes = listOf(SignIn.CredentialType.GOOGLE))
      } catch (e: CredentialFlowException) {
        ClerkLogger.e("Google sign-up cannot start: ${e.message}")
        ClerkResult.unknownFailure(e)
      }
    }

  suspend fun handleSignInResult(
    credential: Credential,
    transferable: Boolean = true,
    unsafeMetadata: Map<String, Any>? = null,
  ): ClerkResult<OAuthResult, ClerkErrorResponse> {
    return if (
      credential is CustomCredential &&
        credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
    ) {
      val idToken = googleCredentialManager.getIdTokenFromCredential(credential.data)

      val authResult: ClerkResult<SignIn, ClerkErrorResponse> =
        ClerkApi.signIn.authenticateWithGoogle(token = idToken)

      when (authResult) {
        is ClerkResult.Success -> authResult.signInToOAuthResult()
        is ClerkResult.Failure -> {
          if (
            authResult.error?.errors?.firstOrNull()?.code == "external_account_not_found" &&
              transferable
          ) {
            Clerk.auth
              .createGoogleOneTapSignUp(idToken, unsafeMetadata)
              .signUpToOAuthResultWithTransfer()
          } else {
            authResult.signInToOAuthResult()
          }
        }
      }
    } else {
      ClerkResult.unknownFailure(
        IllegalStateException("Unsupported credential type: ${credential.type}")
      )
    }
  }

  suspend fun handleSignUpResult(
    credential: Credential
  ): ClerkResult<OAuthResult, ClerkErrorResponse> {
    return if (
      credential is CustomCredential &&
        credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
    ) {
      val idToken = googleCredentialManager.getIdTokenFromCredential(credential.data)
      Clerk.auth
        .createSignUp(SignUp.CreateParams.GoogleOneTap(token = idToken))
        .signUpToOAuthResultWithTransfer()
    } else {
      ClerkResult.unknownFailure(
        IllegalStateException("Unsupported credential type: ${credential.type}")
      )
    }
  }
}
