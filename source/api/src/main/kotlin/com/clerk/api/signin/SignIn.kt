// TooManyFunctions: the deprecated old-layer wrappers sit next to their implementations until the
// next major removes them.
@file:Suppress("TooManyFunctions")

package com.clerk.api.signin

import com.clerk.api.Clerk
import com.clerk.api.auth.authenticateSignInWithRedirect
import com.clerk.api.auth.createSignIn
import com.clerk.api.auth.reportingFailures
import com.clerk.api.auth.types.Strategy as AuthStrategy
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.network.model.verification.Verification
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.UnknownFallbackEnumSerializer
import com.clerk.api.network.serialization.localFailure
import com.clerk.api.network.serialization.toFormFields
import com.clerk.api.passkeys.GoogleCredentialAuthenticationService
import com.clerk.api.passkeys.PasskeyService
import com.clerk.api.sso.OAuthProvider
import com.clerk.api.sso.OAuthResult
import com.clerk.api.sso.RedirectConfiguration
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.KeepGeneratedSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * The `SignIn` object holds the state of the current sign-in process and provides helper methods to
 * navigate and complete the sign-in lifecycle. This includes managing the first and second factor
 * verifications, as well as creating a new session.
 *
 * ## The sign-in process follows these steps:
 * 1. **Initiate the Sign-In Process**
 *
 *    Collect the user's authentication information and pass the appropriate parameters to the
 *    `Clerk.auth.signIn*` method to start the sign-in.
 * 2. **Prepare for First Factor Verification**
 *
 *    Users **must** complete a first factor verification. This can include:
 *     - Providing a password
 *     - Using an email link
 *     - Entering a one-time code (OTP)
 *     - Authenticating with a Web3 wallet address
 *     - Providing proof of identity through an external social account (SSO/OAuth).
 * 3. **Complete First Factor Verification**
 *
 *    Attempt to verify the user's first factor authentication details.
 * 4. **Prepare for Second Factor Verification (Optional)**
 *
 *    If multi-factor authentication (MFA) is enabled for your application, prepare the second
 *    factor verification for users who have set up 2FA for their account.
 * 5. **Complete Second Factor Verification**
 *
 *    Attempt to verify the user's second factor authentication details if MFA is required.
 *
 * @property id Unique identifier for this sign in.
 * @property status The status of the current sign-in.
 * @property statusRawValue The status value exactly as returned by the Clerk API.
 * @property supportedIdentifiers Array of all the authentication identifiers that are supported for
 *   this sign in.
 * @property identifier The authentication identifier value for the current sign-in.
 * @property supportedFirstFactors Array of the first factors that are supported in the current
 *   sign-in.
 * @property supportedSecondFactors Array of the second factors that are supported in the current
 *   sign-in.
 * @property firstFactorVerification The state of the verification process for the selected first
 *   factor.
 * @property secondFactorVerification The state of the verification process for the selected second
 *   factor.
 * @property userData An object containing information about the user of the current sign-in.
 * @property createdSessionId The identifier of the session that was created upon completion of the
 *   current sign-in.
 */
