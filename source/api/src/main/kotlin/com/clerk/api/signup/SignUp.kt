// TooManyFunctions: the deprecated old-layer wrappers sit next to their implementations until the
// next major removes them.
@file:Suppress("unused", "TooManyFunctions")

package com.clerk.api.signup

import com.clerk.api.Clerk
import com.clerk.api.auth.authenticateSignUpWithRedirect
import com.clerk.api.auth.createSignUp
import com.clerk.api.auth.reportingFailures
import com.clerk.api.auth.types.Strategy as AuthStrategy
import com.clerk.api.extensions.sortedByPriority
import com.clerk.api.magiclink.NativeMagicLinkService
import com.clerk.api.magiclink.PkceUtil
import com.clerk.api.network.ApiParams
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.verification.Verification
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.UnknownFallbackEnumSerializer
import com.clerk.api.network.serialization.toFormFields
import com.clerk.api.sso.GoogleSignInService
import com.clerk.api.sso.OAuthProvider
import com.clerk.api.sso.OAuthResult
import com.clerk.api.sso.RedirectConfiguration
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KeepGeneratedSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonObject

/**
 * The `SignUp` object holds the state of the current sign-up and provides helper methods to
 * navigate and complete the sign-up process. Once a sign-up is complete, a new user is created.
 *
 * ### The Sign-Up Process:
 * 1. **Initiate the Sign-Up**: Begin the sign-up process by collecting the user's authentication
 *    information and passing the appropriate parameters to the `create()` method.
 * 2. **Prepare the Verification**: The system will prepare the necessary verification steps to
 *    confirm the user's information.
 * 3. **Complete the Verification**: Attempt to complete the verification by following the required
 *    steps based on the collected authentication data.
 * 4. **Sign Up Complete**: If the verification is successful, the newly created session is set as
 *    the active session.
 */
