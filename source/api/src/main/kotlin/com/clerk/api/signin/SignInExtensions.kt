@file:Suppress("unused", "TooManyFunctions")

package com.clerk.api.signin

import com.clerk.api.Clerk
import com.clerk.api.auth.builders.CodeChannel
import com.clerk.api.auth.builders.SendCodeBuilder
import com.clerk.api.auth.reportingFailures
import com.clerk.api.auth.types.MfaType
import com.clerk.api.auth.types.Strategy
import com.clerk.api.magiclink.NativeMagicLinkService
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.model.environment.PreferredSignInStrategy
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.network.model.factor.FactorComparators
import com.clerk.api.network.model.factor.isResetFactor
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.suspendingFlatMap
import com.clerk.api.sso.OAuthProvider
import com.clerk.api.sso.OAuthResult
import com.clerk.api.sso.RedirectConfiguration
import com.clerk.api.sso.SSOService

// region Factor Selection Extensions

/**
 * Retrieves a list of alternative first factors for the current sign-in attempt, excluding the
 * specified factor and certain strategy types.
 *
 * This function filters the [SignIn.supportedFirstFactors] to provide alternative options for
 * first-factor authentication. It excludes the currently provided [factor], reset factors, OAuth,
 * Enterprise SSO, and SAML strategies. The remaining factors are then sorted based on a predefined
 * order, with unknown strategies placed at the end.
 *
 * @param factor The [Factor] to exclude from the list of alternatives.
 * @return A [List] of alternative [Factor] objects, sorted by preference. Returns an empty list if
 *   no suitable alternatives are found or if [SignIn.supportedFirstFactors] is null.
 */
public fun SignIn.alternativeFirstFactors(factor: Factor? = null): List<Factor> {
  val firstFactors = supportedFirstFactors?.filter {
    it != factor &&
      !it.isResetFactor() &&
      it.strategyType !is Strategy.OAuth &&
      it.strategyType !is Strategy.OAuthToken &&
      it.strategyType != Strategy.EnterpriseSso &&
      it.strategyType != Strategy.Saml
  }
  return (firstFactors ?: emptyList()).sortedWith(FactorComparators.allStrategiesButtonsComparator)
}

/**
 * Returns a list of alternative second factors, sorted by a predefined order, excluding the
 * provided factor.
 *
 * This function filters the [SignIn.supportedSecondFactors] to remove the specified [factor] and
 * then sorts the remaining factors based on the `strategySortOrderBackupCodePref` list. Factors not
 * found in the sort order list are placed at the end.
 *
 * @param factor The factor to exclude from the returned list.
 * @return A list of alternative second factors, sorted according to the predefined order.
 */
public fun SignIn.alternativeSecondFactors(factor: Factor): List<Factor> {
  return supportedSecondFactors
    ?.filter { it != factor }
    .orEmpty()
    .sortedWith(comparator = FactorComparators.backupCodePrefComparator)
}

/**
 * Determines the starting first factor for a sign-in attempt based on the preferred sign-in
 * strategy.
 *
 * This property inspects the `preferredSignInStrategy` from the Clerk environment's display
 * configuration.
 * - If the preferred strategy is `PASSWORD`, it returns the result of
 *   [factorWhenPasswordIsPreferred].
 * - Otherwise (implying an OTP-based preference), it returns the result of
 *   [factorWhenOtpIsPreferred].
 *
 * @return The [Factor] to be presented as the initial first factor, or `null` if no suitable factor
 *   is found.
 */
public val SignIn.startingFirstFactor: Factor?
  get() =
    when (Clerk.environment?.displayConfig?.preferredSignInStrategy) {
      PreferredSignInStrategy.PASSWORD -> this.factorWhenPasswordIsPreferred
      else -> this.factorWhenOtpIsPreferred
    }