@Serializable(with = SignInSerializer::class)
@ConsistentCopyVisibility
public data class SignIn
private constructor(
  /** Unique identifier for this sign in. */
  val id: String,

  /** The status of the current sign-in. */
  val status: Status = Status.UNKNOWN,

  /** Array of all the authentication identifiers that are supported for this sign in. */
  @SerialName("supported_identifiers") val supportedIdentifiers: List<String>? = null,

  /** The authentication identifier value for the current sign-in. */
  val identifier: String? = null,

  /**
   * Array of the first factors that are supported in the current sign-in.
   *
   * Each factor contains information about the verification strategy that can be used.
   */
  @SerialName("supported_first_factors") val supportedFirstFactors: List<Factor>? = null,

  /**
   * Array of the second factors that are supported in the current sign-in.
   *
   * Each factor contains information about the verification strategy that can be used. This
   * property is populated only when the first factor is verified.
   */
  @SerialName("supported_second_factors") val supportedSecondFactors: List<Factor>? = null,

  /**
   * The state of the verification process for the selected first factor.
   *
   * Initially, this property contains an empty verification object, since there is no first factor
   * selected. You need to call the `prepareFirstFactor` method in order to start the verification
   * process.
   */
  @SerialName("first_factor_verification") val firstFactorVerification: Verification? = null,

  /**
   * The state of the verification process for the selected second factor.
   *
   * Initially, this property contains an empty verification object, since there is no second factor
   * selected. For the `phone_code` strategy, you need to call the `prepareSecondFactor` method in
   * order to start the verification process. For the `totp` strategy, you can directly attempt.
   */
  @SerialName("second_factor_verification") val secondFactorVerification: Verification? = null,

  /**
   * An object containing information about the user of the current sign-in.
   *
   * This property is populated only once an identifier is given to the SignIn object.
   */
  @SerialName("user_data") val userData: UserData? = null,

  /**
   * The identifier of the session that was created upon completion of the current sign-in.
   *
   * The value of this property is null if the sign-in status is not `complete`.
   */
  @SerialName("created_session_id") val createdSessionId: String? = null,

  /** The status value exactly as returned by the Clerk API. */
  val statusRawValue: String,
) {

  public constructor(
    id: String,
    status: Status = Status.UNKNOWN,
    supportedIdentifiers: List<String>? = null,
    identifier: String? = null,
    supportedFirstFactors: List<Factor>? = null,
    supportedSecondFactors: List<Factor>? = null,
    firstFactorVerification: Verification? = null,
    secondFactorVerification: Verification? = null,
    userData: UserData? = null,
    createdSessionId: String? = null,
  ) : this(
    id = id,
    status = status,
    supportedIdentifiers = supportedIdentifiers,
    identifier = identifier,
    supportedFirstFactors = supportedFirstFactors,
    supportedSecondFactors = supportedSecondFactors,
    firstFactorVerification = firstFactorVerification,
    secondFactorVerification = secondFactorVerification,
    userData = userData,
    createdSessionId = createdSessionId,
    statusRawValue = status.serializedValue,
  )

  public fun copy(
    id: String = this.id,
    status: Status = this.status,
    supportedIdentifiers: List<String>? = this.supportedIdentifiers,
    identifier: String? = this.identifier,
    supportedFirstFactors: List<Factor>? = this.supportedFirstFactors,
    supportedSecondFactors: List<Factor>? = this.supportedSecondFactors,
    firstFactorVerification: Verification? = this.firstFactorVerification,
    secondFactorVerification: Verification? = this.secondFactorVerification,
    userData: UserData? = this.userData,
    createdSessionId: String? = this.createdSessionId,
  ): SignIn =
    SignIn(
      id = id,
      status = status,
      supportedIdentifiers = supportedIdentifiers,
      identifier = identifier,
      supportedFirstFactors = supportedFirstFactors,
      supportedSecondFactors = supportedSecondFactors,
      firstFactorVerification = firstFactorVerification,
      secondFactorVerification = secondFactorVerification,
      userData = userData,
      createdSessionId = createdSessionId,
      statusRawValue = if (status == this.status) statusRawValue else status.serializedValue,
    )

  /**
   * An object containing information about the user of the current sign-in. This property is
   * populated only once an identifier is given to the SignIn object.
   *
   * @property firstName The user's first name.
   * @property lastName The user's last name.
   * @property imageUrl Holds the default avatar or user's uploaded profile image.
   * @property hasImage A boolean indicating whether the user has uploaded an image or one was
   *   copied from OAuth. Returns `false` if Clerk is displaying an avatar for the user.
   */
  @Serializable
  public data class UserData(
    /** The user's first name. */
    val firstName: String? = null,

    /** The user's last name. */
    val lastName: String? = null,

    /** Holds the default avatar or user's uploaded profile image. */
    val imageUrl: String? = null,

    /**
     * A boolean to check if the user has uploaded an image or one was copied from OAuth. Returns
     * false if Clerk is displaying an avatar for the user.
     */
    val hasImage: Boolean? = null,
  )

  /**
   * Represents the status of a sign-in process.
   *
   * Each status indicates the current state of the sign-in flow and what action is required next.
   */
  @OptIn(ExperimentalSerializationApi::class)
  @KeepGeneratedSerializer
  @Serializable(with = Status.Serializer::class)
  public enum class Status(internal val serializedValue: String) {
    /** The sign-in process is complete. */
    @SerialName("complete") COMPLETE("complete"),

    /** The sign-in process needs a first factor verification. */
    @SerialName("needs_first_factor") NEEDS_FIRST_FACTOR("needs_first_factor"),

    /** The sign-in process needs a second factor verification. */
    @SerialName("needs_second_factor") NEEDS_SECOND_FACTOR("needs_second_factor"),

    /** The sign-in process needs an identifier. */
    @SerialName("needs_identifier") NEEDS_IDENTIFIER("needs_identifier"),

    /** The user needs to create a new password. */
    @SerialName("needs_new_password") NEEDS_NEW_PASSWORD("needs_new_password"),

    /** Device trust verification is required. */
    @SerialName("needs_client_trust") NEEDS_CLIENT_TRUST("needs_client_trust"),

    /** The sign-in process is in an unknown state. */
    @SerialName("unknown") UNKNOWN("unknown");

    internal object Serializer :
      UnknownFallbackEnumSerializer<Status>(generatedSerializer(), UNKNOWN)

    internal companion object {
      private val entriesBySerializedValue: Map<String, Status> =
        entries.associateBy(Status::serializedValue)

      fun fromSerializedValue(value: String): Status = entriesBySerializedValue[value] ?: UNKNOWN
    }
  }

  /**
   * A sealed interface defining parameter objects for attempting first factor verification in the
   * sign-in process.
   *
   * Each implementation represents a different verification strategy that can be used to complete
   * the first factor authentication step.
   *
   * The [strategy] value depends on the object's identifier value. Each authentication identifier
   * supports different verification strategies.
   */
  @Serializable
  public sealed interface AttemptFirstFactorParams {

    /**
     * The [strategy] value depends on the object's identifier value. Each authentication identifier
     * supports different verification strategies.
     */
    public val strategy: String

    /**
     * Parameters for email code verification strategy.
     *
     * @property code The verification code received via email.
     */
    @Serializable
    public data class EmailCode(
      val code: String,
      override val strategy: String = AuthStrategy.EmailCode.value,
    ) : AttemptFirstFactorParams

    /**
     * Parameters for phone code verification strategy.
     *
     * @property code The verification code received via SMS.
     */
    @Serializable
    public data class PhoneCode(
      val code: String,
      override val strategy: String = AuthStrategy.PhoneCode.value,
    ) : AttemptFirstFactorParams

    /**
     * Parameters for password verification strategy.
     *
     * @property password The user's password.
     */
    @Serializable
    public data class Password(
      @SerialName("password") val password: String,
      override val strategy: String = AuthStrategy.Password.value,
    ) : AttemptFirstFactorParams

    /**
     * Parameters for passkey verification strategy.
     *
     * @property publicKeyCredential The passkey credential for authentication.
     * @see PasskeyService for generating the credential.
     */
    @Serializable
    public data class Passkey(
      @SerialName("public_key_credential") val publicKeyCredential: String,
      override val strategy: String = AuthStrategy.Passkey.value,
    ) : AttemptFirstFactorParams

    /**
     * Parameters for reset password email code verification strategy.
     *
     * @property code The verification code received via email for password reset.
     */
    @Serializable
    public data class ResetPasswordEmailCode(
      val code: String,
      override val strategy: String = AuthStrategy.ResetPasswordEmailCode.value,
    ) : AttemptFirstFactorParams

    /**
     * Parameters for reset password phone code verification strategy.
     *
     * @property code The verification code received via SMS for password reset.
     */
    @Serializable
    public data class ResetPasswordPhoneCode(
      val code: String,
      override val strategy: String = AuthStrategy.ResetPasswordPhoneCode.value,
    ) : AttemptFirstFactorParams
  }

  /**
   * Parameters for second factor authentication strategies.
   *
   * Each implementation represents a different second factor verification method that can be used
   * to complete multi-factor authentication (MFA) during the sign-in process.
   */
  @Serializable
  public sealed interface AttemptSecondFactorParams {
    public val strategy: String

    @Serializable
    public data class PhoneCode(
      val code: String,
      override val strategy: String = AuthStrategy.PhoneCode.value,
    ) : AttemptSecondFactorParams

    @Serializable
    public data class TOTP(
      val code: String,
      override val strategy: String = AuthStrategy.Totp.value,
    ) : AttemptSecondFactorParams

    @Serializable
    public data class BackupCode(
      val code: String,
      override val strategy: String = AuthStrategy.BackupCode.value,
    ) : AttemptSecondFactorParams

    @Serializable
    public data class EmailCode(
      val code: String,
      override val strategy: String = AuthStrategy.EmailCode.value,
    ) : AttemptSecondFactorParams

    @Serializable
    public data class Passkey(
      @SerialName("public_key_credential") val publicKeyCredential: String,
      override val strategy: String = AuthStrategy.Passkey.value,
    ) : AttemptSecondFactorParams
  }

  /**
   * Parameters for authenticating with a redirect to an external provider.
   *
   * This includes OAuth providers and Enterprise SSO configurations that require redirecting the
   * user to an external authentication provider.
   *
   * @property redirectUrl The URL to redirect to after authentication.
   * @property legalAccepted Whether the user has accepted the legal terms. A sign-in does not take
   *   it, so it is sent only if the flow transfers to a sign-up.
   * @property emailAddress The user's email address for pre-filling authentication forms.
   * @property identifier The user's identifier for authentication.
   */
  public sealed interface AuthenticateWithRedirectParams {
    public val redirectUrl: String
    public val legalAccepted: Boolean?
    public val emailAddress: String?
    public val identifier: String?

    /**
     * Parameters for authenticating with an OAuth provider using a redirect flow.
     *
     * @param provider The OAuth provider to use for authentication. You can use a predefined
     *   [OAuthProvider] or a custom one.
     * @param redirectUrl The URL to redirect to after the user completes the authentication flow
     *   with the provider. Defaults to the first redirect URL configured in your Clerk Dashboard.
     * @param emailAddress The user's email address, which can be used to pre-fill the
     *   authentication form on the provider's site.
     * @param legalAccepted Indicates whether the user has accepted any legal terms, such as a
     *   privacy policy or terms of service. A sign-in does not take it, so it is sent only if the
     *   flow transfers to a sign-up.
     * @param identifier The user's identifier for authentication, which can be an email address or
     *   phone number.
     */
    @Serializable
    public data class OAuth(
      val provider: OAuthProvider,
      @SerialName("redirect_url")
      override val redirectUrl: String = RedirectConfiguration.DEFAULT_REDIRECT_URL,
      @SerialName("email_address") override val emailAddress: String? = null,
      @SerialName("legal_accepted") override val legalAccepted: Boolean? = null,
      override val identifier: String? = null,
    ) : AuthenticateWithRedirectParams

    /**
     * Enterprise SSO params for redirect authentication.
     *
     * @property strategy The Enterprise SSO strategy identifier.
     * @property redirectUrl The URL to redirect to after authentication.
     * @property legalAccepted Whether the user has accepted the legal terms. A sign-in does not
     *   take it, so it is sent only if the flow transfers to a sign-up.
     * @property emailAddress The user's email address for pre-filling authentication forms.
     * @property identifier The user's identifier for authentication.
     * @property enterpriseConnectionId The enterprise connection to use when more than one matches
     *   the email address.
     */
    @Serializable
    public data class EnterpriseSSO(
      val strategy: String = AuthStrategy.EnterpriseSso.value,
      @SerialName("redirect_url") override val redirectUrl: String,
      @SerialName("legal_accepted") override val legalAccepted: Boolean? = null,
      @SerialName("email_address") override val emailAddress: String? = null,
      override val identifier: String? = null,
      @SerialName("enterprise_connection_id") val enterpriseConnectionId: String? = null,
    ) : AuthenticateWithRedirectParams
  }

  /**
   * A sealed interface defining parameter objects for preparing first factor verification.
   *
   * This interface is used to specify which verification strategy should be prepared before
   * attempting the first factor authentication.
   *
   * @property strategy The verification strategy to use for the first factor authentication.
   */
  @Serializable
  public sealed interface PrepareFirstFactorParams {
    /**
     * Enumeration of available first factor verification strategies.
     *
     * Each strategy represents a different method of verifying the user's identity during the first
     * factor authentication step.
     */
    public val strategy: String

    @Serializable
    public data class EmailCode(
      @SerialName("email_address_id") val emailAddressId: String,
      override val strategy: String = AuthStrategy.EmailCode.value,
    ) : PrepareFirstFactorParams

    @Serializable
    public data class PhoneCode(
      @SerialName("phone_number_id") val phoneNumberId: String,
      override val strategy: String = AuthStrategy.PhoneCode.value,
    ) : PrepareFirstFactorParams

    @Serializable
    public data class EmailLink(
      @SerialName("email_address_id") val emailAddressId: String,
      @SerialName("redirect_uri") val redirectUri: String,
      @SerialName("code_challenge") val codeChallenge: String,
      @SerialName("code_challenge_method") val codeChallengeMethod: String = "S256",
      override val strategy: String = AuthStrategy.EmailLink.value,
    ) : PrepareFirstFactorParams

    @Serializable
    public data class ResetPasswordEmailCode(
      @SerialName("email_address_id") val emailAddressId: String,
      override val strategy: String = AuthStrategy.ResetPasswordEmailCode.value,
    ) : PrepareFirstFactorParams

    @Serializable
    public data class ResetPasswordPhoneCode(
      @SerialName("phone_number_id") val phoneNumberId: String,
      override val strategy: String = AuthStrategy.ResetPasswordPhoneCode.value,
    ) : PrepareFirstFactorParams

    @Serializable
    public data class OAuth(
      override val strategy: String,
      @SerialName("redirect_url") val redirectUrl: String,
    ) : PrepareFirstFactorParams

    @Serializable
    public data class EnterpriseSSO(
      override val strategy: String = AuthStrategy.EnterpriseSso.value,
      @SerialName("redirect_url")
      val redirectUrl: String = RedirectConfiguration.DEFAULT_REDIRECT_URL,
      @SerialName("enterprise_connection_id") val enterpriseConnectionId: String? = null,
    ) : PrepareFirstFactorParams

    @Serializable
    public data class Passkey(override val strategy: String = AuthStrategy.Passkey.value) :
      PrepareFirstFactorParams
  }

  /**
   * A parameter object for preparing the second factor verification.
   *
   * This class is used to specify the strategy and related details for preparing a second factor
   * authentication method. For example, if you want to use a one-time code sent to the user's
   * phone, you would set the strategy to "phone_code".
   *
   * @property strategy The strategy to use for second factor verification. Common values are
   *   `phone_code` and `email_code`.
   * @property phoneNumberId The ID of the phone number to use for `phone_code` verification. This
   *   is typically retrieved from the `supportedSecondFactors` list on the `SignIn` object.
   * @property emailAddressId The ID of the email address to use for `email_code` verification. This
   *   is typically retrieved from the `supportedSecondFactors` list on the `SignIn` object.
   * @see SignIn.prepareSecondFactor
   */
  @Serializable
  public data class PrepareSecondFactorParams(
    /** The strategy used for second factor verification. */
    val strategy: String = AuthStrategy.PhoneCode.value,
    @SerialName("phone_number_id") val phoneNumberId: String? = null,
    @SerialName("email_address_id") val emailAddressId: String? = null,
  ) {
    public companion object {
      @Deprecated(
        "Use the typed com.clerk.api.auth.types.Strategy.PhoneCode instead, or " +
          "Strategy.PhoneCode.value for the raw string. Note that Strategy.PhoneCode.value " +
          "is not a compile-time constant, so it cannot be used in const contexts."
      )
      public const val PHONE_CODE: String = "phone_code"
      @Deprecated(
        "Use the typed com.clerk.api.auth.types.Strategy.EmailCode instead, or " +
          "Strategy.EmailCode.value for the raw string. Note that Strategy.EmailCode.value " +
          "is not a compile-time constant, so it cannot be used in const contexts."
      )
      public const val EMAIL_CODE: String = "email_code"
      @Deprecated(
        "Use the typed com.clerk.api.auth.types.Strategy.Passkey instead, or " +
          "Strategy.Passkey.value for the raw string. Note that Strategy.Passkey.value " +
          "is not a compile-time constant, so it cannot be used in const contexts."
      )
      public const val PASSKEY: String = "passkey"
    }
  }

  public sealed class PrepareSecondFactorStrategy {

    public data class PhoneCode(val phoneNumberId: String? = null) : PrepareSecondFactorStrategy()

    public data class EmailCode(val emailAddressId: String? = null) : PrepareSecondFactorStrategy()

    public data object Passkey : PrepareSecondFactorStrategy()

    public fun toParams(): PrepareSecondFactorParams =
      when (this) {
        is PhoneCode ->
          PrepareSecondFactorParams(
            strategy = AuthStrategy.PhoneCode.value,
            phoneNumberId = phoneNumberId,
          )
        is EmailCode ->
          PrepareSecondFactorParams(
            strategy = AuthStrategy.EmailCode.value,
            emailAddressId = emailAddressId,
          )
        Passkey -> PrepareSecondFactorParams(strategy = AuthStrategy.Passkey.value)
      }
  }

  /**
   * Parameters for resetting a user's password during the sign-in process.
   *
   * @property password The new password to set for the user.
   * @property signOutOfOtherSessions Whether to sign out of all other sessions when the password is
   *   reset.
   */
  @Serializable
  public data class ResetPasswordParams(
    val password: String,
    @SerialName("sign_out_of_other_sessions") val signOutOfOtherSessions: Boolean = false,
  )

  /**
   * Container object for sign-in creation parameters and strategies.
   *
   * Note: if you want to sign in with OAuth or Enterprise SSO, use the
   * `SignIn.authenticateWithRedirect()` method instead. Relatedly, If you are using the
   * `SignIn.authenticateWithRedirect()` method, you do not need to call `SignIn.create()` first.
   * The `SignIn.authenticateWithRedirect()` method will handle the creation of the SignIn object
   * internally.
   */
  public object CreateParams {

    /**
     * A sealed interface defining different strategies for creating a sign-in.
     *
     * Each implementation represents a different method of initiating the sign-in process.
     */
    @Serializable
    public sealed interface Strategy {
      /** The authentication strategy identifier. */
      public val strategy: String?

      /**
       * Email code sign-in strategy.
       *
       * @property identifier The email address to send the verification code to.
       */
      @Serializable
      public data class EmailCode(
        val identifier: String,
        override val strategy: String = AuthStrategy.EmailCode.value,
      ) : Strategy

      /**
       * Phone code sign-in strategy.
       *
       * @property identifier The phone number to send the verification code to.
       */
      @Serializable
      public data class PhoneCode(
        val identifier: String,
        override val strategy: String = AuthStrategy.PhoneCode.value,
      ) : Strategy

      /**
       * Password sign-in strategy.
       *
       * @property identifier The email address or username for password authentication.
       */
      @Serializable
      public data class Password(
        val identifier: String,
        val password: String,
        override val strategy: String = AuthStrategy.Password.value,
      ) : Strategy

      @Serializable
      public data class ResetPasswordEmailCode(
        val identifier: String,
        override val strategy: String = AuthStrategy.ResetPasswordEmailCode.value,
      ) : Strategy

      @Serializable
      public data class ResetPasswordPhoneCode(
        val identifier: String,
        override val strategy: String = AuthStrategy.ResetPasswordPhoneCode.value,
      ) : Strategy

      /**
       * Transfer strategy for account transfer scenarios.
       *
       * This strategy is used when transferring an existing session or account state.
       */
      @Serializable
      public data class Transfer(override val strategy: String = AuthStrategy.Transfer.value) :
        Strategy

      /**
       * Ticket strategy for authentication using a ticket.
       *
       * @param strategy The strategy identifier for ticket authentication.
       * @param identifier The identifier for the ticket authentication.
       * @param ticket The ticket used for authentication. **
       */
      @Serializable
      public data class Ticket(
        val ticket: String,
        override val strategy: String = AuthStrategy.Ticket.value,
      ) : Strategy

      /** Passkey strategy for authentication using a passkey. */
      @Serializable
      public data class Passkey(override val strategy: String = AuthStrategy.Passkey.value) :
        Strategy

      /**
       * Biometric-credential strategy for authentication using a locally enrolled biometric
       * credential.
       *
       * @property id The biometric credential ID to use. When omitted, the available local
       *   credential is used.
       * @property identifierHint A local-only user identifier hint used to choose a matching
       *   credential.
       * @property promptTitle The title shown in the system authentication prompt.
       * @property promptSubtitle The subtitle shown in the system authentication prompt.
       */
      @Serializable
      public data class BiometricCredential(
        val id: String? = null,
        val identifierHint: String? = null,
        val promptTitle: String? = null,
        val promptSubtitle: String? = null,
        override val strategy: String = AuthStrategy.TrustedDevice.value,
      ) : Strategy

      @Serializable
      public data class Identifier(
        override val strategy: String? = null,
        val identifier: String,
        val password: String? = null,
      ) : Strategy
    }
  }

  /** Enumerates the types of credential requests supported by the service. */
  @Serializable
  public enum class CredentialType {
    /** Request for a public key credential (passkey). */
    PASSKEY,

    /** Request for a password credential. */
    PASSWORD,

    /** Request for a Google ID token credential. */
    GOOGLE,

    /** Unknown credential type - used as fallback for unrecognized types. */
    UNKNOWN,
  }

  public companion object {
    internal fun fromPayload(payload: SignInPayload): SignIn =
      SignIn(
        id = payload.id,
        status = Status.fromSerializedValue(payload.status),
        supportedIdentifiers = payload.supportedIdentifiers,
        identifier = payload.identifier,
        supportedFirstFactors = payload.supportedFirstFactors,
        supportedSecondFactors = payload.supportedSecondFactors,
        firstFactorVerification = payload.firstFactorVerification,
        secondFactorVerification = payload.secondFactorVerification,
        userData = payload.userData,
        createdSessionId = payload.createdSessionId,
        statusRawValue = payload.status,
      )

    /**
     * Starts the sign in process.
     *
     * **Note:** Prefer using `Clerk.auth.signIn` or other `Clerk.auth.*` methods for new code.
     *
     * @param params The strategy to authenticate with.
     * @return A [ClerkResult] containing the created [SignIn] object on success, or a
     *   [ClerkErrorResponse] on failure.
     */
    @Deprecated(
      message =
        "Use the Clerk.auth method for your strategy: signIn { }, signInWithPassword { }, " +
          "signInWithOtp { }, signInWithTicket(), signInWithPasskey() or signInWithBiometrics(). " +
          "For a password reset, start with signIn { } and then call sendResetPasswordCode { }. " +
          "For Strategy.Transfer, use transferToSignIn(). " +
          "This overload will be removed in the next major version.",
      level = DeprecationLevel.WARNING,
    )
    public suspend fun create(
      params: CreateParams.Strategy
    ): ClerkResult<SignIn, ClerkErrorResponse> = Clerk.auth.createSignIn(params)

    /**
     * Starts the sign in process with a passkey.
     *
     * @param params The passkey strategy to authenticate with.
     * @param preferImmediatelyAvailableCredentials Whether the credential provider should only
     *   return credentials available without extra provider UI.
     * @return A [ClerkResult] containing the created [SignIn] object on success, or a
     *   [ClerkErrorResponse] on failure.
     */
    @Deprecated(
      message =
        "Use Clerk.auth.signInWithPasskey(). This overload will be removed in the next major " +
          "version.",
      replaceWith =
        ReplaceWith(
          "Clerk.auth.signInWithPasskey(preferImmediatelyAvailableCredentials)",
          "com.clerk.api.Clerk",
        ),
      level = DeprecationLevel.WARNING,
    )
    @Suppress("UnusedParameter")
    public suspend fun create(
      params: CreateParams.Strategy.Passkey,
      preferImmediatelyAvailableCredentials: Boolean = false,
    ): ClerkResult<SignIn, ClerkErrorResponse> {
      return Clerk.auth.signInWithPasskey(
        preferImmediatelyAvailableCredentials = preferImmediatelyAvailableCredentials
      )
    }

    /**
     * Creates a new SignIn object with the provided parameters.
     *
     * The map is posted as given: no `locale` is added and `strategy=passkey` or
     * `strategy=biometric_credential` is not dispatched to the local credential services.
     *
     * @param params The raw parameters to create the SignIn object with.
     * @return A [ClerkResult] containing the created [SignIn] object on success, or a
     *   [ClerkErrorResponse] on failure.
     */
    @Deprecated(
      message =
        "Use the Clerk.auth method for your strategy: signIn { }, signInWithPassword { }, " +
          "signInWithOtp { }, signInWithTicket(), signInWithPasskey() or signInWithBiometrics(). " +
          "This overload posts the map as given, without the locale or the local passkey and " +
          "biometric handling, and will be removed in the next major version.",
      level = DeprecationLevel.WARNING,
    )
    public suspend fun create(
      params: Map<String, String>
    ): ClerkResult<SignIn, ClerkErrorResponse> {
      return Clerk.auth.reportingFailures { ClerkApi.signIn.createSignIn(params) }
    }

    /**
     * Authenticates the user with a token generated from Google identity services.
     *
     * @param transferable Whether this authentication flow allows transferring to a sign-up if the
     *   user doesn't have an account. Defaults to `true`.
     * @return A [ClerkResult] containing the [OAuthResult] on success, or a [ClerkErrorResponse] on
     *   failure.
     */
    @Deprecated(
      message =
        "Use Clerk.auth.signInWithGoogleOneTap(). This method will be removed in the next major " +
          "version.",
      replaceWith =
        ReplaceWith("Clerk.auth.signInWithGoogleOneTap(transferable)", "com.clerk.api.Clerk"),
      level = DeprecationLevel.WARNING,
    )
    public suspend fun authenticateWithGoogleOneTap(
      transferable: Boolean = true
    ): ClerkResult<OAuthResult, ClerkErrorResponse> {
      return Clerk.auth.signInWithGoogleOneTap(transferable)
    }

    /**
     * Initiates the sign-in process using an OAuth or Enterprise SSO redirect flow.
     *
     * @param params The parameters for the redirect-based authentication.
     * @param transferable Whether this authentication flow allows transferring to a sign-up if the
     *   user doesn't have an account. Defaults to `true`.
     * @return A [ClerkResult] containing the result of the authentication flow. The [OAuthResult]
     *   could contain either a sign-in or sign-up result, depending on whether an account transfer
     *   took place (i.e. if the user didn't have an account and a sign up was created instead).
     * @see [AuthenticateWithRedirectParams]
     * @see [OAuthProvider](https://clerk.com/docs/references/javascript/types/sso)
     *
     * ### Example usage:
     * ```kotlin
     * SignIn.authenticateWithRedirect(
     *   AuthenticateWithRedirectParams.OAuth(provider = OAuthProvider.GOOGLE)
     * ).onSuccess { result ->
     *   // Handle the result
     * }.onFailure { error ->
     *   // Handle the error
     * }
     * ```
     */
    public suspend fun authenticateWithRedirect(
      params: AuthenticateWithRedirectParams,
      transferable: Boolean = true,
    ): ClerkResult<OAuthResult, ClerkErrorResponse> {
      return Clerk.auth.authenticateSignInWithRedirect(params, transferable)
    }

    /** Authenticates using the Google Credential Manager. */
    public suspend fun authenticateWithGoogleCredential(
      credentialTypes: List<CredentialType>
    ): ClerkResult<SignIn, ClerkErrorResponse> {
      return Clerk.auth.reportingFailures {
        GoogleCredentialAuthenticationService.signInWithGoogleCredential(
          credentialTypes = credentialTypes
        )
      }
    }
  }
}