@Serializable
public data class SignUp(
  /**
   * The unique identifier of the current sign-up. This ID is used to track the sign-up process
   * throughout its lifecycle.
   */
  val id: String,

  /**
   * The status of the current sign-up. Indicates the current state of the sign-up process (e.g.,
   * complete, missing requirements, etc.).
   */
  val status: Status = Status.UNKNOWN,

  /**
   * An array of all the required fields that need to be supplied and verified in order for this
   * sign-up to be marked as complete and converted into a user.
   *
   * These fields must be provided and verified before the sign-up can be completed successfully.
   */
  @SerialName("required_fields") val requiredFields: List<String>,

  /**
   * An array of all the fields that can be supplied to the sign-up, but their absence does not
   * prevent the sign-up from being marked as complete.
   *
   * These fields are optional and can be provided to enhance the user profile but are not
   * mandatory.
   */
  @SerialName("optional_fields") val optionalFields: List<String>,

  /**
   * An array of all the fields whose values are not supplied yet but they are mandatory in order
   * for a sign-up to be marked as complete.
   *
   * These fields need to be provided before the sign-up can proceed to completion.
   */
  @SerialName("missing_fields") val missingFields: List<String>,

  /**
   * An array of all the fields whose values have been supplied, but they need additional
   * verification in order for them to be accepted.
   *
   * Examples of such fields are `email_address` and `phone_number`. These fields require
   * verification through codes sent via email or SMS.
   */
  @SerialName("unverified_fields") val unverifiedFields: List<String>,

  /**
   * An object that contains information about all the verifications that are in-flight.
   *
   * Each key represents a verification type (e.g., "email_address", "phone_number") and the value
   * contains the verification details and status.
   */
  val verifications: Map<String, Verification?>,

  /**
   * The username supplied to the current sign-up. Only supported if username is enabled in the
   * instance settings.
   *
   * @return The username if provided, null otherwise.
   */
  val username: String? = null,

  /**
   * The email address supplied to the current sign-up. Only supported if email address is enabled
   * in the instance settings.
   *
   * @return The email address if provided, null otherwise.
   */
  @SerialName("email_address") val emailAddress: String? = null,

  /**
   * The user's phone number in E.164 format. Only supported if phone number is enabled in the
   * instance settings.
   *
   * @return The phone number in E.164 format if provided, null otherwise.
   */
  @SerialName("phone_number") val phoneNumber: String? = null,

  /**
   * The value of this attribute is true if a password was supplied to the current sign-up. Only
   * supported if password is enabled in the instance settings.
   *
   * This boolean indicates whether a password has been set for the sign-up, but does not reveal the
   * actual password value for security reasons.
   */
  @SerialName("password_enabled") val passwordEnabled: Boolean,

  /**
   * The first name supplied to the current sign-up. Only supported if name is enabled in the
   * instance settings.
   *
   * @return The user's first name if provided, null otherwise.
   */
  @SerialName("first_name") val firstName: String? = null,

  /**
   * The last name supplied to the current sign-up. Only supported if name is enabled in the
   * instance settings.
   *
   * @return The user's last name if provided, null otherwise.
   */
  @SerialName("last_name") val lastName: String? = null,

  /**
   * Metadata that can be read and set from the frontend. Once the sign-up is complete, the value of
   * this field will be automatically copied to the newly created user's unsafe metadata. One common
   * use case for this attribute is to use it to implement custom fields that can be collected
   * during sign-up and will automatically be attached to the created User object.
   *
   * This metadata is not validated by Clerk and should not contain sensitive information.
   */
  @SerialName("unsafe_metadata") val unsafeMetadata: JsonObject? = null,

  /**
   * The identifier of the newly-created session. This attribute is populated only when the sign-up
   * is complete.
   *
   * @return The session ID if the sign-up is complete, null otherwise.
   */
  @SerialName("created_session_id") val createdSessionId: String? = null,

  /**
   * The identifier of the newly-created user. This attribute is populated only when the sign-up is
   * complete.
   *
   * @return The user ID if the sign-up is complete, null otherwise.
   */
  @SerialName("created_user_id") val createdUserId: String? = null,

  /**
   * The time after which the sign-up is abandoned if the user has not completed it.
   *
   * The Frontend API sets this deadline on every sign-up, so it is in the future while the sign-up
   * is in progress. To find out whether a sign-up has been abandoned, read [status].
   *
   * @return The deadline in milliseconds since epoch.
   */
  @SerialName("abandon_at") val abandonedAt: Long? = null,
) {
  /**
   * Represents the current status of the sign-up process.
   *
   * The Status enum defines the possible states of a sign-up flow. Each state indicates a specific
   * requirement or completion level in the sign-up process.
   */
  @OptIn(ExperimentalSerializationApi::class)
  @KeepGeneratedSerializer
  @Serializable(with = Status.Serializer::class)
  public enum class Status {
    /**
     * The sign-up has been inactive for over 24 hours. Once abandoned, the sign-up process cannot
     * be resumed and a new sign-up must be initiated.
     */
    @SerialName("abandoned") ABANDONED,

    /**
     * A requirement is unverified or missing from the Email, Phone, Username settings. For example,
     * in the Clerk Dashboard, the Password setting is required but a password wasn't provided in
     * the custom flow.
     *
     * Additional steps are needed to complete the sign-up process.
     */
    @SerialName("missing_requirements") MISSING_REQUIREMENTS,

    /**
     * All the required fields have been supplied and verified, so the sign-up is complete and a new
     * user and a session have been created.
     *
     * The sign-up process has been successfully completed.
     */
    @SerialName("complete") COMPLETE,

    /**
     * The status is unknown or not recognized. This typically indicates an unexpected state that
     * should be handled gracefully.
     */
    @SerialName("unknown") UNKNOWN;

    internal object Serializer :
      UnknownFallbackEnumSerializer<Status>(generatedSerializer(), UNKNOWN)
  }

  /**
   * Defines the possible strategies for attempting verification during the sign-up process. This
   * sealed interface encapsulates the different types of verification attempts, such as email or
   * phone code verification.
   *
   * The deprecated [attemptVerification] takes these parameters. New code should call [verifyCode]
   * with a [com.clerk.api.auth.types.VerificationType] instead.
   */
  public sealed interface AttemptVerificationParams {
    /**
     * The strategy used for verification (e.g., `email_code` or `phone_code`). This must match the
     * strategy used when preparing the verification.
     */
    public val strategy: String

    /**
     * The verification code provided by the user. This code should match the one sent via email or
     * SMS during the preparation phase.
     */
    public val code: String

    /**
     * Attempts verification using a code sent to the user's email address.
     *
     * @param code The one-time code sent to the user's email address.
     */
    public data class EmailCode(
      override val code: String,
      override val strategy: String = AuthStrategy.EmailCode.value,
    ) : AttemptVerificationParams

    /**
     * Attempts verification using a code sent to the user's phone number.
     *
     * @param code The one-time code sent to the user's phone number via SMS.
     */
    public data class PhoneCode(
      override val code: String,
      override val strategy: String = AuthStrategy.PhoneCode.value,
    ) : AttemptVerificationParams
  }

  /**
   * Defines the parameters for authenticating with redirect-based flows. This sealed interface
   * supports OAuth and Enterprise SSO authentication methods.
   */
  public sealed interface AuthenticateWithRedirectParams {

    /** The URL to redirect to after authentication completion. */
    public val redirectUrl: String

    /** An optional identifier for the user (e.g., email, username). */
    public val identifier: String?

    /** The user's email address for pre-filling authentication forms. */
    public val emailAddress: String?

    /** Whether the user has accepted the legal terms and conditions. */
    public val legalAccepted: Boolean?

    /**
     * Custom metadata that will be attached to the created user. This metadata is not validated by
     * Clerk and should not contain sensitive information.
     */
    public val unsafeMetadata: Map<String, Any>?

    /**
     * OAuth authentication parameters for redirect-based sign-up.
     *
     * @param provider The OAuth provider to use for authentication.
     * @param redirectUrl The URL to redirect to after OAuth completion.
     * @param identifier Optional user identifier.
     * @param emailAddress Optional email address for pre-filling forms.
     * @param legalAccepted Whether legal terms have been accepted.
     */
    @Serializable
    public data class OAuth(
      @SerialName("strategy") val provider: OAuthProvider,
      @SerialName("redirect_url")
      override val redirectUrl: String = RedirectConfiguration.DEFAULT_REDIRECT_URL,
      override val identifier: String? = null,
      @SerialName("email_address") override val emailAddress: String? = null,
      @SerialName("legal_accepted") override val legalAccepted: Boolean? = null,
      @Transient
      @SerialName("unsafe_metadata")
      override val unsafeMetadata: Map<String, Any>? = null,
    ) : AuthenticateWithRedirectParams

    /**
     * Enterprise SSO params for redirect authentication.
     *
     * @property strategy The Enterprise SSO strategy identifier.
     * @property redirectUrl The URL to redirect to after authentication.
     * @property legalAccepted Whether the user has accepted the legal terms.
     * @property emailAddress The user's email address for pre-filling authentication forms.
     * @property identifier The user's identifier for authentication.
     * @property enterpriseConnectionId The enterprise connection to use when more than one matches
     *   the email address.
     */
    @Serializable
    public data class EnterpriseSSO(
      val strategy: String = AuthStrategy.EnterpriseSso.value,
      @SerialName("redirect_url")
      override val redirectUrl: String = RedirectConfiguration.DEFAULT_REDIRECT_URL,
      @SerialName("legal_accepted") override val legalAccepted: Boolean? = null,
      @SerialName("email_address") override val emailAddress: String? = null,
      override val identifier: String? = null,
      @Transient
      @SerialName("unsafe_metadata")
      override val unsafeMetadata: Map<String, Any>? = null,
      @SerialName("enterprise_connection_id") val enterpriseConnectionId: String? = null,
    ) : AuthenticateWithRedirectParams
  }

  /**
   * Contains parameters for preparing verification during the sign-up process. Use these strategies
   * to initiate verification for email addresses or phone numbers.
   */
  public object PrepareVerificationParams {

    /**
     * Defines the available strategies for preparing verification. Each strategy corresponds to a
     * different verification method.
     */
    public sealed interface Strategy {
      public val strategy: String

      /**
       * Send a text message with a unique token to input. The verification code will be sent via
       * SMS to the provided phone number.
       */
      public data class PhoneCode(override val strategy: String = AuthStrategy.PhoneCode.value) :
        PrepareVerificationParams.Strategy

      /**
       * Send an email with a unique token to input. The verification code will be sent to the
       * provided email address.
       */
      public data class EmailCode(override val strategy: String = AuthStrategy.EmailCode.value) :
        PrepareVerificationParams.Strategy

      /**
       * Send an email with a verification link.
       *
       * @property redirectUrl Legacy callback URL field. When [redirectUri] is not provided this
       *   value is used as the native callback URI.
       * @property redirectUri Callback URI used for native email-link completion.
       * @property codeChallenge PKCE code challenge for native email-link verification.
       * @property codeChallengeMethod PKCE method. Native flows require `S256`.
       */
      public data class EmailLink(
        override val strategy: String = AuthStrategy.EmailLink.value,
        @SerialName("redirect_url") val redirectUrl: String? = null,
        @SerialName("redirect_uri") val redirectUri: String? = null,
        @SerialName("code_challenge") val codeChallenge: String? = null,
        @SerialName("code_challenge_method") val codeChallengeMethod: String = PKCE_METHOD_S256,
      ) : PrepareVerificationParams.Strategy
    }
  }

  /**
   * Represents the various strategies for initiating a `SignUp` request. This sealed interface
   * encapsulates the different ways to create a sign-up, such as using standard parameters (e.g.,
   * email, password) or creating without any parameters to inspect the signUp object first.
   *
   * If looking for OAuth or Enterprise SSO use `authenticateWithRedirect`
   */
  @Serializable
  public sealed interface CreateParams {
    /**
     * Standard sign-up strategy, allowing the user to provide common details such as email,
     * password, and personal information.
     *
     * @param emailAddress The user's email address (optional).
     * @param password The user's password (optional).
     * @param firstName The user's first name (optional).
     * @param lastName The user's last name (optional).
     * @param username The user's username (optional).
     * @param phoneNumber The user's phone number in E.164 format (optional).
     * @param legalAccepted Whether the user has accepted the legal terms and conditions (optional).
     * @param unsafeMetadata Custom metadata that will be attached to the created user. This
     *   metadata is not validated by Clerk and should not contain sensitive information.
     */
    @Serializable
    public data class Standard(
      @SerialName("email_address") val emailAddress: String? = null,
      val password: String? = null,
      @SerialName("first_name") val firstName: String? = null,
      @SerialName("last_name") val lastName: String? = null,
      val username: String? = null,
      @SerialName("phone_number") val phoneNumber: String? = null,
      @SerialName("legal_accepted") val legalAccepted: Boolean? = null,
      @SerialName("unsafe_metadata")
      @Serializable(with = UnsafeMetadataSerializer::class)
      val unsafeMetadata: Map<String, Any>? = null,
    ) : CreateParams

    /**
     * The `SignUp` will be created without any parameters.
     *
     * This is useful for inspecting a newly created `SignUp` object before deciding on a strategy.
     * You can examine the required and optional fields before providing user data.
     */
    @Serializable public object None : CreateParams

    /**
     * The `SignUp` will be created by transferring an existing session.
     *
     * This is used when a user is going through the Sign In flow and we detect they need to sign up
     * instead. This shouldn't be used for any other purpose.
     */
    @Serializable public object Transfer : CreateParams

    /**
     * The `SignUp` will be created with a ticket.
     *
     * @param ticket The ticket string for sign-up.
     */
    @Serializable public data class Ticket(val ticket: String) : CreateParams

    /**
     * The `SignUp` will be created using a Google One Tap token.
     *
     * Note: obtain the token from Google One Tap, or use `Clerk.auth.signUpWithGoogleOneTap()`,
     * which runs the whole flow.
     *
     * @param token The Google One Tap token obtained from the authentication flow.
     */
    @Serializable public data class GoogleOneTap(val token: String) : CreateParams
  }

  @Serializable
  public sealed interface SignUpUpdateParams {
    /**
     * Standard sign-up update strategy, allowing the user to provide common details such as email,
     * password, and personal information. The update parameters are just a mirror of the create
     * parameters.
     *
     * @param emailAddress The user's email address (optional).
     * @param password The user's password (optional).
     * @param firstName The user's first name (optional).
     * @param lastName The user's last name (optional).
     * @param username The user's username (optional).
     * @param phoneNumber The user's phone number in E.164 format (optional).
     * @param legalAccepted Whether the user has accepted the legal terms and conditions (optional).
     */
    @Serializable
    public data class Standard(
      @SerialName("email_address") val emailAddress: String? = null,
      val password: String? = null,
      @SerialName("first_name") val firstName: String? = null,
      @SerialName("last_name") val lastName: String? = null,
      val username: String? = null,
      @SerialName("phone_number") val phoneNumber: String? = null,
      @SerialName("legal_accepted") val legalAccepted: Boolean? = null,
    ) : SignUpUpdateParams
  }

  public companion object {

    /**
     * Initiates a new sign-up process and returns a `SignUp` object.
     *
     * @param params The strategy to use for creating the sign-up.
     * @return A [ClerkResult] containing either a [SignUp] object or a [ClerkErrorResponse].
     */
    @Deprecated(
      message =
        "Use the Clerk.auth method for your strategy: signUp { }, signUpWithTicket() or " +
          "signUpWithIdToken(). For CreateParams.Transfer, use transferToSignUp(). " +
          "This overload will be removed in the next major version.",
      level = DeprecationLevel.WARNING,
    )
    public suspend fun create(params: CreateParams): ClerkResult<SignUp, ClerkErrorResponse> {
      return Clerk.auth.createSignUp(params)
    }

    /**
     * Creates a new sign-up with raw parameters.
     *
     * The map is posted as given: no `locale` is added.
     *
     * @param params The parameters for creating the sign-up as a map.
     * @return A [ClerkResult] containing either the created [SignUp] object or a
     *   [ClerkErrorResponse].
     */
    @Deprecated(
      message =
        "Use the Clerk.auth method for your strategy: signUp { }, signUpWithTicket() or " +
          "signUpWithIdToken(). This overload posts the map as given, without the locale, and " +
          "will be removed in the next major version.",
      level = DeprecationLevel.WARNING,
    )
    public suspend fun create(
      params: Map<String, String>
    ): ClerkResult<SignUp, ClerkErrorResponse> {
      return Clerk.auth.reportingFailures { ClerkApi.signUp.createSignUp(params) }
    }

    /**
     * Authenticates the user with a Google ID token from native Google One Tap, starting from a
     * sign-up flow and transferring to sign-in when the external account already exists.
     *
     * @return A [ClerkResult] containing the [OAuthResult] on success, or a [ClerkErrorResponse] on
     *   failure.
     */
    public suspend fun authenticateWithGoogleOneTap():
      ClerkResult<OAuthResult, ClerkErrorResponse> {
      return Clerk.auth.reportingFailures { GoogleSignInService().signUpWithGoogle() }
    }

    /**
     * Initiates authentication with a redirect-based flow (OAuth or Enterprise SSO).
     *
     * @param params The authentication parameters.
     * @return A [ClerkResult] containing either an [OAuthResult] or a [ClerkErrorResponse].
     */
    public suspend fun authenticateWithRedirect(
      params: AuthenticateWithRedirectParams
    ): ClerkResult<OAuthResult, ClerkErrorResponse> {
      return Clerk.auth.authenticateSignUpWithRedirect(params)
    }

    public val fieldPriority: List<String> =
      listOf("email_address", "phone_number", "username", "password", "first_name", "last_name")
  }
}

