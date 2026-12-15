package com.clerk.api.session

import com.clerk.api.Clerk
import com.clerk.api.auth.types.Strategy
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.token.TokenResource
import com.clerk.api.network.model.userdata.PublicUserData
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.UnknownFallbackEnumSerializer
import com.clerk.api.restorecredentials.RestoreCredentials
import com.clerk.api.user.User
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KeepGeneratedSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The Session object is an abstraction over an HTTP session. It models the period of information
 * exchange between a user and the server.
 *
 * The Session object includes methods for recording session activity and ending the session
 * client-side. For security reasons, sessions can also expire server-side.
 *
 * As soon as a User signs in, Clerk creates a Session for the current Client. Clients can have more
 * than one sessions at any point in time, but only one of those sessions will be active.
 *
 * In certain scenarios, a session might be replaced by another one. This is often the case with
 * multi-session applications.
 *
 * All sessions that are expired, removed, replaced, ended or abandoned are not considered valid.
 *
 * The SessionWithActivities object is a modified Session object. It contains most of the
 * information that the Session object stores, adding extra information about the current session's
 * latest activity.
 *
 * The additional data included in the latest activity are useful for analytics purposes. A
 * SessionActivity object will provide information about the user's location, device and browser.
 *
 * While the SessionWithActivities object wraps the most important information around a Session
 * object, the two objects have entirely different methods.
 */
