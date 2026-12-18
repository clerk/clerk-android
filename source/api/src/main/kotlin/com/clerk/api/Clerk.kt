package com.clerk.api

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.annotation.RestrictTo
import com.clerk.api.Clerk.activeSession
import com.clerk.api.Clerk.activeUser
import com.clerk.api.Clerk.initialize
import com.clerk.api.Clerk.isInitialized
import com.clerk.api.Clerk.session
import com.clerk.api.Clerk.user
import com.clerk.api.appversion.AppVersionSupport
import com.clerk.api.appversion.AppVersionSupportStatus
import com.clerk.api.appversion.UpdateRequiredViewLauncher
import com.clerk.api.auth.Auth
import com.clerk.api.auth.AuthEvent
import com.clerk.api.auth.types.Strategy
import com.clerk.api.billing.Billing
import com.clerk.api.biometriccredential.BiometricCredentials
import com.clerk.api.configuration.ConfigurationManager
import com.clerk.api.configuration.PublishableKeyHelper
import com.clerk.api.locale.LocaleProvider
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.middleware.ManualClientSyncRequest
import com.clerk.api.network.middleware.incoming.responseOrder
import com.clerk.api.network.model.client.Client
import com.clerk.api.network.model.environment.CommerceSettings
import com.clerk.api.network.model.environment.Environment
import com.clerk.api.network.model.environment.InstanceEnvironmentType
import com.clerk.api.network.model.environment.PreferredSignInStrategy
import com.clerk.api.network.model.environment.UserSettings
import com.clerk.api.network.model.environment.enabledFirstFactorAttributes
import com.clerk.api.network.model.environment.supportEmailOrNull
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.network.model.factor.isResetFactor
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.organizations.Organization
import com.clerk.api.organizations.OrganizationMembership
import com.clerk.api.redirect.RedirectCoordinator
import com.clerk.api.restorecredentials.RestoreCredentials
import com.clerk.api.session.ReverificationConfig
import com.clerk.api.session.Session
import com.clerk.api.session.SessionTokenFetcher
import com.clerk.api.sharedsession.SharedSessionSyncCoordinator
import com.clerk.api.sharedsession.SharedSessionSyncProvider
import com.clerk.api.signin.SignIn
import com.clerk.api.sso.OAuthProvider
import com.clerk.api.state.CachedStateConfiguration
import com.clerk.api.state.ClientStateStore
import com.clerk.api.storage.StorageHelper
import com.clerk.api.storage.StorageKey
import com.clerk.api.ui.ClerkTheme
import com.clerk.api.user.User
import com.clerk.sdk.BuildConfig
import java.lang.ref.WeakReference
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Main entrypoint class for the Clerk SDK.
 *
 * Provides access to authentication state, user information, and core functionality for managing
 * user sessions and sign-in flows.
 */
@Suppress("TooManyFunctions")
public object Clerk {

  // region Configuration & Initialization

  private val configurationManager = ConfigurationManager()

  internal val stateStore: ClientStateStore =
    ClientStateStore(cacheConfiguration = ::cachedStateConfiguration).also { store ->
      store.listener = StateStoreListener
    }

  /** Coordinates persisted Clerk state between same-signed sibling apps when enabled. */
  internal var sharedSessionSyncCoordinator: SharedSessionSyncCoordinator? = null
    private set

  /**
   * Enable for additional debugging signals and logging.
   *
   * When enabled, provides verbose logging for SDK operations and API calls.
   *
   * Set this via [ClerkConfigurationOptions] in the [initialize] method. When enabled, provides
   * verbose logging for SDK operations and API calls. Defaults to `false`.
   */
  public var debugMode: Boolean = false
    private set

  /**
   * Optional proxy URL for network requests.
   *
   * Your Clerk app's proxy URL. Required for applications that run behind a reverse proxy. Must be
   * a full URL (for example, https://proxy.example.com/__clerk. Set this via
   * [ClerkConfigurationOptions] in the [initialize] method.
   */
  public var proxyUrl: String? = null
    private set

  internal lateinit var baseUrl: String

  internal var applicationContext: WeakReference<Context>? = null

  internal var currentActivity: WeakReference<Activity>? = null

  @get:RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
  public val foregroundActivity: Activity?
    get() = currentActivity?.get()

  private var trackedApplication: Application? = null

  private val activityLifecycleCallbacks =
    object : Application.ActivityLifecycleCallbacks {
      override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) {
        currentActivity = WeakReference(activity)
      }

      override fun onActivityStarted(activity: Activity) {
        currentActivity = WeakReference(activity)
      }

      override fun onActivityResumed(activity: Activity) {
        currentActivity = WeakReference(activity)
        UpdateRequiredViewLauncher.onActivityResumed(activity)
      }

      override fun onActivityPaused(activity: Activity) = Unit

      override fun onActivityStopped(activity: Activity) {
        if (currentActivity?.get() == activity && !activity.isChangingConfigurations) {
          currentActivity = null
        }
      }