/**
 * Helper property to get the first field that needs to be collected.
 *
 * This property returns the name of the first required field in the `missingFields` list, sorted by
 * priority. Optional missing fields are intentionally skipped by mobile sign-up flows. The priority
 * order is defined by [SignUp.fieldPriority].
 *
 * @return The name of the first required field to collect, or `null` if there are no required
 *   missing fields.
 */
public val SignUp.firstFieldToCollect: String?
  get() =
    missingFields
      .filter { requiredFields.contains(it) }
      .sortedByPriority(SignUp.fieldPriority)
      .firstOrNull()

/**
 * Helper property to get the first field that needs to be verified.
 *
 * This property returns the name of the first field in the `unverifiedFields` list, sorted by
 * priority. The priority order is defined by [SignUp.fieldPriority].
 *
 * @return The name of the first field to verify, or `null` if there are no unverified fields.
 */
public val SignUp.firstFieldToVerify: String?
  get() = this.unverifiedFields.sortedByPriority(SignUp.fieldPriority).firstOrNull()

// region Internal Extension Functions (for SDK internal use)

/**
 * Updates the sign-up with additional information.
 *
 * @param updateParams The parameters for updating the sign-up.
 * @return A [ClerkResult] containing the updated [SignUp] object on success, or a
 *   [ClerkErrorResponse] on failure.
 */