@Serializable
internal data class SignInPayload(
  val id: String,
  val status: String = "unknown",
  @SerialName("supported_identifiers") val supportedIdentifiers: List<String>? = null,
  val identifier: String? = null,
  @SerialName("supported_first_factors") val supportedFirstFactors: List<Factor>? = null,
  @SerialName("supported_second_factors") val supportedSecondFactors: List<Factor>? = null,
  @SerialName("first_factor_verification") val firstFactorVerification: Verification? = null,
  @SerialName("second_factor_verification") val secondFactorVerification: Verification? = null,
  @SerialName("user_data") val userData: SignIn.UserData? = null,
  @SerialName("created_session_id") val createdSessionId: String? = null,
)

internal object SignInSerializer : KSerializer<SignIn> {
  override val descriptor: SerialDescriptor =
    SerialDescriptor("com.clerk.api.signin.SignIn", SignInPayload.serializer().descriptor)

  override fun serialize(encoder: Encoder, value: SignIn) {
    encoder.encodeSerializableValue(
      SignInPayload.serializer(),
      SignInPayload(
        id = value.id,
        status = value.statusRawValue,
        supportedIdentifiers = value.supportedIdentifiers,
        identifier = value.identifier,
        supportedFirstFactors = value.supportedFirstFactors,
        supportedSecondFactors = value.supportedSecondFactors,
        firstFactorVerification = value.firstFactorVerification,
        secondFactorVerification = value.secondFactorVerification,
        userData = value.userData,
        createdSessionId = value.createdSessionId,
      ),
    )
  }