public val SignIn.startingSecondFactor: Factor?
  get() {
    supportedSecondFactors
      ?.firstOrNull { it.strategyType == Strategy.Passkey }
      ?.let {
        return it
      }
    supportedSecondFactors
      ?.firstOrNull { it.strategyType == Strategy.Totp }
      ?.let {
        return it
      }
    supportedSecondFactors
      ?.firstOrNull { it.strategyType == Strategy.PhoneCode }
      ?.let {
        return it
      }
    return supportedSecondFactors?.firstOrNull()
  }

private val SignIn.factorWhenPasswordIsPreferred: Factor?
  get() {
    val availableFirstFactors = supportedFirstFactors ?: return null

    availableFirstFactors
      .firstOrNull { it.strategyType == Strategy.Passkey }
      ?.let {
        return it
      }

    availableFirstFactors
      .firstOrNull { it.strategyType == Strategy.Password }
      ?.let {
        return it
      }

    availableFirstFactors.emailLinkFactorForIdentifier(identifier)?.let {
      return it
    }

    val sorted = availableFirstFactors.sortedWith(FactorComparators.passwordPrefComparator)
    return availableFirstFactors.firstOrNull { it.safeIdentifier == identifier }
      ?: sorted.firstOrNull()
  }

private val SignIn.factorWhenOtpIsPreferred: Factor?
  get() {
    val availableFirstFactors = supportedFirstFactors ?: return null

    availableFirstFactors
      .firstOrNull { it.strategyType == Strategy.Passkey }
      ?.let {
        return it
      }

    availableFirstFactors.emailLinkFactorForIdentifier(identifier)?.let {
      return it
    }

    val sorted = availableFirstFactors.sortedWith(FactorComparators.otpPrefComparator)
    return sorted.firstOrNull { it.safeIdentifier == identifier } ?: sorted.firstOrNull()
  }

private fun List<Factor>.emailLinkFactorForIdentifier(identifier: String?): Factor? {
  val isEmailIdentifier = !identifier.isNullOrBlank() && identifier.contains("@")
  val matchingEmailFactor =
    if (isEmailIdentifier) {
      firstOrNull { it.isEmailFactor && it.safeIdentifier == identifier }
    } else {
      null
    }

  return when {
    !isEmailIdentifier -> null
    matchingEmailFactor == null -> singleOrNull { it.strategyType == Strategy.EmailLink }
    else ->
      firstOrNull {
        it.strategyType == Strategy.EmailLink && it.hasSameIdentityAs(matchingEmailFactor)
      } ?: matchingEmailFactor.takeIf { it.strategyType == Strategy.EmailLink }
  }
}

private val Factor.isEmailFactor: Boolean
  get() = strategyType == Strategy.EmailLink || strategyType == Strategy.EmailCode

private fun Factor.hasSameIdentityAs(other: Factor): Boolean {
  return (!emailAddressId.isNullOrBlank() && emailAddressId == other.emailAddressId) ||
    (!phoneNumberId.isNullOrBlank() && phoneNumberId == other.phoneNumberId) ||
    (!safeIdentifier.isNullOrBlank() && safeIdentifier == other.safeIdentifier)
}

// endregion

// region Auth Namespace Extension Functions

/**
 * Continues a prepared redirect verification.
 *
 * Use this after a sign-in has prepared a first factor that returned an
 * `externalVerificationRedirectUrl`, such as Enterprise SSO. Most callers should use
 * [authenticateWithOAuth] or [authenticateWithEnterpriseSso], which prepare the factor and then
 * call this.
 *
 * The redirect must have been prepared by this SDK in the current process (for example with
 * [prepareFirstFactor]); otherwise its callback cannot be verified and this returns a failure
 * without launching the browser. Prepare the first factor again in that case.
 *
 * @param transferable Whether this authentication flow allows transferring to a sign-up if the user
 *   doesn't have an account. Defaults to `true`.
 * @param legalAccepted Whether the user has accepted the instance's legal terms. A sign-in does not
 *   take it, so it is sent only if the flow transfers to a sign-up. Defaults to `null`, which sends
 *   nothing.
 * @param unsafeMetadata Custom metadata attached to the user if the flow transfers to a sign-up.
 *   Clerk does not validate it, so it must not hold sensitive information.
 * @return A [ClerkResult] containing the redirect authentication result on success, or a
 *   [ClerkErrorResponse] on failure.
 */
