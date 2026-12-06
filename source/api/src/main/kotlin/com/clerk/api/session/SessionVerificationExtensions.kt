package com.clerk.api.session

import com.clerk.api.network.ClerkApi
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.onSuccess
import com.clerk.api.network.serialization.toFormFields
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Starts an in-session reverification flow. */
public suspend fun Session.startVerification(
  level: SessionVerification.Level
): ClerkResult<SessionVerification, ClerkErrorResponse> {
  return ClerkApi.session.startVerification(
    sessionId = id,
    params = Session.StartVerificationParams(level = level.value).toFormFields(),
  )
}

internal suspend fun Session.prepareFirstFactorVerification(
  strategy: String,
  emailAddressId: String? = null,
  phoneNumberId: String? = null,
  enterpriseConnectionId: String? = null,
  redirectUrl: String? = null,
): ClerkResult<SessionVerification, ClerkErrorResponse> {
  return prepareFirstFactorVerification(
    Session.PrepareFirstFactorParams(
      strategy = strategy,
      emailAddressId = emailAddressId,
      phoneNumberId = phoneNumberId,
      enterpriseConnectionId = enterpriseConnectionId,
      redirectUrl = redirectUrl,
    )
  )
}

internal suspend fun Session.prepareFirstFactorVerification(
  params: Session.PrepareFirstFactorParams
): ClerkResult<SessionVerification, ClerkErrorResponse> {
  return ClerkApi.session.prepareFirstFactorVerification(
    sessionId = id,
    params = params.toFormFields(),
  )
}

internal suspend fun Session.attemptFirstFactorVerification(
  params: Session.AttemptFirstFactorParams
): ClerkResult<SessionVerification, ClerkErrorResponse> {
  return attemptResettingTokens {
    ClerkApi.session.attemptFirstFactorVerification(sessionId = id, params = params.toFormFields())
  }
}

internal suspend fun Session.attemptFirstFactorVerification(
  strategy: String,
  code: String? = null,
  password: String? = null,
  publicKeyCredential: String? = null,
): ClerkResult<SessionVerification, ClerkErrorResponse> {
  val params =
    when {
      password != null -> Session.AttemptFirstFactorParams.Password(password = password)
      publicKeyCredential != null ->
        Session.AttemptFirstFactorParams.Passkey(publicKeyCredential = publicKeyCredential)
      code != null -> Session.AttemptFirstFactorParams.Code(strategy = strategy, code = code)
      else -> error("One of code, password, or publicKeyCredential is required")
    }

  return attemptFirstFactorVerification(params)
}

internal suspend fun Session.prepareSecondFactorVerification(
  strategy: String,
  phoneNumberId: String? = null,
): ClerkResult<SessionVerification, ClerkErrorResponse> {
  return prepareSecondFactorVerification(
    Session.PrepareSecondFactorParams(strategy = strategy, phoneNumberId = phoneNumberId)
  )
}

internal suspend fun Session.prepareSecondFactorVerification(
  params: Session.PrepareSecondFactorParams
): ClerkResult<SessionVerification, ClerkErrorResponse> {
  return ClerkApi.session.prepareSecondFactorVerification(
    sessionId = id,
    params = params.toFormFields(),
  )
}

internal suspend fun Session.attemptSecondFactorVerification(
  strategy: String,
  code: String? = null,
  publicKeyCredential: String? = null,
): ClerkResult<SessionVerification, ClerkErrorResponse> {
  val params =
    when {
      publicKeyCredential != null ->
        Session.AttemptSecondFactorParams.Passkey(publicKeyCredential = publicKeyCredential)
      code != null -> Session.AttemptSecondFactorParams.Code(strategy = strategy, code = code)
      else -> error("One of code or publicKeyCredential is required")
    }

  return attemptSecondFactorVerification(params)
}

internal suspend fun Session.attemptSecondFactorVerification(
  params: Session.AttemptSecondFactorParams
): ClerkResult<SessionVerification, ClerkErrorResponse> {
  return attemptResettingTokens {
    ClerkApi.session.attemptSecondFactorVerification(sessionId = id, params = params.toFormFields())
  }
}

private suspend fun Session.attemptResettingTokens(
  attempt: suspend () -> ClerkResult<SessionVerification, ClerkErrorResponse>
): ClerkResult<SessionVerification, ClerkErrorResponse> {
  currentCoroutineContext().ensureActive()
  val result = withContext(NonCancellable) { attempt().onSuccess(::invalidateTokensIfComplete) }
  currentCoroutineContext().ensureActive()
  return result
}

private fun Session.invalidateTokensIfComplete(verification: SessionVerification) {
  if (verification.status == SessionVerification.Status.COMPLETE) {
    SessionTokenFetcher.shared.invalidateSession(id)
  }
}