  override fun deserialize(decoder: Decoder): SignIn {
    val payload = decoder.decodeSerializableValue(SignInPayload.serializer())
    return SignIn.fromPayload(payload)
  }
}

// region Internal Extension Functions (for SDK internal use)

/**
 * Begins the first factor verification process.
 *
 * Prefer the step method for the factor, such as [sendEmailCode], [sendEmailLink] or
 * [authenticateWithOAuth]. Use this for an email link with a PKCE challenge you generated yourself;
 * [sendEmailLink] generates and stores its own.
 *
 * @param params The parameters for preparing the first factor verification.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure.
 */
public suspend fun SignIn.prepareFirstFactor(
  params: SignIn.PrepareFirstFactorParams
): ClerkResult<SignIn, ClerkErrorResponse> = prepareFirstFactorImpl(params)

/** Canonical implementation behind [prepareFirstFactor] and the first-factor `send*` methods. */
internal suspend fun SignIn.prepareFirstFactorImpl(
  params: SignIn.PrepareFirstFactorParams
): ClerkResult<SignIn, ClerkErrorResponse> =
  Clerk.auth.reportingFailures {
    val paramsStrategy = AuthStrategy.from(params.strategy)
    val isResetPasswordStrategy =
      paramsStrategy == AuthStrategy.ResetPasswordEmailCode ||
        paramsStrategy == AuthStrategy.ResetPasswordPhoneCode
    val isRedirectStrategy = params.isRedirectStrategy
    val canPrepareFromStatus =
      if (isRedirectStrategy) {
        status == SignIn.Status.NEEDS_IDENTIFIER || status == SignIn.Status.NEEDS_FIRST_FACTOR
      } else {
        status == SignIn.Status.NEEDS_FIRST_FACTOR
      }

    val supportedFirstFactorStrategies = supportedFirstFactors?.map { it.strategyType }.orEmpty()
    val validationError =
      when {
        !isResetPasswordStrategy && !canPrepareFromStatus ->
          invalidPrepareState(
            code = "sign_in_status_invalid",
            longMessage = "Cannot prepare first factor while sign-in status is ${status.name}",
          )
        !isResetPasswordStrategy &&
          !isRedirectStrategy &&
          paramsStrategy !in supportedFirstFactorStrategies ->
          invalidPrepareState(
            code = FIRST_FACTOR_STRATEGY_NOT_SUPPORTED,
            longMessage = "${params.strategy} is not supported for this sign-in attempt",
          )
        else -> null
      }

    validationError
      ?: if (isRedirectStrategy) {
        prepareRedirectFirstFactor(params.toFormFields())
      } else {
        ClerkApi.signIn.prepareSignInFirstFactor(this.id, params.toFormFields())
      }
  }