public suspend fun SignIn.authenticateWithPreparedRedirect(
  transferable: Boolean = true,
  legalAccepted: Boolean? = null,
  unsafeMetadata: Map<String, Any>? = null,
): ClerkResult<OAuthResult, ClerkErrorResponse> =
  Clerk.auth.reportingFailures {
    val externalVerificationRedirectUrl =
      firstFactorVerification?.externalVerificationRedirectUrl
        ?: return@reportingFailures ClerkResult.unknownFailure(
          IllegalStateException("External verification redirect URL is missing")
        )

    SSOService.authenticateWithPreparedRedirect(
      externalVerificationRedirectUrl = externalVerificationRedirectUrl,
      transferable = transferable,
      legalAccepted = legalAccepted,
      unsafeMetadata = unsafeMetadata,
    )
  }

@Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
public suspend fun SignIn.authenticateWithPreparedRedirect(
  transferable: Boolean = true,
  legalAccepted: Boolean? = null,
): ClerkResult<OAuthResult, ClerkErrorResponse> =
  authenticateWithPreparedRedirect(transferable, legalAccepted, unsafeMetadata = null)

@Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
public suspend fun SignIn.authenticateWithPreparedRedirect(
  transferable: Boolean = true
): ClerkResult<OAuthResult, ClerkErrorResponse> =
  authenticateWithPreparedRedirect(transferable = transferable, legalAccepted = null)

/**
 * Continues this sign-in with an OAuth provider.
 *
 * Use this when the user has already entered an identifier and then picks a social provider, so the
 * existing sign-in attempt is kept. To start a fresh OAuth sign-in, use
 * [com.clerk.api.auth.Auth.signInWithOAuth].
 *
 * @param provider The OAuth provider to authenticate with.
 * @param transferable Whether the flow may turn into a sign-up when the provider account has no
 *   Clerk user yet. Defaults to `true`.
 * @param redirectUrl The native callback URL. Defaults to the callback registered by the SDK. A
 *   custom value needs an intent filter that routes it to `com.clerk.api.sso.SSOReceiverActivity`
 *   in the application manifest.
 * @param legalAccepted Whether the user has accepted the instance's legal terms. A sign-in does not
 *   take it, so it is sent only if the flow transfers to a sign-up. Defaults to `null`, which sends
 *   nothing.
 * @param unsafeMetadata Custom metadata attached to the user if the flow transfers to a sign-up.
 *   Clerk does not validate it, so it must not hold sensitive information.
 * @return A [ClerkResult] containing the redirect authentication result on success, or a
 *   [ClerkErrorResponse] on failure.
 */
public suspend fun SignIn.authenticateWithOAuth(
  provider: OAuthProvider,
  transferable: Boolean = true,
  redirectUrl: String = RedirectConfiguration.DEFAULT_REDIRECT_URL,
  legalAccepted: Boolean? = null,
  unsafeMetadata: Map<String, Any>? = null,
): ClerkResult<OAuthResult, ClerkErrorResponse> =
  authenticateWithRedirectFactor(
    SignIn.PrepareFirstFactorParams.OAuth(strategy = provider.strategy, redirectUrl = redirectUrl),
    transferable,
    legalAccepted,
    unsafeMetadata,
  )

@Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
public suspend fun SignIn.authenticateWithOAuth(
  provider: OAuthProvider,
  transferable: Boolean = true,
  redirectUrl: String = RedirectConfiguration.DEFAULT_REDIRECT_URL,
  legalAccepted: Boolean? = null,
): ClerkResult<OAuthResult, ClerkErrorResponse> =
  authenticateWithOAuth(provider, transferable, redirectUrl, legalAccepted, unsafeMetadata = null)

@Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
public suspend fun SignIn.authenticateWithOAuth(
  provider: OAuthProvider,
  transferable: Boolean = true,
  redirectUrl: String = RedirectConfiguration.DEFAULT_REDIRECT_URL,
): ClerkResult<OAuthResult, ClerkErrorResponse> =
  authenticateWithOAuth(provider, transferable, redirectUrl, legalAccepted = null)

/**
 * Continues this sign-in with Enterprise SSO.
 *
 * Use this when the sign-in's identifier belongs to an Enterprise SSO connection, for example when
 * [SignIn.supportedFirstFactors] contains `enterprise_sso` after the user entered their email.
 *
 * @param transferable Whether the flow may turn into a sign-up when the user has no Clerk account
 *   yet. Defaults to `true`.
 * @param redirectUrl The native callback URL. Defaults to the callback registered by the SDK. A
 *   custom value needs an intent filter that routes it to `com.clerk.api.sso.SSOReceiverActivity`
 *   in the application manifest.
 * @param enterpriseConnectionId The enterprise connection to use when more than one matches the
 *   email address. Pass the [com.clerk.api.network.model.factor.Factor.enterpriseConnectionId] of
 *   one of the `enterprise_sso` factors in [SignIn.supportedFirstFactors].
 * @param legalAccepted Whether the user has accepted the instance's legal terms. A sign-in does not
 *   take it, so it is sent only if the flow transfers to a sign-up. Defaults to `null`, which sends
 *   nothing.
 * @param unsafeMetadata Custom metadata attached to the user if the flow transfers to a sign-up.
 *   Clerk does not validate it, so it must not hold sensitive information.
 * @return A [ClerkResult] containing the redirect authentication result on success, or a
 *   [ClerkErrorResponse] on failure.
 */
public suspend fun SignIn.authenticateWithEnterpriseSso(
  transferable: Boolean = true,
  redirectUrl: String = RedirectConfiguration.DEFAULT_REDIRECT_URL,
  enterpriseConnectionId: String? = null,
  legalAccepted: Boolean? = null,
  unsafeMetadata: Map<String, Any>? = null,
): ClerkResult<OAuthResult, ClerkErrorResponse> =
  authenticateWithRedirectFactor(
    SignIn.PrepareFirstFactorParams.EnterpriseSSO(
      redirectUrl = redirectUrl,
      enterpriseConnectionId = enterpriseConnectionId,
    ),
    transferable,
    legalAccepted,
    unsafeMetadata,
  )

@Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
public suspend fun SignIn.authenticateWithEnterpriseSso(
  transferable: Boolean = true,
  redirectUrl: String = RedirectConfiguration.DEFAULT_REDIRECT_URL,
  enterpriseConnectionId: String? = null,
  legalAccepted: Boolean? = null,
): ClerkResult<OAuthResult, ClerkErrorResponse> =
  authenticateWithEnterpriseSso(
    transferable,
    redirectUrl,
    enterpriseConnectionId,
    legalAccepted,
    unsafeMetadata = null,
  )

@Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
public suspend fun SignIn.authenticateWithEnterpriseSso(
  transferable: Boolean = true,
  redirectUrl: String = RedirectConfiguration.DEFAULT_REDIRECT_URL,
): ClerkResult<OAuthResult, ClerkErrorResponse> =
  authenticateWithEnterpriseSso(transferable, redirectUrl, legalAccepted = null)

private suspend fun SignIn.authenticateWithRedirectFactor(
  params: SignIn.PrepareFirstFactorParams,
  transferable: Boolean,
  legalAccepted: Boolean?,
  unsafeMetadata: Map<String, Any>?,
): ClerkResult<OAuthResult, ClerkErrorResponse> =
  Clerk.auth.reportingFailures {
    when (val prepared = prepareFirstFactorImpl(params)) {
      is ClerkResult.Failure -> prepared
      is ClerkResult.Success ->
        prepared.value.authenticateWithPreparedRedirect(transferable, legalAccepted, unsafeMetadata)
    }
  }