@Deprecated(
  message =
    "Use update { } with the fields to change. This overload will be removed in the next major " +
      "version.",
  level = DeprecationLevel.WARNING,
)
public suspend fun SignUp.update(
  updateParams: SignUp.SignUpUpdateParams
): ClerkResult<SignUp, ClerkErrorResponse> = updateImpl(updateParams)

/** Canonical implementation behind both [update] overloads. */
internal suspend fun SignUp.updateImpl(
  updateParams: SignUp.SignUpUpdateParams
): ClerkResult<SignUp, ClerkErrorResponse> {
  return Clerk.auth.reportingFailures {
    ClerkApi.signUp.updateSignUp(this.id, updateParams.toFormFields())
  }
}

/**
 * Retrieves the current state of the SignUp object from the server.
 *
 * @param rotatingTokenNonce Optional nonce for rotating token validation.
 * @return A [ClerkResult] containing the refreshed [SignUp] object on success, or a
 *   [ClerkErrorResponse] on failure.
 */
public suspend fun SignUp.get(
  rotatingTokenNonce: String? = null
): ClerkResult<SignUp, ClerkErrorResponse> {
  return Clerk.auth.reportingFailures {
    ClerkApi.signUp.fetchSignUp(id = this.id, rotatingTokenNonce = rotatingTokenNonce)
  }
}