private val SignIn.PrepareFirstFactorParams.isRedirectStrategy: Boolean
  get() =
    this is SignIn.PrepareFirstFactorParams.OAuth ||
      this is SignIn.PrepareFirstFactorParams.EnterpriseSSO

/**
 * Sends a verification code to the user's phone number for first factor authentication.
 *
 * This is a convenience method that prepares the phone code verification strategy. The verification
 * code will be sent via SMS to the phone number associated with the sign-in.
 *
 * @param phoneNumberId Optional ID of the phone number to send the code to. If not provided, the
 *   phone number ID will be automatically retrieved from the supported first factors.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure.
 */
public suspend fun SignIn.sendPhoneCode(
  phoneNumberId: String? = null
): ClerkResult<SignIn, ClerkErrorResponse> =
  Clerk.auth.reportingFailures {
    val phoneId =
      phoneNumberId
        ?: supportedFirstFactors?.find { it.strategyType == AuthStrategy.PhoneCode }?.phoneNumberId
        ?: return@reportingFailures invalidPrepareState(
          code = FIRST_FACTOR_STRATEGY_NOT_SUPPORTED,
          longMessage = "No phone number found for phone_code strategy",
        )
    prepareFirstFactorImpl(SignIn.PrepareFirstFactorParams.PhoneCode(phoneNumberId = phoneId))
  }

