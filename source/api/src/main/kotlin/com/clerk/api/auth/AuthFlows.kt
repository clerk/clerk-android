package com.clerk.api.auth

import com.clerk.api.Clerk
import com.clerk.api.auth.types.Strategy as AuthStrategy
import com.clerk.api.biometriccredential.BiometricCredentials
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.toFormFields
import com.clerk.api.signin.SignIn
import com.clerk.api.signup.SignUp
import com.clerk.api.signup.toUnsafeMetadataJsonString
import com.clerk.api.sso.OAuthResult
import com.clerk.api.sso.SSOService

/*
 * Canonical implementations of the operations that have an entry point on both `Clerk.auth` and
 * `SignIn` / `SignUp`. Each `Clerk.auth` method builds the same typed params the older entry
 * point accepts and calls one of these, so the two layers cannot drift apart again.
 */

/** Creates a sign-in. Backs `Clerk.auth.signIn*` and `SignIn.create(CreateParams.Strategy)`. */
internal suspend fun Auth.createSignIn(
  params: SignIn.CreateParams.Strategy
): ClerkResult<SignIn, ClerkErrorResponse> = reportingFailures {
  when (params) {
    is SignIn.CreateParams.Strategy.Passkey -> signInWithPasskey()
    is SignIn.CreateParams.Strategy.BiometricCredential ->
      BiometricCredentials.signIn(
        id = params.id,
        identifierHint = params.identifierHint,
        promptTitle = params.promptTitle,
        promptSubtitle = params.promptSubtitle,
      )
    is SignIn.CreateParams.Strategy.Transfer ->
      postSignIn(mapOf(AuthStrategy.Transfer.value to "true"))
    is SignIn.CreateParams.Strategy.EmailCode,
    is SignIn.CreateParams.Strategy.PhoneCode,
    is SignIn.CreateParams.Strategy.Password,
    is SignIn.CreateParams.Strategy.ResetPasswordEmailCode,
    is SignIn.CreateParams.Strategy.ResetPasswordPhoneCode,
    is SignIn.CreateParams.Strategy.Ticket,
    is SignIn.CreateParams.Strategy.Identifier -> postSignIn(params.toFormFields())
  }
}

/**
 * Creates a sign-in from raw fields, adding the current locale. Unlike the deprecated public
 * `SignIn.create(Map)`, which sends the map as given, this always sends `locale`.
 */
internal suspend fun Auth.postSignIn(
  fields: Map<String, String>
): ClerkResult<SignIn, ClerkErrorResponse> = reportingFailures {
  ClerkApi.signIn.createSignIn(fields + ("locale" to Clerk.locale.value.orEmpty()))
}

/**
 * Starts an OAuth or Enterprise SSO sign-in redirect. Backs `Clerk.auth.signInWithOAuth`,
 * `Clerk.auth.signInWithEnterpriseSso` and `SignIn.authenticateWithRedirect`.
 */
internal suspend fun Auth.authenticateSignInWithRedirect(
  params: SignIn.AuthenticateWithRedirectParams,
  transferable: Boolean,
  unsafeMetadata: Map<String, Any>? = null,
): ClerkResult<OAuthResult, ClerkErrorResponse> = reportingFailures {
  SSOService.authenticateWithRedirect(
    strategy =
      when (params) {
        is SignIn.AuthenticateWithRedirectParams.EnterpriseSSO -> params.strategy
        is SignIn.AuthenticateWithRedirectParams.OAuth -> params.provider.strategy
      },
    redirectUrl = params.redirectUrl,
    identifier = params.identifier,
    emailAddress = params.emailAddress,
    legalAccepted = params.legalAccepted,
    transferable = transferable,
    enterpriseConnectionId =
      (params as? SignIn.AuthenticateWithRedirectParams.EnterpriseSSO)?.enterpriseConnectionId,
    unsafeMetadata = unsafeMetadata,
  )
}

/** Creates a sign-up. Backs `Clerk.auth.signUp*` and `SignUp.create(CreateParams)`. */
internal suspend fun Auth.createSignUp(
  params: SignUp.CreateParams
): ClerkResult<SignUp, ClerkErrorResponse> {
  val fields =
    when (params) {
      is SignUp.CreateParams.None -> emptyMap()
      is SignUp.CreateParams.Transfer -> mapOf(AuthStrategy.Transfer.value to "true")
      is SignUp.CreateParams.Ticket ->
        mapOf("strategy" to AuthStrategy.Ticket.value, "ticket" to params.ticket)
      is SignUp.CreateParams.GoogleOneTap -> googleOneTapSignUpFields(params.token, null)
      is SignUp.CreateParams.Standard -> params.toFormFields()
    }
  return postSignUp(fields)
}

/** Creates the sign-up a Google One Tap sign-in transfers into, with [unsafeMetadata] if given. */
internal suspend fun Auth.createGoogleOneTapSignUp(
  token: String,
  unsafeMetadata: Map<String, Any>?,
): ClerkResult<SignUp, ClerkErrorResponse> =
  postSignUp(googleOneTapSignUpFields(token, unsafeMetadata))

private fun googleOneTapSignUpFields(token: String, unsafeMetadata: Map<String, Any>?) = buildMap {
  put("strategy", AuthStrategy.GoogleOneTap.value)
  put("token", token)
  unsafeMetadata?.let { put("unsafe_metadata", toUnsafeMetadataJsonString(it)) }
}

/**
 * Creates a sign-up from raw fields, adding the current locale. Unlike the deprecated public
 * `SignUp.create(Map)`, which sends the map as given, this always sends `locale`.
 */
internal suspend fun Auth.postSignUp(
  fields: Map<String, String>
): ClerkResult<SignUp, ClerkErrorResponse> = reportingFailures {
  ClerkApi.signUp.createSignUp(fields + ("locale" to Clerk.locale.value.orEmpty()))
}

/**
 * Starts an OAuth or Enterprise SSO sign-up redirect. Backs `Clerk.auth.signUpWithOAuth`,
 * `Clerk.auth.signUpWithEnterpriseSso` and `SignUp.authenticateWithRedirect`.
 */
internal suspend fun Auth.authenticateSignUpWithRedirect(
  params: SignUp.AuthenticateWithRedirectParams
): ClerkResult<OAuthResult, ClerkErrorResponse> = reportingFailures {
  SSOService.authenticateSignUpWithRedirect(
    strategy =
      when (params) {
        is SignUp.AuthenticateWithRedirectParams.EnterpriseSSO -> params.strategy
        is SignUp.AuthenticateWithRedirectParams.OAuth -> params.provider.strategy
      },
    redirectUrl = params.redirectUrl,
    identifier = params.identifier,
    emailAddress = params.emailAddress,
    legalAccepted = params.legalAccepted,
    unsafeMetadata = params.unsafeMetadata,
    enterpriseConnectionId =
      (params as? SignUp.AuthenticateWithRedirectParams.EnterpriseSSO)?.enterpriseConnectionId,
  )
}