      override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) =
        Unit

      override fun onActivityDestroyed(activity: Activity) {
        if (currentActivity?.get() == activity) {
          currentActivity = null
        }
      }
    }

  internal var applicationId: String? = null

  /**
   * Reactive state indicating whether this Clerk instance allows multiple sessions on the same
   * client.
   *
   * When enabled, a client can hold sessions for multiple accounts and switch the active session by
   * updating [Client.lastActiveSessionId].
   */
  public val multiSessionModeIsEnabledFlow: StateFlow<Boolean> =
    stateStore.multiSessionModeIsEnabledFlow

  internal var environment: Environment?
    get() = stateStore.environment
    set(value) = stateStore.overwriteEnvironmentWithoutSideEffects(value)

  /** Receipt time for the latest authoritative client response used to reject stale snapshots. */
  internal val lastClientServerFetchAtMillis: Long?
    get() = stateStore.serverFetchAtMillis

  internal val clientUpdateCount: Long
    get() = stateStore.revision

  /**
   * The Client object representing the current device and its authentication state.
   *
   * Contains information about active sessions, sign-in attempts, and device-specific data. This is
   * initialized after the SDK's `initialize` method has been successfully called.
   *
   * Reading this before Clerk has a client throws [UninitializedPropertyAccessException]. Use
   * [clientFlow]`.value` for a read that returns `null` instead, or [Auth.currentSignIn],
   * [Auth.currentSignUp] and [Auth.sessions] for the parts of the client most flows need.
   */
  public val client: Client
    get() =
      clientOrNull
        ?: throw UninitializedPropertyAccessException(
          "lateinit property client has not been initialized"
        )

  internal val clientOrNull: Client?
    get() = stateStore.client

  /**
   * Reactive state for the current client.
   *
   * Emits `null` before initialization and after [reset]. Emits the current [Client] whenever Clerk
   * receives updated client state, including initialization, sign-in, sign-up, sign-out, session
   * mutations, and piggybacked API responses.
   */
  public val clientFlow: StateFlow<Client?> = stateStore.clientFlow

  internal val clientInitialized: Boolean
    get() = clientOrNull != null

  /**
   * Reactive state indicating whether the Clerk SDK has completed initialization.
   *
   * Observe this StateFlow to know when the SDK is ready for authentication operations. The SDK
   * must be initialized by calling [initialize] before most other methods can be used. Emits `true`
   * once initialization is complete, `false` otherwise.
   */
  public val isInitialized: StateFlow<Boolean> = configurationManager.isInitialized

  /**
   * The publishable key from Clerk Dashboard used for API authentication.
   *
   * This key determines the API base URL and connects the app to the correct Clerk instance. Set it
   * with [initialize], or change it with [switchConfiguration].
   */
  public var publishableKey: String?
    get() = configuredPublishableKey
    @Deprecated(
      "Assigning publishableKey does not reconfigure Clerk: the API base URL, the network " +
        "client, cached state and shared session sync keep using the key passed to initialize. " +
        "Use Clerk.switchConfiguration(context, publishableKey) to change keys. This setter " +
        "will become private in the next major version."
    )
    set(value) {
      configuredPublishableKey = value
    }

  internal var configuredPublishableKey: String? = null

  internal var initializedPublishableKey: String? = null

  /**
   * Whether to enable telemetry for the SDK.
   *
   * When enabled, the SDK may collect anonymous diagnostic and usage data to help improve Clerk's
   * products and services. This data does not include any personal identifiable information (PII).
   *
   * Set this via [ClerkConfigurationOptions] in the [initialize] method. Defaults to `true`.
   */
  public var telemetryEnabled: Boolean = true

  /**
   * Reactive state for initialization errors.
   *
   * Observe this StateFlow to detect when initialization has failed. When combined with
   * [isInitialized], this allows apps to handle initialization failures gracefully.
   *
   * Emits the last error that occurred during initialization, or null if initialization succeeded
   * or hasn't been attempted yet.
   *
   * Example usage:
   * ```kotlin
   * combine(Clerk.isInitialized, Clerk.initializationError) { initialized, error ->
   *     when {
   *         initialized -> UiState.Ready
   *         error != null -> UiState.InitializationFailed(error)
   *         else -> UiState.Loading
   *     }
   * }
   * ```
   */
  public val initializationError: StateFlow<Throwable?> = configurationManager.initializationError

  public val applicationName: String?
    get() = environment?.displayConfig?.applicationName

  @get:RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
  public val applicationNameFlow: StateFlow<String?> = stateStore.applicationNameFlow

  /**
   * The support email address configured for this application in the Clerk Dashboard.
   *
   * Prebuilt UI components use this address when directing users to contact support. Returns `null`
   * if the SDK is not initialized or no support email is configured.
   */
  public val supportEmail: String?
    get() = environment?.displayConfig?.supportEmailOrNull

  @get:RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
  public val prefersPasswordSignIn: Boolean
    get() = environment?.displayConfig?.preferredSignInStrategy == PreferredSignInStrategy.PASSWORD

  @get:RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
  public val supportEmailFlow: StateFlow<String?> = stateStore.supportEmailFlow

  @get:RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
  public val appVersionSupportResets: StateFlow<Long> = AppVersionSupport.resets

  /**
   * Whether this build of your app meets the minimum version set for it in the Clerk Dashboard.
   *
   * Collect this to show your own update screen after calling
   * [ClerkConfigurationOptions.withUpdateRequiredViewDisabled]. While Clerk rejects this build at
   * launch, [initializationError] stays null, and [isInitialized] stays false unless the SDK
   * restored state saved by an earlier launch, so check this before waiting on either.
   */
  public val appVersionSupportStatus: StateFlow<AppVersionSupportStatus> = AppVersionSupport.status

  /**
   * The current version of the Clerk Android SDK.
   *
   * @return A string representing the semantic version of the SDK (e.g., "1.0.0").
   */
  public val version: String
    get() = BuildConfig.SDK_VERSION

  public val instanceEnvironmentType: InstanceEnvironmentType
    get() =
      if (PublishableKeyHelper().isLive(publishableKey = publishableKey))
        InstanceEnvironmentType.PRODUCTION
      else InstanceEnvironmentType.DEVELOPMENT

  /**
   * Indicates whether prebuilt UI components should display the development mode warning.
   *
   * The warning is shown only when the current environment asks for it and the instance is not a
   * production instance.
   */
  public val shouldShowDevelopmentModeWarning: Boolean
    get() {
      val displayConfig = environment?.displayConfig ?: return false
      return displayConfig.showDevModeWarning &&
        displayConfig.instanceEnvironmentType != InstanceEnvironmentType.PRODUCTION
    }

  /**
   * A list of enabled first factor attributes, sorted by priority.
   *
   * These attributes represent the primary identification methods available for users during
   * sign-in or sign-up. Examples include email address, phone number, or username. The order in
   * this list reflects the preferred order for presenting these options in the UI.
   *
   * @return A list of strings, each representing an enabled first factor attribute. Returns an
   *   empty list if the SDK is not initialized or if no first factor attributes are enabled.
   */
  public val enabledFirstFactorAttributes: List<String>
    get() = environment?.enabledFirstFactorAttributes().orEmpty()

  public val isUserNameEnabled: Boolean
    get() = environment?.usernameIsEnabled ?: false

  /**
   * Indicates whether the 'First Name' field is enabled for user profiles.
   *
   * This setting is configured in your Clerk Dashboard under User & Authentication settings.
   *
   * @return `true` if the 'First Name' attribute is enabled, `false` otherwise. Returns `false` if
   *   the SDK is not yet initialized.
   */
  public val isFirstNameEnabled: Boolean
    get() = environment?.firstNameIsEnabled ?: false

  /**
   * Indicates whether the last name field is enabled for user profiles.
   *
   * This setting is configured in your Clerk Dashboard under user attributes. If enabled, the SDK
   * may prompt for or display the last name in user profiles and authentication flows.
   *
   * @return `true` if the last name attribute is enabled, `false` otherwise. Returns `false` if the
   *   SDK is not yet initialized.
   */
  public val isLastNameEnabled: Boolean
    get() = environment?.lastNameIsEnabled ?: false

  public val passwordIsEnabled: Boolean
    get() = environment?.passwordIsEnabled ?: false

  public val mfaIsEnabled: Boolean
    get() = environment?.mfaIsEnabled ?: false

  public val passkeyIsEnabled: Boolean
    get() = environment?.passkeyIsEnabled ?: false

  public val passkeyFirstFactorIsEnabled: Boolean
    get() = environment?.passkeyFirstFactorIsEnabled ?: false

  public val passkeyAutofillIsEnabled: Boolean
    get() = environment?.userSettings?.passkeySettings?.allowAutofill ?: false

  /**
   * Indicates whether biometric sign-in is enabled for this instance.
   *
   * Requires both the Clerk Native API and the biometric sign-in feature to be enabled for your
   * Clerk instance.
   *
   * @return `true` if biometric sign-in is enabled, `false` otherwise. Returns `false` if the SDK
   *   is not yet initialized.
   */
  public val biometricSignInIsEnabled: Boolean
    get() = environment?.biometricSignInIsEnabled ?: false

  /**
   * Indicates whether the biometric credential enrollment prompt should be offered after sign-in.
   *
   * @return `true` if the prompt is enabled, `false` otherwise. Returns `false` if the SDK is not
   *   yet initialized.
   */
  public val biometricCredentialPromptAfterSignInIsEnabled: Boolean
    get() = environment?.biometricCredentialPromptAfterSignInIsEnabled ?: false

  /**
   * Indicates whether the biometric credential enrollment prompt should be offered after sign-up.
   *
   * @return `true` if the prompt is enabled, `false` otherwise. Returns `false` if the SDK is not
   *   yet initialized.
   */
  public val biometricCredentialPromptAfterSignUpIsEnabled: Boolean
    get() = environment?.biometricCredentialPromptAfterSignUpIsEnabled ?: false

  public val isEmailEnabled: Boolean
    get() = environment?.emailIsEnabled ?: false

  public val isPhoneNumberEnabled: Boolean
    get() = environment?.phoneNumberIsEnabled ?: false

  public val isEmailImmutable: Boolean
    get() = environment?.emailIsImmutable ?: false

  public val isPhoneNumberImmutable: Boolean
    get() = environment?.phoneNumberIsImmutable ?: false

  public val isUsernameImmutable: Boolean
    get() = environment?.usernameIsImmutable ?: false

  public val deleteSelfIsEnabled: Boolean
    get() = environment?.userSettings?.actions?.deleteSelf ?: false

  public val organizationCreationDefaultsIsEnabled: Boolean
    get() = environment?.organizationSettings?.organizationCreationDefaults?.enabled ?: false

  public val organizationIsEnabled: Boolean
    get() = environment?.organizationSettings?.enabled ?: false

  public val organizationDomainsIsEnabled: Boolean
    get() = environment?.organizationSettings?.domains?.enabled ?: false

  public val organizationDomainEnrollmentModes: List<String>
    get() = environment?.organizationSettings?.domains?.enrollmentModes ?: emptyList()

  public val organizationAdminDeleteIsEnabled: Boolean
    get() = environment?.organizationSettings?.actions?.adminDelete ?: false

  public val organizationSelectionIsForced: Boolean
    get() = environment?.organizationSettings?.forceOrganizationSelection ?: false

  public val organizationSlugIsEnabled: Boolean
    get() = environment?.organizationSettings?.slug?.disabled?.not() ?: true

  public val organizationDefaultRoleKey: String?
    get() = environment?.organizationSettings?.domains?.defaultRole

  /**
   * Billing flags from `/v1/environment`.
   *
   * Defaults to disabled billing when the SDK has not fetched environment yet, or when the payload
   * omits `commerce_settings`.
   */
  public val commerceSettings: CommerceSettings
    get() = environment?.commerceSettings ?: CommerceSettings()

  /** Reads Plans, Subscriptions, statements, payment attempts, and credits. */
  public val billing: Billing
    get() = Billing

  /**
   * Reactive image URL for the application logo used in authentication UI components.
   *
   * Emits `null` until the SDK environment is initialized or when no logo URL is configured.
   */
  public val organizationLogoUrlFlow: StateFlow<String?> = stateStore.organizationLogoUrlFlow

  /**
   * The image URL for the application logo used in authentication UI components.
   *
   * This logo appears in sign-in screens, sign-up flows, and other authentication interfaces. The
   * URL is configured in your Clerk Dashboard under branding settings. Returns `null` if the SDK is
   * not yet initialized or no logo URL is configured.
   */
  public val organizationLogoUrl: String?
    get() = environment?.displayConfig?.logoImageUrl

  /**
   * Indicates whether Google One Tap sign-in is enabled for the application.
   *
   * Google One Tap provides a streamlined sign-in experience for users with existing Google
   * accounts. This property returns `true` if Google One Tap is configured with a client ID in the
   * Clerk Dashboard, and `false` otherwise.
   *
   * @return `true` if Google One Tap is enabled, `false` otherwise. Returns `false` if the SDK is
   *   not yet initialized.
   */
  public val isGoogleOneTapEnabled: Boolean
    get() = environment?.displayConfig?.googleOneTapClientId != null

  /**
   * Indicates whether Clerk branding is enabled for the application.
   *
   * When enabled, the "Secured by Clerk" badge is displayed in authentication UI components. This
   * setting is configured in your Clerk Dashboard under branding settings.
   *
   * @return `true` if branding is enabled, `false` otherwise. Returns `true` if the SDK is not yet
   *   initialized.
   */
  public val isBranded: Boolean
    get() = environment?.displayConfig?.branded ?: true

  /**
   * The URL of the Terms of Service page for the application.
   *
   * This URL is configured in your Clerk Dashboard under legal settings and is used to display a
   * link to the terms of service during sign-up flows when legal consent is required.
   *
   * @return The terms URL if configured, `null` otherwise. Returns `null` if the SDK is not yet
   *   initialized.
   */
  public val termsUrl: String?
    get() = environment?.displayConfig?.termsUrl

  /**
   * The URL of the Privacy Policy page for the application.
   *
   * This URL is configured in your Clerk Dashboard under legal settings and is used to display a
   * link to the privacy policy during sign-up flows when legal consent is required.
   *
   * @return The privacy policy URL if configured, `null` otherwise. Returns `null` if the SDK is
   *   not yet initialized.
   */
  public val privacyPolicyUrl: String?
    get() = environment?.displayConfig?.privacyPolicyUrl

  /**
   * Indicates whether MFA (Multi-Factor Authentication) via phone code is enabled.
   *
   * This setting is configured in your Clerk Dashboard. If enabled, users can add a phone number as
   * a second authentication factor.
   *
   * @return `true` if MFA with phone code is enabled, `false` otherwise. Returns `false` if the SDK
   *   is not yet initialized.
   */
  public val mfaPhoneCodeIsEnabled: Boolean
    get() = environment?.mfaPhoneCodeIsEnabled ?: false

  /**
   * Indicates whether MFA (Multi-Factor Authentication) via backup codes is enabled.
   *
   * This setting is configured in your Clerk Dashboard. If enabled, users can generate and use
   * single-use backup codes as a second authentication factor.
   *
   * @return `true` if MFA with backup codes is enabled, `false` otherwise. Returns `false` if the
   *   SDK is not yet initialized.
   */
  public val mfaBackupCodeIsEnabled: Boolean
    get() = environment?.mfaBackupCodeIsEnabled ?: false

  public val mfaAuthenticatorAppIsEnabled: Boolean
    get() = environment?.mfaAuthenticatorAppIsEnabled ?: false

  /**
   * Indicates whether this Clerk instance allows multiple sessions on the same client.
   *
   * When enabled, a client can hold sessions for multiple accounts and switch the active session by
   * updating [Client.lastActiveSessionId].
   */
  public val multiSessionModeIsEnabled: Boolean
    get() = environment?.authConfig?.singleSessionMode?.not() ?: false

  // endregion

  // region Session Management

  /**
   * Reactive state for all sessions available on the current client.
   *
   * In multi-session mode this may contain sessions for multiple user accounts. The current session
   * is still determined by [Client.lastActiveSessionId] and exposed through [sessionFlow].
   */
  public val sessionsFlow: StateFlow<List<Session>> = stateStore.sessionsFlow

  /**
   * Reactive state for the current user session.
   *
   * Observe this StateFlow to react to session changes such as sign-in, sign-out, or session
   * refresh. Emits `null` when no session exists. Note that the session may have any status
   * (active, pending, etc.) - use [Session.status] to check the current state.
   */
  public val sessionFlow: StateFlow<Session?> = stateStore.sessionFlow

  /**
   * The current user session, regardless of status.
   *
   * Returns the session matching [Client.lastActiveSessionId] from all sessions, including pending
   * sessions. This allows users with pending sessions to see their profile while completing
   * required tasks. Returns `null` when no session exists or if the SDK is not initialized.
   *
   * Note: Sessions with status [Session.SessionStatus.PENDING] cannot issue session tokens. Calling
   * [Session.fetchToken] on a pending session logs a warning and returns a [ClerkResult.Failure]
   * whose error code is `session_pending`.
   *
   * @see activeSession for a session only when status is ACTIVE.
   */
  public val session: Session?
    get() = sessionFlow.value

  /**
   * The current session only if its status is ACTIVE.
   *
   * Returns `null` if no session exists, the SDK is not initialized, or if the session status is
   * not ACTIVE (e.g., PENDING).
   *
   * @see session for the session regardless of status.
   */
  public val activeSession: Session?
    get() = sessionFlow.value?.takeIf { it.status == Session.SessionStatus.ACTIVE }

  /**
   * Returns whether the signed-in user passes the given authorization checks against the
   * [activeSession]. Returns `false` when no user is signed in or when the current session is not
   * ACTIVE (e.g., PENDING while session tasks are outstanding). See [Session.checkAuthorization].
   */
  public fun has(
    role: String? = null,
    permission: String? = null,
    feature: String? = null,
    plan: String? = null,
    reverification: ReverificationConfig? = null,
  ): Boolean {
    return activeSession?.checkAuthorization(
      role = role,
      permission = permission,
      feature = feature,
      plan = plan,
      reverification = reverification,
    ) ?: false
  }

  /**
   * The active locale for the current session.
   *
   * This is used to determine the language of the UI components and the emails sent to the user.
   * The value is a IETF BCP 47 language tag, e.g., "en-US".
   */
  public val locale: StateFlow<String?> = LocaleProvider.locale

  /**
   * Indicates whether a user is currently signed in.
   *
   * @return `true` if there is a current session of any status, including a
   *   [Session.SessionStatus.PENDING] session that cannot issue tokens until its tasks are
   *   complete, `false` otherwise. Use [activeSession] for a session that can issue tokens.
   */
  public val isSignedIn: Boolean
    get() = sessionFlow.value != null

  // endregion

  // region User Management

  /**
   * Reactive state for the currently authenticated user.
   *
   * Observe this StateFlow to react to user changes such as sign-in, sign-out, or profile updates.
   * Emits `null` when no user is signed in.
   */
  public val userFlow: StateFlow<User?> = stateStore.userFlow

  /**
   * The current user, regardless of session status.
   *
   * Returns the user from the current session even if the session status is PENDING. Returns `null`
   * if no session exists or if the SDK is not initialized.
   *
   * @see activeUser for the user only when session status is ACTIVE.
   */
  public val user: User?
    get() = userFlow.value

  /**
   * The current user only if the session status is ACTIVE.
   *
   * Returns `null` if no session exists, the SDK is not initialized, or if the session status is
   * not ACTIVE (e.g., PENDING).
   *
   * @see user for the user regardless of session status.
   */
  public val activeUser: User?
    get() = activeSession?.user

  private var authFlowRegistrationId: UUID? = null

  private val _isAuthFlowPending = MutableStateFlow(false)

  private val _isAuthFlowCompleteFlow = MutableStateFlow(false)

  /**
   * Reactive state indicating whether authentication and Clerk-owned post-authentication steps are
   * complete.
   *
   * Use this flow when choosing between a root `AuthView` and authenticated content. It emits
   * `true` when there is a current user, the current session is active, and a non-dismissible auth
   * view is no longer completing session tasks or biometric-credential enrollment.
   */
  public val isAuthFlowCompleteFlow: StateFlow<Boolean> = _isAuthFlowCompleteFlow.asStateFlow()

  /**
   * Whether authentication and Clerk-owned post-authentication steps are currently complete.
   *
   * For reactive UI, observe [isAuthFlowCompleteFlow].
   */
  public val isAuthFlowComplete: Boolean
    get() = isAuthFlowCompleteFlow.value

  internal var pendingAuthFlowCompletion: AuthEvent? = null
    private set

  /**
   * The current user's membership in the active organization.
   *
   * Returns the membership whose organization matches [Session.lastActiveOrganizationId] on the
   * active session. Returns `null` when there is no active session, no active organization
   * selection, or the user has no matching hydrated organization membership.
   */
  public val organizationMembership: OrganizationMembership?
    get() {
      val activeSession = activeSession ?: return null
      val activeOrganizationId = activeSession.lastActiveOrganizationId ?: return null
      return activeSession.user?.organizationMemberships?.firstOrNull {
        it.organization.id == activeOrganizationId
      }
    }

  /**
   * The active organization for the current session.
   *
   * Returns `null` when there is no current session, no active organization selection, or the
   * current user does not have a matching hydrated organization membership.
   */
  public val organization: Organization?
    get() = organizationMembership?.organization

  // endregion

  // region Authentication Features & Settings

  /**
   * Map of available social authentication providers configured for this application.
   *
   * Each entry contains the provider's strategy identifier (e.g., "oauth_google", "oauth_facebook")
   * and its configuration details. Use these strategy identifiers when initiating OAuth sign-in
   * flows.
   *
   * @return Map where keys are strategy identifiers (e.g., `oauth_google`) and values contain
   *   provider configuration. Returns an empty map if the SDK is not initialized or no social
   *   providers are configured.
   * @see [com.clerk.api.auth.Auth.signInWithOAuth] for usage with OAuth authentication.
   */
  public val socialProviders: Map<String, UserSettings.SocialConfig>
    get() = environment?.userSettings?.social ?: emptyMap()

  // endregion

  // region Theme settings
  /**
   * Clerk theme configuration for customizing the appearance of authentication UI components.
   *
   * Set this property during SDK initialization or at any time to apply a custom theme. See
   * [ClerkTheme] for details on available customizations. If `null`, default theming will be
   * applied.
   */
  public var customTheme: ClerkTheme? = null

  // endregion

  // region Auth Namespace

  /**
   * The Auth namespace providing all authentication entry points.
   *
   * Use this property to access sign-in, sign-up, and session management methods with a DSL-style
   * API.
   *
   * ### Example usage:
   * ```kotlin
   * // Sign in with email
   * Clerk.auth.signIn { email = "user@email.com" }
   *
   * // Sign in with password
   * Clerk.auth.signInWithPassword {
   *     identifier = "user@email.com"
   *     password = "secretpassword"
   * }
   *
   * // Sign out
   * Clerk.auth.signOut()
   * ```
   *
   * @see Auth for all available authentication methods.
   */
  public val auth: Auth = Auth()

  /**
   * The main entry point for biometric credential operations.
   *
   * ### Example usage:
   * ```kotlin
   * // Enroll this device for biometric sign-in
   * Clerk.biometricCredentials.enroll()
   *
   * // Sign in with the enrolled credential
   * Clerk.biometricCredentials.signIn()
   * ```
   *
   * @see BiometricCredentials for all available biometric-credential methods.
   */
  public val biometricCredentials: BiometricCredentials = BiometricCredentials

  /**
   * The main entry point for Google Play Restore Credentials operations.
   *
   * Use this to create a restore key for the signed-in user, redeem a restored key on a new device,
   * or explicitly clear the restore key.
   */
  public val restoreCredentials: RestoreCredentials = RestoreCredentials

  // endregion

  // region Public Methods

  /**
   * Initializes the Clerk SDK with the provided configuration.
   *
   * This method must be called before using any other Clerk functionality. It configures the API
   * client, initializes local storage, and begins the authentication state setup. Observe
   * [isInitialized] to know when the SDK is ready.
   *
   * Only the first call configures the SDK. A later call while Clerk is configured keeps the first
   * publishable key and logs a warning. Use [switchConfiguration] to change the key.
   *
   * @param context The application context used for initialization and storage setup.
   * @param publishableKey The publishable key from your Clerk Dashboard that connects your app to
   *   Clerk. This key should be in the format `pk_test_...` or `pk_live_...`.
   * @throws IllegalArgumentException if the publishable key format is invalid.
   */
  public fun initialize(context: Context, publishableKey: String) {
    initialize(context, publishableKey, null)
  }

  /**
   * Initializes the Clerk SDK with the provided configuration.
   *
   * This method must be called before using any other Clerk functionality. It configures the API
   * client, initializes local storage, and begins the authentication state setup.
   *
   * Only the first call configures the SDK. A later call while Clerk is configured keeps the first
   * publishable key and [options], logs a warning, and applies only a non-null [theme]. Use
   * [switchConfiguration] to change the key or options.
   *
   * @param context The application context used for initialization and storage setup.
   * @param publishableKey The publishable key from your Clerk Dashboard that connects your app to
   *   Clerk. This key should be in the format `pk_test_...` or `pk_live_...`.
   * @param options Optional configuration for enabling extra functionality. See
   *   [ClerkConfigurationOptions] for details. Ignored once Clerk is configured.
   * @param theme Optional theme to customize the appearance of Clerk UI components. See
   *   [ClerkTheme] for details. Applied on every call that passes one.
   * @throws IllegalArgumentException if the publishable key format is invalid, or if
   *   [ClerkConfigurationOptions.proxyUrl] is not an https URL with a host and no credentials,
   *   query or fragment.
   */
  public fun initialize(
    context: Context,
    publishableKey: String,
    options: ClerkConfigurationOptions? = null,
    theme: ClerkTheme? = null,
  ) {
    if (configurationManager.isConfigured()) {
      context.findActivityOrNull()?.let { currentActivity = WeakReference(it) }
      theme?.let { customTheme = it }
      configurationManager.configure(
        context = context,
        publishableKey = publishableKey,
        options = options,
      )
      return
    }

    val appContext = context.applicationContext
    this.debugMode = options?.enableDebugMode == true
    this.proxyUrl = options?.proxyUrl
    this.applicationContext = WeakReference(appContext)
    val application = appContext as? Application
    if (application != null && trackedApplication !== application) {
      trackedApplication?.unregisterActivityLifecycleCallbacks(activityLifecycleCallbacks)
      application.registerActivityLifecycleCallbacks(activityLifecycleCallbacks)
      trackedApplication = application
    }
    // Seed currentActivity from the passed context if it (or a wrapper around
    // it) is an Activity. Without this, callers that initialize() after the
    // host Activity has already passed onResume — e.g. React Native bridges,
    // late-init flows behind a permission gate, or any framework that boots
    // Clerk after activity creation — would see currentActivity stay null
    // until the next OS-driven resume cycle, breaking the first Credential
    // Manager call (Google sign-in, passkeys). Callers without an Activity
    // context can use [attachActivity] instead.
    context.findActivityOrNull()?.let { currentActivity = WeakReference(it) }
    this.customTheme = theme
    this.telemetryEnabled = options?.telemetryEnabled ?: true
    configurationManager.configure(
      context = context,
      publishableKey = publishableKey,
      options = options,
    )
  }

  /**
   * Clears the active Clerk configuration and local runtime state.
   *
   * This is a local SDK reset: it cancels in-process refresh work, clears the configured API
   * client, drops the device token, clears session/user flows, and removes cached authentication
   * state. It does not revoke the server-side session. Call `Clerk.auth.signOut()` first if the
   * current session should also be ended on Clerk's servers.
   *
   * After reset completes, call [initialize] again to configure a new publishable key or proxy URL.
   */
  public fun reset() {
    RedirectCoordinator.cancelPending()
    configurationManager.reset()
    UpdateRequiredViewLauncher.stop()
    AppVersionSupport.reset()
    StorageHelper.deleteValue(StorageKey.DEVICE_TOKEN)
    StorageHelper.deleteValue(StorageKey.SHARED_SESSION_SYNC_SNAPSHOT)
    stateStore.reset()
    resetAuthFlowState()
    SessionTokenFetcher.shared.reset()
    LocaleProvider.cleanup()
    ClerkApi.reset()
    configuredPublishableKey = null
    initializedPublishableKey = null
    baseUrl = ""
    proxyUrl = null
    debugMode = false
    telemetryEnabled = true
    customTheme = null
    applicationId = null
    applicationContext = null
    currentActivity = null
    trackedApplication?.unregisterActivityLifecycleCallbacks(activityLifecycleCallbacks)
    trackedApplication = null
  }

  /**
   * Switches the active Clerk configuration in the current process.
   *
   * This performs a local [reset] and then calls [initialize] with the provided configuration. Like
   * [initialize], the client/environment refresh happens asynchronously; observe [isInitialized] to
   * know when the new configuration is ready.
   */
  public fun switchConfiguration(
    context: Context,
    publishableKey: String,
    options: ClerkConfigurationOptions? = null,
    theme: ClerkTheme? = null,
  ) {
    reset()
    initialize(context = context, publishableKey = publishableKey, options = options, theme = theme)
  }

  /**
   * Refreshes the current client and updates Clerk's reactive auth state.
   *
   * If another client update (for example a sign-in completing) landed while the request was in
   * flight, or the device token changed (for example after a sign-out or account switch), that
   * newer state is kept and the fetched client is discarded. On success the returned client is
   * always the one [client] holds when this function returns. If the fetched client is discarded
   * before Clerk holds any client, the result is a failure.
   */
  public suspend fun refreshClient(): ClerkResult<Client, ClerkErrorResponse> =
    when (val result = fetchAndApplyClient { ClerkApi.client.get(manualClientSyncRequest = it) }) {
      is ClerkResult.Success ->
        clientOrNull?.let { ClerkResult.success(it).withTags(result.tags) }
          ?: ClerkResult.unknownFailure(
            IllegalStateException("Client refresh was discarded before Clerk had a client")
          )
      is ClerkResult.Failure -> result
    }

  /**
   * Reloads Clerk authentication state persisted by a same-signed sibling app.
   *
   * Shared-session sync must be enabled through [ClerkConfigurationOptions.sharedSessionSync]. The
   * method returns `true` when the in-memory client, environment, or device-token generation
   * changed.
   */
  public suspend fun reloadFromSharedStorage(): Boolean =
    sharedSessionSyncCoordinator?.reloadFromSharedStorage() ?: false

  /**
   * Provides the current foreground [Activity] to Clerk explicitly.
   *
   * Useful for framework integrations — e.g. React Native bridges, plug-in SDKs, or any host that
   * calls [initialize] with a non-Activity [Context] after the host Activity has already passed
   * [Activity.onResume]. In that case the [Application.ActivityLifecycleCallbacks] registered by
   * [initialize] miss the initial resume, leaving Clerk's tracked activity null — which makes the
   * first Credential Manager call (Google sign-in, passkeys) fail with a `MissingActivity` error
   * until the user backgrounds and foregrounds the app.
   *
   * Calling this with the current Activity immediately after [initialize] eliminates that gap.
   * Subsequent activity changes are still observed via the registered lifecycle callbacks; this
   * method only seeds the initial value.
   *
   * @param activity The current foreground Activity. Held as a [WeakReference] so it can still be
   *   garbage-collected when destroyed.
   */
  public fun attachActivity(activity: Activity) {
    currentActivity = WeakReference(activity)
  }

  private fun Context.findActivityOrNull(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
      if (ctx is Activity) return ctx
      ctx = ctx.baseContext
    }
    return null
  }

  /**
   * Manually triggers a reinitialization attempt after a failed initialization.
   *
   * This method is useful when initialization has failed (e.g., due to network issues when the app
   * was cold-started by a push notification) and you want to retry after conditions have improved.
   *
   * The SDK automatically retries initialization with exponential backoff, capped at one minute
   * between attempts, and retries when connectivity returns. This method starts an immediate retry.
   *
   * Example usage:
   * ```kotlin
   * // In your ViewModel or Activity
   * if (Clerk.initializationError.value != null && !Clerk.isInitialized.value) {
   *     val started = Clerk.reinitialize()
   *     if (started) {
   *         // Wait for isInitialized to become true
   *     }
   * }
   * ```
   *
   * @return true if reinitialization was started, false if the SDK is not configured or is already
   *   initialized.
   */
  public fun reinitialize(): Boolean = configurationManager.reinitialize()

  /**
   * Updates the stored device token and refreshes the native Clerk state.
   *
   * This is the supported way to swap the native device token after [initialize] has already run.
   * The new token is persisted before forcing a fresh client/environment fetch, and that refresh
   * intentionally omits the current in-memory client id header so a stale anonymous client cannot
   * conflict with the newly supplied token.
   *
   * @param deviceToken The non-blank Clerk device token to persist and use for the refresh.
   * @return A [ClerkResult] indicating whether the token sync and refresh succeeded.
   */
  public suspend fun updateDeviceToken(deviceToken: String): ClerkResult<Unit, ClerkErrorResponse> =
    configurationManager.updateDeviceToken(deviceToken)

  /**
   * Clears the stored device token and refreshes the native Clerk state.
   *
   * This is the supported way to mirror another Clerk SDK runtime clearing its device token after
   * [initialize] has already run. The token is removed before forcing a fresh client/environment
   * fetch, and that refresh intentionally omits the current in-memory client id header so a stale
   * anonymous client cannot conflict with the cleared token state.
   *
   * @return A [ClerkResult] indicating whether the token clear and refresh succeeded.
   */
  public suspend fun clearDeviceToken(): ClerkResult<Unit, ClerkErrorResponse> =
    configurationManager.clearDeviceToken()

  /**
   * Returns the current device token from encrypted storage, or null if unavailable.
   *
   * This is used by the Expo bridge to sync the native client token with the JS SDK.
   */
  public fun getDeviceToken(): String? =
    com.clerk.api.storage.StorageHelper.loadValue(com.clerk.api.storage.StorageKey.DEVICE_TOKEN)

  /**
   * Stores [token] as the device token only if the stored token still equals [expected].
   *
   * Intended for framework integrations whose own runtime shares this client: pass the token the
   * integration's request was sent with as [expected] so a stale response cannot overwrite a newer
   * token. A null or blank [expected] means no token is stored, and a null [token] deletes the
   * stored token.
   *
   * A rotation of the same client's token is cheap: no network request and no client refresh. When
   * the token is cleared or now belongs to a different client, the in-memory client, session and
   * token caches are dropped and a client refresh is started in the background so native state
   * follows the new token.
   *
   * @param token The non-blank device token to store, or null to delete the stored token.
   * @param expected The device token the caller expects to be stored, or null for none.
   * @return true if the stored token matched [expected] and now equals [token]; false otherwise
   *   (including when Clerk is not initialized), in which case the stored token is left unchanged.
   * @throws IllegalArgumentException if [token] is blank.
   */
  @FrameworkIntegrationApi
  public fun setDeviceToken(token: String?, expected: String?): Boolean =
    configurationManager.setDeviceToken(deviceToken = token, expectedDeviceToken = expected)

  /**
   * Deletes this device's signing key from the Android Keystore, whatever state the key is in.
   *
   * If this runtime signs requests, the next request signs with a new key, so FAPI rejects a device
   * token bound to the old key and the user is signed out. A runtime that does not sign, because
   * shared session sync is on or the key was unavailable at [initialize], keeps not signing until
   * the next [initialize]. Intended for debug tools that test how the SDK recovers from a lost key.
   *
   * @return true if the stored key is gone; false if Clerk is not initialized or the Keystore
   *   refused the delete.
   */
  @FrameworkIntegrationApi
  public suspend fun deleteDeviceKey(): Boolean = configurationManager.deleteDeviceKey()

  /**
   * Returns a DPoP proof, signed with this device's key, for a Frontend API request that a
   * framework host sends from a runtime of its own, or null when the request goes unsigned. Each
   * call returns a new proof, so call it for every attempt of the request.
   *
   * The host gets proofs only when it configured Clerk with
   * [ClerkConfigurationOptions.withHostSignsRequests]. With that opt-in, it gets one when the
   * instance turns device binding on or when [authorization] is already bound to this device's key.
   * Without the opt-in, otherwise, and before [initialize], this returns null. It also returns null
   * when Clerk is configured with [ClerkConfigurationOptions.sharedSessionSync], which keeps the
   * client unbound even with the opt-in.
   *
   * @param method The method the request sends on the wire, not a `_method` override.
   * @param url The full request URL. The proof leaves out its query and fragment.
   * @param authorization The client token exactly as the request sends it in `Authorization`, or
   *   null when the request sends none.
   * @return The value for the request's `DPoP` header, or null to send the request without one.
   * @throws java.io.IOException when the client token is bound to this device's key but the key
   *   cannot sign yet. Fail the request instead of sending it unsigned.
   * @throws IllegalArgumentException when [url] is not an http or https URL.
   */
  @FrameworkIntegrationApi
  public suspend fun deviceBindingProof(
    method: String,
    url: String,
    authorization: String?,
  ): String? = configurationManager.deviceBindingProof(method, url, authorization)

  /**
   * Records the `Date` header of a Frontend API response that a framework host received, so the
   * proofs from [deviceBindingProof] are dated by the server's clock. A value that is not an HTTP
   * date is ignored.
   */
  @FrameworkIntegrationApi
  public fun recordServerDate(date: String) {
    configurationManager.hostSigning?.recordServerDate(date)
  }

  // endregion

  // region Internal Methods

  internal fun updateEnvironment(environment: Environment) {
    stateStore.applyEnvironment(environment)
  }

  private fun cachedStateConfiguration(): CachedStateConfiguration? {
    val cachedPublishableKey = initializedPublishableKey
    val cachedBaseUrl = runCatching { baseUrl }.getOrNull()
    return if (cachedPublishableKey != null && cachedBaseUrl != null) {
      CachedStateConfiguration(publishableKey = cachedPublishableKey, baseUrl = cachedBaseUrl)
    } else {
      null
    }
  }

  internal fun credentialActivity(): Activity? = currentActivity?.get()

  internal fun updateClient(client: Client, completedAuthFlow: AuthEvent? = null) {
    if (completedAuthFlow != null) {
      holdAuthFlowCompletion(completedAuthFlow)
    }
    stateStore.applyClient(client)
  }

  internal fun updateClientIfUnchangedSince(expectedUpdateCount: Long, client: Client): Boolean =
    stateStore.applyClientIfUnchangedSince(expectedUpdateCount, client)

  internal fun updateClientIfUnchangedSince(
    expectedUpdateCount: Long,
    fetched: ClerkResult.Success<Client>,
  ): Boolean =
    stateStore.applyClientIfUnchangedSince(
      expectedRevision = expectedUpdateCount,
      client = fetched.value,
      order = fetched.responseOrder(),
    )

  internal suspend fun <E : Any> fetchAndApplyClient(
    fetch: suspend (ManualClientSyncRequest) -> ClerkResult<Client, E>
  ): ClerkResult<Client, E> {
    val manualClientSyncRequest = ManualClientSyncRequest()
    val updateCountAtStart = clientUpdateCount
    val result = fetch(manualClientSyncRequest)
    if (result is ClerkResult.Success) {
      manualClientSyncRequest.runIfResponseCurrent {
        updateClientIfUnchangedSince(updateCountAtStart, result)
      }
    }
    return result
  }

  internal fun mutateClient(transformUnderWriteLock: (Client) -> Client?): Boolean =
    stateStore.mutateClient(transformUnderWriteLock)

  internal fun restoreCachedClient(client: Client, serverFetchAtMillis: Long): Boolean =
    stateStore.replaceClientIfUnset(client, serverFetchAtMillis)

  internal fun restoreCachedEnvironment(environment: Environment): Boolean =
    stateStore.applyEnvironmentIfUnset(environment)

  internal fun updateClient(
    client: Client,
    serverFetchAtMillis: Long,
    completedAuthFlow: AuthEvent? = null,
  ) {
    if (completedAuthFlow != null) {
      holdAuthFlowCompletion(completedAuthFlow)
    }
    stateStore.replaceClient(client, serverFetchAtMillis)
  }

  internal fun applyClientResponse(
    client: Client,
    order: ClientStateStore.ResponseOrder?,
    completedAuthFlow: AuthEvent? = null,
  ) {
    if (completedAuthFlow != null) {
      holdAuthFlowCompletion(completedAuthFlow)
    }
    stateStore.applyClientResponse(client, order)
  }

  private object StateStoreListener : ClientStateStore.Listener {
    override fun onSessionStateCommittedUnderWriteLock(previous: Session?, current: Session?) {
      updateIsAuthFlowComplete()

      if (previous != current) {
        auth.send(AuthEvent.SessionChanged(current))

        if (previous == null) {
          current?.user?.let { auth.send(AuthEvent.SignedIn(current, it)) }
        }

        if (previous != null && current == null) {
          auth.send(AuthEvent.SignedOut)
        }
      }
    }

    override fun onClientCommittedAfterWriteLock(commit: ClientStateStore.ClientCommit) {
      if (commit.restoredFromCache) return
      sharedSessionSyncCoordinator?.handleClientChange(
        client = commit.client,
        serverFetchAtMillis = commit.serverFetchAtMillis,
        revision = commit.revision,
      )
    }

    override fun onEnvironmentCommittedAfterWriteLock(
      previous: Environment?,
      current: Environment,
      restoredFromCache: Boolean,
    ) {
      AppVersionSupport.applyEnvironment(current)
      if (restoredFromCache) return
      sharedSessionSyncCoordinator?.handleEnvironmentChange(previous, current)
    }
  }

  internal fun configureSharedSessionSync(
    context: Context,
    publishableKey: String,
    config: SharedSessionSyncConfig?,
  ) {
    stopSharedSessionSync()
    if (config == null) {
      SharedSessionSyncProvider.setEnabled(context, false)
      return
    }

    sharedSessionSyncCoordinator =
      SharedSessionSyncCoordinator(context = context, publishableKey = publishableKey).also {
        coordinator ->
        coordinator.start()
      }
  }

  internal fun stopSharedSessionSync() {
    sharedSessionSyncCoordinator?.close()
    sharedSessionSyncCoordinator = null
  }

  internal fun fenceClientResponsesAfterSharedDeviceTokenChange() {
    configurationManager.fenceClientResponsesAfterSharedDeviceTokenChange()
  }

  internal fun dropDeviceToken(deviceToken: String) {
    configurationManager.setDeviceToken(deviceToken = null, expectedDeviceToken = deviceToken)
  }

  internal fun isClientResponseCurrent(
    requestDeviceToken: String?,
    responseDeviceToken: String?,
  ): Boolean {
    val currentDeviceToken = StorageHelper.loadValue(StorageKey.DEVICE_TOKEN)
    return currentDeviceToken == (responseDeviceToken ?: requestDeviceToken)
  }

  /**
   * Internal method to update session and user state flows.
   *
   * Should be called whenever the client state changes that might affect the current session or
   * user. This method finds the session matching [Client.lastActiveSessionId] regardless of status,
   * allowing users with pending sessions to maintain a "signed in" experience.
   */
  internal fun updateSessionAndUserState() {
    stateStore.recomputeSessionState()
  }

  internal fun clearSessionAndUserState() {
    stateStore.clearSessionState()
  }

  /**
   * Drops a session the server no longer issues tokens for from the local client, and keeps it out
   * of every client committed afterwards, so neither a local mutation, a cold start from the cache,
   * nor a client response the server produced before the revocation can publish it again.
   */
  internal fun removeInvalidatedSession(sessionId: String) {
    if (!stateStore.removeInvalidatedSession(sessionId)) {
      clearSessionAndUserState()
    }
  }

  @Synchronized
  @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
  public fun registerAuthFlow(): AuthFlowRegistration? {
    if (hasActiveUserSession()) return null

    val registrationId = UUID.randomUUID()
    authFlowRegistrationId = registrationId
    setAuthFlowPending(session?.status == Session.SessionStatus.PENDING)
    return AuthFlowRegistration { unregisterAuthFlow(registrationId) }
  }

  @Synchronized
  @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
  public fun markAuthFlowPending() {
    if (authFlowRegistrationId == null) return
    setAuthFlowPending(true)
  }

  @Synchronized
  @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
  public fun markAuthFlowComplete() {
    if (authFlowRegistrationId == null) return
    pendingAuthFlowCompletion = null
    setAuthFlowPending(false)
  }

  @Synchronized
  private fun holdAuthFlowCompletion(completion: AuthEvent) {
    if (authFlowRegistrationId == null) return
    if (completion !is AuthEvent.SignInCompleted && completion !is AuthEvent.SignUpCompleted) return

    pendingAuthFlowCompletion = completion
    setAuthFlowPending(true)
  }

  @Synchronized
  private fun unregisterAuthFlow(registrationId: UUID) {
    if (authFlowRegistrationId != registrationId) return
    authFlowRegistrationId = null
    pendingAuthFlowCompletion = null
    setAuthFlowPending(false)
  }

  @Synchronized
  private fun resetAuthFlowState() {
    authFlowRegistrationId = null
    pendingAuthFlowCompletion = null
    setAuthFlowPending(false)
  }

  private fun setAuthFlowPending(isPending: Boolean) {
    _isAuthFlowPending.value = isPending
    updateIsAuthFlowComplete()
  }

  private fun updateIsAuthFlowComplete() {
    _isAuthFlowCompleteFlow.value = hasActiveUserSession() && !_isAuthFlowPending.value
  }

  private fun hasActiveUserSession(): Boolean {
    return user != null && session?.status == Session.SessionStatus.ACTIVE
  }

  // endregion
}