/**
 * Sends a verification code to the specified email or phone.
 *
 * The code is sent to the first factor whose identifier matches [SendCodeBuilder.email] or
 * [SendCodeBuilder.phone]. When the sign-in only exposes a masked identifier for its single
 * matching factor (for example after identifying by username), that factor is used as long as the
 * mask's visible characters agree with the requested identifier.
 *
 * @param block Builder block to configure where to send the code.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure. Fails without contacting Clerk when no first factor matches.
 *
 * ### Example usage:
 * ```kotlin
 * signIn.sendCode { email = "user@email.com" }
 * // or
 * signIn.sendCode { phone = "+1234567890" }
 * ```
 */
public suspend fun SignIn.sendCode(
  block: SendCodeBuilder.() -> Unit
): ClerkResult<SignIn, ClerkErrorResponse> {
  val channel = SendCodeBuilder().apply(block).channel()

  return Clerk.auth.reportingFailures {
    channel.suspendingFlatMap { channel ->
      when (channel) {
        is CodeChannel.Email -> {
          val factor = firstFactorFor(listOf(Strategy.EmailCode), channel.value, ::normalizeEmail)
          val emailAddressId =
            factor?.emailAddressId ?: return@reportingFailures noMatchingFactor(Strategy.EmailCode)
          prepareFirstFactorImpl(SignIn.PrepareFirstFactorParams.EmailCode(emailAddressId))
        }
        is CodeChannel.Phone -> {
          val factor = firstFactorFor(listOf(Strategy.PhoneCode), channel.value, ::normalizePhone)
          val phoneNumberId =
            factor?.phoneNumberId ?: return@reportingFailures noMatchingFactor(Strategy.PhoneCode)
          prepareFirstFactorImpl(SignIn.PrepareFirstFactorParams.PhoneCode(phoneNumberId))
        }
      }
    }
  }
}

/**
 * Finds the first factor of one of [strategies] that belongs to [value].
 *
 * Clerk masks identifiers the user has not typed in this sign-in, so the caller cannot know the
 * masked form. When no identifier matches exactly, this falls back to the masked factors whose
 * visible characters agree with [value], as long as they all belong to one email address or phone
 * number. Factors without any identifier are used when they all belong to one destination.
 */
private fun SignIn.firstFactorFor(
  strategies: List<Strategy>,
  value: String,
  normalize: (String) -> String,
): Factor? {
  val candidates = supportedFirstFactors.orEmpty().filter { it.strategyType in strategies }
  fun preferred(factors: List<Factor>): Factor? = strategies.firstNotNullOfOrNull { strategy ->
    factors.firstOrNull { it.strategyType == strategy }
  }

  val exact = candidates.filter { factor ->
    factor.safeIdentifier?.let { sameIdentifier(it, value, normalize) } == true
  }
  val maskMatching = candidates.filter { factor ->
    val masked = factor.safeIdentifier
    masked != null && MASK_CHARACTER in masked && maskAllows(masked, value, normalize)
  }
  val unidentified = candidates.all { it.safeIdentifier.isNullOrBlank() }
  return when {
    exact.isNotEmpty() -> preferred(exact)
    maskMatching.isNotEmpty() ->
      preferred(maskMatching)?.takeIf { maskMatching.targets().size == 1 }
    unidentified -> preferred(candidates)?.takeIf { candidates.targets().size == 1 }
    else -> null
  }
}

private fun List<Factor>.targets(): Set<String?> =
  mapTo(mutableSetOf()) {
    it.emailAddressId ?: it.phoneNumberId
  }

private fun sameIdentifier(a: String, b: String, normalize: (String) -> String): Boolean {
  val normalized = normalize(a)
  return normalized.isNotEmpty() && normalized == normalize(b)
}