/**
 * Sends a verification code to the user's email address for first factor authentication.
 *
 * This is a convenience method that prepares the email code verification strategy. The verification
 * code will be sent to the email address associated with the sign-in.
 *
 * @param emailAddressId Optional ID of the email address to send the code to. If not provided, the
 *   email address ID will be automatically retrieved from the supported first factors.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure.
 */
public suspend fun SignIn.sendEmailCode(
  emailAddressId: String? = null
): ClerkResult<SignIn, ClerkErrorResponse> =
  Clerk.auth.reportingFailures {
    val emailId =
      emailAddressId
        ?: supportedFirstFactors?.find { it.strategyType == AuthStrategy.EmailCode }?.emailAddressId
        ?: return@reportingFailures invalidPrepareState(
          code = FIRST_FACTOR_STRATEGY_NOT_SUPPORTED,
          longMessage = "No email address found for email_code strategy",
        )
    prepareFirstFactorImpl(SignIn.PrepareFirstFactorParams.EmailCode(emailAddressId = emailId))
  }

/**
 * Prepares the second factor verification for the sign-in process.
 *
 * An explicit [phoneNumberId] sends a phone code to that number, even when [supportedSecondFactors]
 * does not list it, and wins over [emailAddressId]. An explicit [emailAddressId] sends an email
 * code. Without either, the first supported phone code factor is used, then the first supported
 * email code factor.
 *
 * @param phoneNumberId Optional phone number ID to send a phone code to.
 * @param emailAddressId Optional email address ID to send an email code to.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure. Fails without contacting Clerk when the sign-in is not
 *   awaiting a second factor or no phone or email code factor is available.
 */