internal const val HOST_SDK_HEADER = "x-clerk-host-sdk"

/**
 * Data class for enabling extra functionality on the Clerk SDK.
 *
 * @property enableDebugMode If `true`, enables verbose logging for SDK operations and API calls.
 *   Defaults to `false`.
 * @property proxyUrl Optional proxy URL for network requests Your Clerk app's proxy URL. Required
 *   for applications that run behind a reverse proxy. Must be a full https URL (for example,
 *   https://proxy.example.com/__clerk) with no credentials, query or fragment.
 * @property telemetryEnabled Whether to enable telemetry for this SDK instance.
 * @property sharedSessionSync Optional configuration for synchronizing Clerk state between
 *   same-signed sibling apps that use the same publishable key.
 */
public data class ClerkConfigurationOptions(
  val enableDebugMode: Boolean = false,
  val proxyUrl: String? = null,
  val telemetryEnabled: Boolean = true,
  val sharedSessionSync: SharedSessionSyncConfig? = null,
) {
  private var _customHeaders: Map<String, String> = emptyMap()

  /** Additional headers to append to outgoing Clerk API requests. */
  val customHeaders: Map<String, String>
    get() = _customHeaders

  private var _autoRefreshOnForeground: Boolean = true

  private var _updateRequiredViewEnabled: Boolean = true

  /**
   * Whether the UI library shows its update-required screen over your app automatically when the
   * app's `versionCode` is older than the minimum set in the Clerk Dashboard. Defaults to `true`.
   */
  val updateRequiredViewEnabled: Boolean
    get() = _updateRequiredViewEnabled

  /**
   * Whether the client and environment are refreshed from the server every time the app returns to
   * the foreground. Defaults to `true`.
   */
  val autoRefreshOnForeground: Boolean
    get() = _autoRefreshOnForeground

  internal val isFrameworkHost: Boolean
    get() = _customHeaders.keys.any { it.equals(HOST_SDK_HEADER, ignoreCase = true) }

  private var _hostSignsRequests: Boolean = false

  /**
   * Whether a framework host's own runtime signs its Frontend API requests with
   * [Clerk.deviceBindingProof]. Set it with [withHostSignsRequests]. Defaults to `false`.
   *
   * [copy] does not keep it, so call [withHostSignsRequests] after any [copy]. Without it, a host
   * that sends an `x-clerk-host-sdk` header keeps the client unbound and gets no proofs.
   */
  val hostSignsRequests: Boolean
    get() = _hostSignsRequests

  /**
   * Returns a copy of these options with additional outgoing request headers configured.
   *
   * A host SDK that names itself in an `x-clerk-host-sdk` header shares the client token with a
   * runtime of its own, so this SDK does not bind that client to the device key unless the host
   * also calls [withHostSignsRequests].
   */
  public fun withCustomHeaders(customHeaders: Map<String, String>): ClerkConfigurationOptions =
    copyWithNonConstructorState().also { it._customHeaders = customHeaders.toMap() }

  /**
   * Returns a copy of these options that skips the client and environment refresh on app
   * foreground. Intended for host SDKs (for example, the Expo SDK) that own client state and
   * perform their own refreshes; the initial refresh during [Clerk.initialize] and periodic session
   * token refresh are unaffected. While [Clerk.appVersionSupportStatus] is unsupported, the
   * foreground refresh still runs, so lowering the minimum in the Clerk Dashboard lifts the block.
   */
  @FrameworkIntegrationApi
  public fun withForegroundRefreshDisabled(): ClerkConfigurationOptions =
    copyWithNonConstructorState().also { it._autoRefreshOnForeground = false }

  /**
   * Returns a copy of these options that stops the UI library from showing its update-required
   * screen automatically. Collect [Clerk.appVersionSupportStatus] to show your own update UI
   * instead.
   */
  public fun withUpdateRequiredViewDisabled(): ClerkConfigurationOptions =
    copyWithNonConstructorState().also { it._updateRequiredViewEnabled = false }

  /**
   * Returns a copy of these options for a framework host whose own runtime signs every Frontend API
   * request it sends with [Clerk.deviceBindingProof]. The client is then bound to this device's
   * key, and this SDK signs its own requests too. Without it, a host that names itself in an
   * `x-clerk-host-sdk` header keeps the client unbound. [sharedSessionSync] keeps the client
   * unbound too, and it wins over this opt-in. [copy] drops the opt-in, so call this after any
   * [copy].
   */
  @FrameworkIntegrationApi
  public fun withHostSignsRequests(): ClerkConfigurationOptions =
    copyWithNonConstructorState().also { it._hostSignsRequests = true }

  private fun copyWithNonConstructorState(): ClerkConfigurationOptions =
    copy().also {
      it._customHeaders = _customHeaders
      it._hostSignsRequests = _hostSignsRequests
      it._autoRefreshOnForeground = _autoRefreshOnForeground
      it._updateRequiredViewEnabled = _updateRequiredViewEnabled
    }
}