/** Whether [value] fits [masked], where each run of [MASK_CHARACTER] stands for any characters. */
private fun maskAllows(masked: String, value: String, normalize: (String) -> String): Boolean {
  val pattern =
    normalize(masked).split(MASK_CHARACTER).joinToString(".*") { Regex.escape(it) }.toRegex()
  return pattern.matches(normalize(value))
}

private fun normalizeEmail(email: String): String = email.trim().lowercase()

private fun normalizePhone(phone: String): String = phone.filter {
  it.isDigit() || it == MASK_CHARACTER
}

private fun noMatchingFactor(strategy: Strategy): ClerkResult.Failure<ClerkErrorResponse> =
  invalidPrepareState(
    code = FIRST_FACTOR_STRATEGY_NOT_SUPPORTED,
    longMessage = "No ${strategy.value} first factor matches the requested identifier",
  )

private const val MASK_CHARACTER = '*'

/**
 * Sends a verification link to the user's email address for first factor authentication.
 *
 * This is a convenience method that prepares the email link verification strategy. The link will be
 * sent to the email address associated with the sign-in. After the user opens the link, handle the
 * deep link callback with [com.clerk.api.auth.Auth.handle].
 *
 * @param emailAddressId Optional ID of the email address to send the link to. If not provided, the
 *   email address ID will be automatically retrieved from the supported first factors.
 * @param redirectUri The URI the link opens. Defaults to the SDK's email-link callback. A custom
 *   value must be handled by the app and forwarded to [com.clerk.api.auth.Auth.handle].
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure.
 */
public suspend fun SignIn.sendEmailLink(
  emailAddressId: String? = null,
  redirectUri: String? = null,
): ClerkResult<SignIn, ClerkErrorResponse> {
  val emailId =
    emailAddressId
      ?: supportedFirstFactors?.find { it.strategyType == Strategy.EmailLink }?.emailAddressId
  val supportedFirstFactorStrategies = supportedFirstFactors?.map { it.strategyType }.orEmpty()
  return Clerk.auth.reportingFailures {
    when {
      status != SignIn.Status.NEEDS_FIRST_FACTOR ->
        invalidPrepareState(
          code = "sign_in_status_invalid",
          longMessage = "Cannot prepare first factor while sign-in status is ${status.name}",
        )
      Strategy.EmailLink !in supportedFirstFactorStrategies ->
        invalidPrepareState(
          code = FIRST_FACTOR_STRATEGY_NOT_SUPPORTED,
          longMessage = "${Strategy.EmailLink.value} is not supported for this sign-in attempt",
        )
      emailId == null ->
        invalidPrepareState(
          code = FIRST_FACTOR_STRATEGY_NOT_SUPPORTED,
          longMessage = "No email address found for email_link strategy",
        )
      else -> NativeMagicLinkService.prepareSignInEmailLink(this, emailId, redirectUri)
    }
  }
}

@Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
public suspend fun SignIn.sendEmailLink(
  emailAddressId: String? = null
): ClerkResult<SignIn, ClerkErrorResponse> = sendEmailLink(emailAddressId, redirectUri = null)

/**
 * Verifies the first factor with the provided code.
 *
 * The verification channel (email or phone) is automatically inferred from the
 * [SignIn.firstFactorVerification] state.
 *
 * @param code The verification code to verify.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure.
 *
 * ### Example usage:
 * ```kotlin
 * signIn.verifyCode("123456")
 * ```
 */
public suspend fun SignIn.verifyCode(code: String): ClerkResult<SignIn, ClerkErrorResponse> {
  val strategy = firstFactorVerification?.strategyType ?: Strategy.EmailCode

  val params =
    when (strategy) {
      Strategy.PhoneCode -> SignIn.AttemptFirstFactorParams.PhoneCode(code = code)
      Strategy.ResetPasswordEmailCode ->
        SignIn.AttemptFirstFactorParams.ResetPasswordEmailCode(code = code)
      Strategy.ResetPasswordPhoneCode ->
        SignIn.AttemptFirstFactorParams.ResetPasswordPhoneCode(code = code)
      else -> SignIn.AttemptFirstFactorParams.EmailCode(code = code)
    }

  return attemptFirstFactor(params)
}