/**
 * Prepares verification for the specified strategy.
 *
 * @param prepareVerification The verification strategy to prepare.
 * @return A [ClerkResult] containing the updated [SignUp] object on success, or a
 *   [ClerkErrorResponse] on failure.
 */
@Deprecated(
  message =
    "Use sendEmailCode(), sendPhoneCode() or sendEmailLink(redirectUrl). This method will be " +
      "removed in the next major version.",
  level = DeprecationLevel.WARNING,
)
public suspend fun SignUp.prepareVerification(
  prepareVerification: SignUp.PrepareVerificationParams.Strategy
): ClerkResult<SignUp, ClerkErrorResponse> = prepareVerificationImpl(prepareVerification)

/** Canonical implementation behind [prepareVerification] and the sign-up `send*` methods. */
internal suspend fun SignUp.prepareVerificationImpl(
  prepareVerification: SignUp.PrepareVerificationParams.Strategy
): ClerkResult<SignUp, ClerkErrorResponse> =
  Clerk.auth.reportingFailures {
    if (prepareVerification is SignUp.PrepareVerificationParams.Strategy.EmailLink) {
      NativeMagicLinkService.prepareSignUpEmailLink(this.id, prepareVerification)
    } else {
      ClerkApi.signUp.prepareSignUpVerification(this.id, fields = prepareVerification.toFields())
    }
  }