/**
 * Extension function to convert a map of social provider configurations into a list of
 * [OAuthProvider] objects.
 *
 * This is useful for easily iterating over available OAuth providers for UI display or other logic.
 *
 * @return A list of [OAuthProvider] values corresponding to the enabled social providers.
 * @receiver A map where keys are strategy identifiers (e.g., `oauth_google`) and values are
 *   [UserSettings.SocialConfig].
 */
public fun Map<String, UserSettings.SocialConfig>.toOAuthProvidersList(): List<OAuthProvider> =
  this.values
    .filter { it.enabled && it.authenticatable }
    .map { OAuthProvider.fromStrategy(it.strategy) }

public fun SignIn.identifyingFirstFactor(strategy: String): Factor? =
  identifyingFirstFactor(Strategy.from(strategy))

/** Returns the supported first factor for [strategy] that matches this sign-in's identifier. */
public fun SignIn.identifyingFirstFactor(strategy: Strategy): Factor? =
  supportedFirstFactors?.firstOrNull {
    it.strategyType == strategy && it.safeIdentifier == identifier
  }

public val SignIn.resetPasswordFactor: Factor?
  get() =
    identifyingFirstFactor(Strategy.ResetPasswordEmailCode)
      ?: identifyingFirstFactor(Strategy.ResetPasswordPhoneCode)
      ?: supportedFirstFactors?.firstOrNull { it.isResetFactor() }