/**
 * Verifies the first factor with a password.
 *
 * @param password The password to verify.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure.
 *
 * ### Example usage:
 * ```kotlin
 * signIn.verifyWithPassword("secretpassword")
 * ```
 */
public suspend fun SignIn.verifyWithPassword(
  password: String
): ClerkResult<SignIn, ClerkErrorResponse> {
  val params = SignIn.AttemptFirstFactorParams.Password(password = password)
  return attemptFirstFactor(params)
}

/**
 * Verifies the first factor with a passkey credential.
 *
 * @param credential The passkey credential for authentication.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure.
 *
 * ### Example usage:
 * ```kotlin
 * signIn.verifyWithPasskey(credential)
 * ```
 */
public suspend fun SignIn.verifyWithPasskey(
  credential: String
): ClerkResult<SignIn, ClerkErrorResponse> {
  val params = SignIn.AttemptFirstFactorParams.Passkey(publicKeyCredential = credential)
  return attemptFirstFactor(params)
}

/**
 * Verifies MFA with the provided code and type.
 *
 * @param code The MFA verification code.
 * @param type The type of MFA being verified.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure.
 *
 * ### Example usage:
 * ```kotlin
 * signIn.verifyMfaCode("123456", MfaType.PHONE_CODE)
 * signIn.verifyMfaCode("123456", MfaType.TOTP)
 * signIn.verifyMfaCode("backup123", MfaType.BACKUP_CODE)
 * ```
 */
public suspend fun SignIn.verifyMfaCode(
  code: String,
  type: MfaType,
): ClerkResult<SignIn, ClerkErrorResponse> {
  val params =
    when (type) {
      MfaType.PHONE_CODE -> SignIn.AttemptSecondFactorParams.PhoneCode(code = code)
      MfaType.EMAIL_CODE -> SignIn.AttemptSecondFactorParams.EmailCode(code = code)
      MfaType.TOTP -> SignIn.AttemptSecondFactorParams.TOTP(code = code)
      MfaType.BACKUP_CODE -> SignIn.AttemptSecondFactorParams.BackupCode(code = code)
    }

  return attemptSecondFactorImpl(params)
}

/**
 * Sends a password reset verification code.
 *
 * @param block Builder block to configure where to send the reset code.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure.
 *
 * ### Example usage:
 * ```kotlin
 * signIn.sendResetPasswordCode { email = "user@email.com" }
 * // or
 * signIn.sendResetPasswordCode { phone = "+1234567890" }
 * ```
 */
public suspend fun SignIn.sendResetPasswordCode(
  block: SendCodeBuilder.() -> Unit
): ClerkResult<SignIn, ClerkErrorResponse> {
  val channel = SendCodeBuilder().apply(block).channel()

  return Clerk.auth.reportingFailures {
    channel.suspendingFlatMap { channel ->
      when (channel) {
        is CodeChannel.Email -> {
          val factor =
            firstFactorFor(
              listOf(Strategy.ResetPasswordEmailCode, Strategy.EmailCode),
              channel.value,
              ::normalizeEmail,
            )
          val emailAddressId =
            factor?.emailAddressId
              ?: return@reportingFailures noMatchingFactor(Strategy.ResetPasswordEmailCode)
          sendResetPasswordEmailCode(emailAddressId)
        }
        is CodeChannel.Phone -> {
          val factor =
            firstFactorFor(
              listOf(Strategy.ResetPasswordPhoneCode, Strategy.PhoneCode),
              channel.value,
              ::normalizePhone,
            )
          val phoneNumberId =
            factor?.phoneNumberId
              ?: return@reportingFailures noMatchingFactor(Strategy.ResetPasswordPhoneCode)
          sendResetPasswordPhoneCode(phoneNumberId)
        }
      }
    }
  }
}