/**
 * Sends a verification code to the phone number associated with this sign-up.
 *
 * This is a convenience method that prepares the phone code verification strategy. The verification
 * code will be sent via SMS to the phone number already provided to the [SignUp] object.
 *
 * @return A [ClerkResult] containing the updated [SignUp] object on success, or a
 *   [ClerkErrorResponse] on failure.
 */
public suspend fun SignUp.sendPhoneCode(): ClerkResult<SignUp, ClerkErrorResponse> {
  return prepareVerificationImpl(SignUp.PrepareVerificationParams.Strategy.PhoneCode())
}

/**
 * Sends a verification code to the email address associated with this sign-up.
 *
 * This is a convenience method that prepares the email code verification strategy. The verification
 * code will be sent to the email address already provided to the [SignUp] object.
 *
 * @return A [ClerkResult] containing the updated [SignUp] object on success, or a
 *   [ClerkErrorResponse] on failure.
 */
public suspend fun SignUp.sendEmailCode(): ClerkResult<SignUp, ClerkErrorResponse> {
  return prepareVerificationImpl(SignUp.PrepareVerificationParams.Strategy.EmailCode())
}

/**
 * Sends a verification link to the email address associated with this sign-up.
 *
 * @param redirectUrl The URL the link opens. Defaults to the SDK's email-link callback. A custom
 *   value must be handled by the app and forwarded to [com.clerk.api.auth.Auth.handle].
 * @return A [ClerkResult] containing the updated [SignUp] object on success, or a
 *   [ClerkErrorResponse] on failure.
 */
public suspend fun SignUp.sendEmailLink(
  redirectUrl: String? = null
): ClerkResult<SignUp, ClerkErrorResponse> {
  return prepareVerificationImpl(
    SignUp.PrepareVerificationParams.Strategy.EmailLink(redirectUrl = redirectUrl)
  )
}

@Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
public suspend fun SignUp.sendEmailLink(): ClerkResult<SignUp, ClerkErrorResponse> =
  sendEmailLink(redirectUrl = null)

/**
 * Attempts to complete the verification process.
 *
 * @param params The verification attempt parameters.
 * @return A [ClerkResult] containing the updated [SignUp] object on success, or a
 *   [ClerkErrorResponse] on failure.
 */
@Deprecated(
  message =
    "Use verifyCode(code, VerificationType). This method will be removed in the next major " +
      "version.",
  level = DeprecationLevel.WARNING,
)
public suspend fun SignUp.attemptVerification(
  params: SignUp.AttemptVerificationParams
): ClerkResult<SignUp, ClerkErrorResponse> = attemptVerificationImpl(params)

/** Canonical implementation behind [attemptVerification] and [verifyCode]. */
internal suspend fun SignUp.attemptVerificationImpl(
  params: SignUp.AttemptVerificationParams
): ClerkResult<SignUp, ClerkErrorResponse> {
  return Clerk.auth.reportingFailures {
    ClerkApi.signUp.attemptSignUpVerification(
      signUpId = this.id,
      strategy = params.strategy,
      code = params.code,
    )
  }
}

// endregion

internal fun SignUp.toOAuthResult() = OAuthResult(signUp = this)

private const val EMAIL_ADDRESS = "email_address"

public val SignUp.emailVerificationStrategy: String
  get() = emailVerificationStrategyPreferring(null)

/**
 * Selects the email verification strategy for this sign-up, which the prebuilt UI calls to pick
 * between a code and a link.
 *
 * A strategy already recorded on the sign-up's `email_address` verification is kept. Otherwise
 * [preference] is honoured only when it is [AuthStrategy.EmailCode] or [AuthStrategy.EmailLink] and
 * the instance has that verification enabled. Any other value, including `null`, falls back to the
 * instance's enabled email verification, preferring a link over a code, and to
 * [AuthStrategy.EmailCode] when the instance enables neither.
 */
public fun SignUp.emailVerificationStrategyPreferring(preference: AuthStrategy?): String {
  val activeStrategy = verifications[EMAIL_ADDRESS]?.strategy
  if (!activeStrategy.isNullOrBlank()) return activeStrategy

  val configuredStrategies = runCatching {
    Clerk.environment?.userSettings?.attributes?.get(EMAIL_ADDRESS)?.verifications.orEmpty()
  }
    .getOrDefault(emptyList())

  return when {
    (preference == AuthStrategy.EmailCode || preference == AuthStrategy.EmailLink) &&
      configuredStrategies.contains(preference.value) -> preference.value
    configuredStrategies.contains(AuthStrategy.EmailLink.value) -> AuthStrategy.EmailLink.value
    configuredStrategies.contains(AuthStrategy.EmailCode.value) -> AuthStrategy.EmailCode.value
    else -> AuthStrategy.EmailCode.value
  }
}

public val SignUp.isEmailLinkVerificationSupported: Boolean
  get() = AuthStrategy.from(emailVerificationStrategy) == AuthStrategy.EmailLink

private fun SignUp.PrepareVerificationParams.Strategy.toFields(): Map<String, String> {
  val strategyFields = mutableMapOf(ApiParams.STRATEGY to strategy)

  if (this is SignUp.PrepareVerificationParams.Strategy.EmailLink) {
    val resolvedRedirectUri =
      redirectUri
        ?: redirectUrl
        ?: runCatching {
          val applicationId = Clerk.applicationId
          if (applicationId.isNullOrBlank()) {
            null
          } else {
            RedirectConfiguration.emailLinkRedirectUrl(
              applicationId = applicationId,
              proxyUrl = Clerk.proxyUrl,
            )
          }
        }
          .getOrNull()
    if (!resolvedRedirectUri.isNullOrBlank()) {
      strategyFields[ApiParams.REDIRECT_URI] = resolvedRedirectUri
    }

    strategyFields[ApiParams.CODE_CHALLENGE] = codeChallenge ?: PkceUtil.generatePair().challenge
    strategyFields[ApiParams.CODE_CHALLENGE_METHOD] =
      if (codeChallengeMethod == PKCE_METHOD_S256) codeChallengeMethod else PKCE_METHOD_S256
  }

  return strategyFields
}

private const val PKCE_METHOD_S256 = "S256"