@Serializable
public data class Session(
  val id: String,
  val status: SessionStatus = SessionStatus.UNKNOWN,
  @SerialName("expire_at") val expireAt: Long,
  @SerialName("abandon_at") val abandonAt: Long? = null,
  @SerialName("last_active_at") val lastActiveAt: Long,
  @SerialName("latest_activity") val latestActivity: SessionActivity? = null,
  @SerialName("last_active_organization_id") val lastActiveOrganizationId: String? = null,

  // More future-proof than String?
  val actor: kotlinx.serialization.json.JsonElement? = null,
  val user: User? = null,
  @SerialName("public_user_data") val publicUserData: PublicUserData? = null,
  @SerialName("factor_verification_age") val factorVerificationAge: List<Int>? = null,
  @SerialName("created_at") val createdAt: Long,
  @SerialName("updated_at") val updatedAt: Long,
  @SerialName("current_task") val currentTask: SessionTask? = null,
  val tasks: List<SessionTask> = emptyList(),
  @SerialName("last_active_token") val lastActiveToken: TokenResource? = null,
) {
  @OptIn(ExperimentalSerializationApi::class)
  @KeepGeneratedSerializer
  @Serializable(with = SessionStatus.Serializer::class)
  public enum class SessionStatus {
    @SerialName("abandoned") ABANDONED,
    @SerialName("active") ACTIVE,
    @SerialName("ended") ENDED,
    @SerialName("expired") EXPIRED,
    @SerialName("removed") REMOVED,
    @SerialName("replaced") REPLACED,
    @SerialName("revoked") REVOKED,
    @SerialName("unknown") UNKNOWN,
    @SerialName("pending") PENDING;

    internal object Serializer :
      UnknownFallbackEnumSerializer<SessionStatus>(generatedSerializer(), UNKNOWN)
  }

  /**
   * Returns whether the user has [role] or [permission] in the Active Organization, has the Billing
   * [feature] or is subscribed to the Billing [plan], and reverified within [reverification].
   *
   * Pass one of [role], [permission], [feature], or [plan], optionally with [reverification], or
   * [reverification] alone. When you pass several, all of them must pass. Returns `false` when
   * there is no user or no condition is passed, and for [role] and [permission] when there is no
   * Active Organization. Prefix a [feature] or [plan] slug with `user:` or `org:` to check one
   * payer only. A Subscription change is reflected in [feature] and [plan] checks after the session
   * token refreshes.
   */
  public fun checkAuthorization(
    role: String? = null,
    permission: String? = null,
    feature: String? = null,
    plan: String? = null,
    reverification: ReverificationConfig? = null,
  ): Boolean {
    return SessionAuthorization.evaluate(
      session = this,
      params =
        CheckAuthorizationParams(
          role = role,
          permission = permission,
          feature = feature,
          plan = plan,
          reverification = reverification,
        ),
    )
  }

  @Serializable internal data class StartVerificationParams(val level: String)

  @Serializable
  internal data class PrepareFirstFactorParams(
    val strategy: String,
    @SerialName("email_address_id") val emailAddressId: String? = null,
    @SerialName("phone_number_id") val phoneNumberId: String? = null,
    @SerialName("enterprise_connection_id") val enterpriseConnectionId: String? = null,
    @SerialName("redirect_url") val redirectUrl: String? = null,
    @SerialName("trusted_device_id") val biometricCredentialId: String? = null,
  )

  @Serializable
  internal sealed interface AttemptFirstFactorParams {
    val strategy: String

    @Serializable
    data class Password(
      val password: String,
      override val strategy: String = Strategy.Password.value,
    ) : AttemptFirstFactorParams

    @Serializable
    data class Passkey(
      @SerialName("public_key_credential") val publicKeyCredential: String,
      override val strategy: String = Strategy.Passkey.value,
    ) : AttemptFirstFactorParams

    @Serializable
    data class Code(val code: String, override val strategy: String) : AttemptFirstFactorParams

    @Serializable
    data class ResetPassword(
      val code: String,
      val password: String,
      @SerialName("sign_out_of_other_sessions") val signOutOfOtherSessions: Boolean,
      override val strategy: String,
    ) : AttemptFirstFactorParams

    @Serializable
    data class BiometricCredential(
      @SerialName("trusted_device_id") val biometricCredentialId: String,
      @SerialName("client_data") val clientData: String,
      val signature: String,
      val algorithm: String,
      override val strategy: String = Strategy.TrustedDevice.value,
    ) : AttemptFirstFactorParams
  }

  @Serializable
  internal data class PrepareSecondFactorParams(
    val strategy: String,
    @SerialName("phone_number_id") val phoneNumberId: String? = null,
    @SerialName("trusted_device_id") val biometricCredentialId: String? = null,
  )

  @Serializable
  internal sealed interface AttemptSecondFactorParams {
    val strategy: String

    @Serializable
    data class Code(override val strategy: String, val code: String) : AttemptSecondFactorParams

    @Serializable
    data class Passkey(
      @SerialName("public_key_credential") val publicKeyCredential: String,
      override val strategy: String = Strategy.Passkey.value,
    ) : AttemptSecondFactorParams

    @Serializable
    data class BiometricCredential(
      @SerialName("trusted_device_id") val biometricCredentialId: String,
      @SerialName("client_data") val clientData: String,
      val signature: String,
      val algorithm: String,
      override val strategy: String = Strategy.TrustedDevice.value,
    ) : AttemptSecondFactorParams
  }
}

@Serializable public data class SessionTask(val key: String)

public enum class SessionTaskKey {
  MFA_REQUIRED,
  RESET_PASSWORD,
  CHOOSE_ORGANIZATION,
  UNKNOWN;

  public companion object {
    public fun fromRaw(rawValue: String): SessionTaskKey =
      when (rawValue.lowercase()) {
        "setup_mfa",
        "setup-mfa",
        "mfa_required",
        "mfa-required" -> MFA_REQUIRED
        "reset_password",
        "reset-password" -> RESET_PASSWORD
        "choose_organization",
        "choose-organization" -> CHOOSE_ORGANIZATION
        else -> UNKNOWN
      }
  }
}

public val SessionTask.parsedKey: SessionTaskKey
  get() = SessionTaskKey.fromRaw(key)

public val Session.pendingTaskKey: SessionTaskKey?
  get() = currentTask?.parsedKey ?: tasks.firstOrNull()?.parsedKey

public val Session.hasMfaRequiredTask: Boolean
  get() =
    currentTask?.parsedKey == SessionTaskKey.MFA_REQUIRED ||
      tasks.any { it.parsedKey == SessionTaskKey.MFA_REQUIRED }