/**
 * Sends a password reset code to one of the user's email addresses.
 *
 * @param emailAddressId The ID of the email address, from a `reset_password_email_code` factor in
 *   [SignIn.supportedFirstFactors]. When `null`, the first such factor is used, whichever email
 *   address it belongs to; use [sendResetPasswordCode] to pick the factor by its email address.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure. When [emailAddressId] is `null`, fails without contacting
 *   Clerk if there is no such factor. An explicit [emailAddressId] is sent as given.
 */
public suspend fun SignIn.sendResetPasswordEmailCode(
  emailAddressId: String? = null
): ClerkResult<SignIn, ClerkErrorResponse> =
  Clerk.auth.reportingFailures {
    val id =
      emailAddressId
        ?: supportedFirstFactors
          ?.find { it.strategyType == Strategy.ResetPasswordEmailCode }
          ?.emailAddressId
        ?: return@reportingFailures noMatchingFactor(Strategy.ResetPasswordEmailCode)
    prepareFirstFactorImpl(
      SignIn.PrepareFirstFactorParams.ResetPasswordEmailCode(emailAddressId = id)
    )
  }

/**
 * Sends a password reset code to one of the user's phone numbers.
 *
 * @param phoneNumberId The ID of the phone number, from a `reset_password_phone_code` factor in
 *   [SignIn.supportedFirstFactors]. When `null`, the first such factor is used, whichever phone
 *   number it belongs to; use [sendResetPasswordCode] to pick the factor by its phone number.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure. When [phoneNumberId] is `null`, fails without contacting Clerk
 *   if there is no such factor. An explicit [phoneNumberId] is sent as given.
 */
public suspend fun SignIn.sendResetPasswordPhoneCode(
  phoneNumberId: String? = null
): ClerkResult<SignIn, ClerkErrorResponse> =
  Clerk.auth.reportingFailures {
    val id =
      phoneNumberId
        ?: supportedFirstFactors
          ?.find { it.strategyType == Strategy.ResetPasswordPhoneCode }
          ?.phoneNumberId
        ?: return@reportingFailures noMatchingFactor(Strategy.ResetPasswordPhoneCode)
    prepareFirstFactorImpl(
      SignIn.PrepareFirstFactorParams.ResetPasswordPhoneCode(phoneNumberId = id)
    )
  }

/**
 * Resets the password after verification.
 *
 * @param newPassword The new password to set.
 * @param signOutOfOtherSessions Whether to sign out of other sessions. Defaults to `false`.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure.
 *
 * ### Example usage:
 * ```kotlin
 * signIn.resetPassword(
 *     newPassword = "newpassword",
 *     signOutOfOtherSessions = true
 * )
 * ```
 */
public suspend fun SignIn.resetPassword(
  newPassword: String,
  signOutOfOtherSessions: Boolean = false,
): ClerkResult<SignIn, ClerkErrorResponse> {
  return Clerk.auth.reportingFailures {
    ClerkApi.signIn.resetPassword(id = this.id, password = newPassword, signOutOfOtherSessions)
  }
}

/**
 * Reloads the SignIn from the server.
 *
 * This function can be used to refresh the SignIn object and get the latest status and verification
 * information.
 *
 * @param rotatingTokenNonce Optional nonce for rotating token validation.
 * @return A [ClerkResult] containing the refreshed [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure.
 *
 * ### Example usage:
 * ```kotlin
 * signIn.reload()
 * ```
 */
public suspend fun SignIn.reload(
  rotatingTokenNonce: String? = null
): ClerkResult<SignIn, ClerkErrorResponse> {
  return Clerk.auth.reportingFailures {
    ClerkApi.signIn.fetchSignIn(id = this.id, rotatingTokenNonce = rotatingTokenNonce)
  }
}

// endregion