@Deprecated(
  message =
    "Use sendMfaPhoneCode(phoneNumberId) or sendMfaEmailCode(emailAddressId), or " +
      "prepareSecondFactor(PrepareSecondFactorStrategy) to pick the channel explicitly. Called " +
      "with no ids, this picks phone and then email; sendMfaPhoneCode() and sendMfaEmailCode() " +
      "each fail when their channel is unavailable, so check supportedSecondFactors to choose. " +
      "This overload will be removed in the next major version.",
  level = DeprecationLevel.WARNING,
)
public suspend fun SignIn.prepareSecondFactor(
  phoneNumberId: String? = null,
  emailAddressId: String? = null,
): ClerkResult<SignIn, ClerkErrorResponse> =
  Clerk.auth.reportingFailures {
    if (!canPrepareSecondFactor) return@reportingFailures invalidSecondFactorState()

    val secondFactors = supportedSecondFactors.orEmpty()
    val phoneFactor = secondFactors.find { it.strategyType == AuthStrategy.PhoneCode }
    val emailFactor = secondFactors.find { it.strategyType == AuthStrategy.EmailCode }
    val strategy =
      when {
        // An explicit id names the channel; only fall back to the supported factors without one.
        phoneNumberId != null -> SignIn.PrepareSecondFactorStrategy.PhoneCode(phoneNumberId)
        emailAddressId != null -> SignIn.PrepareSecondFactorStrategy.EmailCode(emailAddressId)
        phoneFactor != null ->
          SignIn.PrepareSecondFactorStrategy.PhoneCode(phoneFactor.phoneNumberId)
        emailFactor != null ->
          SignIn.PrepareSecondFactorStrategy.EmailCode(emailFactor.emailAddressId)
        else ->
          return@reportingFailures noSecondFactor(
            "${AuthStrategy.PhoneCode.value} or ${AuthStrategy.EmailCode.value}"
          )
      }

    prepareSecondFactor(strategy)
  }