public val Session.requiresForcedMfa: Boolean
  get() = pendingTaskKey == SessionTaskKey.MFA_REQUIRED

/**
 * A `SessionActivity` object will provide information about the user's location, device and
 * browser.
 */
@Serializable
public data class SessionActivity(
  /** A unique identifier for the session activity record. */
  val id: String,

  /** The name of the browser from which this session activity occurred. */
  @SerialName("browser_name") val browserName: String? = null,

  /** The version of the browser from which this session activity occurred. */
  @SerialName("browser_version") val browserVersion: String? = null,

  /** The type of the device which was used in this session activity. */
  @SerialName("device_type") val deviceType: String? = null,

  /** The IP address from which this session activity originated. */
  @SerialName("ip_address") val ipAddress: String? = null,

  /** The city from which this session activity occurred. Resolved by IP address geo-location. */
  val city: String? = null,

  /** The country from which this session activity occurred. Resolved by IP address geo-location. */
  val country: String? = null,

  /**
   * Will be set to true if the session activity came from a mobile device. Set to false otherwise.
   */
  @SerialName("is_mobile") val isMobile: Boolean? = null,
)

/**
 * Removes this session from the client.
 *
 * Tokens for the session are refused from the moment the request is sent, so a [Session] the caller
 * kept cannot serve its last token once Clerk stops listing it. On success the session is also
 * dropped from [Clerk.client], [Clerk.sessionsFlow] and, when it was the active one,
 * [Clerk.sessionFlow].
 *
 * @return A [ClerkResult] containing the removed [Session] on success, or a [ClerkErrorResponse] on
 *   failure.
 */
public suspend fun Session.delete(): ClerkResult<Session, ClerkErrorResponse> {
  val signedOutUserId =
    Clerk.clientOrNull?.sessions?.firstOrNull { it.id == id }?.user?.id ?: user?.id
  SessionTokenFetcher.shared.fenceSignedOutSessions(listOf(id))
  val result =
    try {
      ClerkApi.session.removeSession(id)
    } catch (e: CancellationException) {
      signOutSessionLocally(id, signedOutUserId)
      throw e
    }
  if (result is ClerkResult.Success) {
    signOutSessionLocally(id, signedOutUserId)
  }
  return result
}

internal suspend fun signOutSessionLocally(sessionId: String, signedOutUserId: String?) {
  withContext(NonCancellable) {
    SessionTokenFetcher.shared.removeSession(sessionId)
    Clerk.stateStore.removeInvalidatedSession(sessionId)
    SessionTokenFetcher.shared.removeSession(sessionId)
    RestoreCredentials.clearSilentlyAfterSessionSignOut(signedOutUserId)
  }
}

/**
 * Fetches a fresh JWT for the session.
 *
 * @param options The options to use when fetching the token.
 * @return The [ClerkResult] containing the [TokenResource] if successful. On failure it carries the
 *   API error, the exception that interrupted the request, or a local error with code
 *   `session_pending` (the session has tasks to complete) or `session_token_request_superseded`
 *   (sign-out, reinitialization or reverification invalidated the request).
 * @see GetTokenOptions
 */
public suspend fun Session.fetchToken(
  options: GetTokenOptions = GetTokenOptions()
): ClerkResult<TokenResource, ClerkErrorResponse> =
  SessionTokenFetcher.shared.getTokenResult(this, options)

/**
 * Revokes the current session.
 *
 * @return The [ClerkResult] of the revocation. If the session was revoked successfully, the result
 *   will contain the revoked session. If the session was not revoked successfully, the result will
 *   contain the error response.
 * @see ClerkResult
 * @see ClerkErrorResponse
 */
public suspend fun Session.revoke(): ClerkResult<Session, ClerkErrorResponse> {
  return ClerkApi.session.revokeSession(sessionIdToRevoke = this.id)
}

/**
 * Convenience accessor to tell if the given session is the current device. Used mostly for
 * constructing the User profile security view.
 */
public val Session.isThisDevice: Boolean
  get() = this.id == Clerk.session?.id