internal fun invalidPrepareState(
  code: String,
  longMessage: String,
): ClerkResult.Failure<ClerkErrorResponse> =
  localFailure(code = code, longMessage = longMessage, message = "is invalid")

internal const val FIRST_FACTOR_STRATEGY_NOT_SUPPORTED = "first_factor_strategy_not_supported"
internal const val SECOND_FACTOR_STRATEGY_NOT_SUPPORTED = "second_factor_strategy_not_supported"

/**
 * Sends a verification code to the user's phone number for MFA (second factor) authentication.
 *
 * This is a convenience method that prepares the phone code verification strategy for second factor
 * authentication. The verification code will be sent via SMS to the phone number associated with
 * the user's MFA settings.
 *
 * @param phoneNumberId Optional ID of the phone number to send the code to. If not provided, the
 *   phone number ID will be automatically retrieved from the supported second factors.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure. Fails without contacting Clerk when the sign-in is not
 *   awaiting a second factor or no phone number is available.
 */
public suspend fun SignIn.sendMfaPhoneCode(
  phoneNumberId: String? = null
): ClerkResult<SignIn, ClerkErrorResponse> =
  Clerk.auth.reportingFailures {
    if (!canPrepareSecondFactor) return@reportingFailures invalidSecondFactorState()
    val phoneId =
      phoneNumberId
        ?: supportedSecondFactors?.find { it.strategyType == AuthStrategy.PhoneCode }?.phoneNumberId
        ?: return@reportingFailures noSecondFactor(AuthStrategy.PhoneCode.value)
    prepareSecondFactor(SignIn.PrepareSecondFactorStrategy.PhoneCode(phoneNumberId = phoneId))
  }

/**
 * Sends a verification code to the user's email address for MFA (second factor) authentication.
 *
 * This is a convenience method that prepares the email code verification strategy for second factor
 * authentication. The verification code will be sent to the email address associated with the
 * user's MFA settings.
 *
 * @param emailAddressId Optional ID of the email address to send the code to. If not provided, the
 *   email address ID will be automatically retrieved from the supported second factors.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure. Fails without contacting Clerk when the sign-in is not
 *   awaiting a second factor or no email address is available.
 */
public suspend fun SignIn.sendMfaEmailCode(
  emailAddressId: String? = null
): ClerkResult<SignIn, ClerkErrorResponse> =
  Clerk.auth.reportingFailures {
    if (!canPrepareSecondFactor) return@reportingFailures invalidSecondFactorState()
    val emailId =
      emailAddressId
        ?: supportedSecondFactors
          ?.find { it.strategyType == AuthStrategy.EmailCode }
          ?.emailAddressId
        ?: return@reportingFailures noSecondFactor(AuthStrategy.EmailCode.value)
    prepareSecondFactor(SignIn.PrepareSecondFactorStrategy.EmailCode(emailAddressId = emailId))
  }

/**
 * Attempts to complete the first factor verification process.
 *
 * @param params The parameters for the first factor verification.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure.
 */
public suspend fun SignIn.attemptFirstFactor(
  params: SignIn.AttemptFirstFactorParams
): ClerkResult<SignIn, ClerkErrorResponse> {
  return Clerk.auth.reportingFailures {
    ClerkApi.signIn.attemptFirstFactor(id = this.id, params = params.toFormFields())
  }
}

/**
 * Attempts to complete the second factor verification process.
 *
 * Prefer [verifyMfaCode] for codes and [authenticateWithPasskey] for a passkey. Use this to submit
 * a passkey credential obtained from your own Credential Manager UI.
 *
 * @param params The parameters for the second factor verification.
 * @return A [ClerkResult] containing the updated [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure.
 */
public suspend fun SignIn.attemptSecondFactor(
  params: SignIn.AttemptSecondFactorParams
): ClerkResult<SignIn, ClerkErrorResponse> = attemptSecondFactorImpl(params)

/** Canonical implementation behind [attemptSecondFactor] and [verifyMfaCode]. */
internal suspend fun SignIn.attemptSecondFactorImpl(
  params: SignIn.AttemptSecondFactorParams
): ClerkResult<SignIn, ClerkErrorResponse> {
  return Clerk.auth.reportingFailures {
    ClerkApi.signIn.attemptSecondFactor(id = this.id, params = params.toFormFields())
  }
}

/**
 * Retrieves the current state of the SignIn object from the server.
 *
 * @param rotatingTokenNonce Optional nonce for rotating token validation.
 * @return A [ClerkResult] containing the refreshed [SignIn] object on success, or a
 *   [ClerkErrorResponse] on failure.
 */
@Deprecated(
  message = "Use reload(). This method will be removed in the next major version.",
  replaceWith = ReplaceWith("reload(rotatingTokenNonce)", "com.clerk.api.signin.reload"),
  level = DeprecationLevel.WARNING,
)
public suspend fun SignIn.get(
  rotatingTokenNonce: String? = null
): ClerkResult<SignIn, ClerkErrorResponse> = reload(rotatingTokenNonce)

// endregion
