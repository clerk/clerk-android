@file:Suppress("TooManyFunctions")

package com.clerk.ui.auth

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import com.clerk.api.Clerk
import com.clerk.api.auth.types.Strategy
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.organizations.OrganizationCreationDefaults
import com.clerk.api.session.pendingTaskKey
import com.clerk.api.ui.ClerkTheme
import com.clerk.telemetry.TelemetryEvents
import com.clerk.telemetry.telemetryPayload
import com.clerk.ui.auth.biometriccredential.BiometricCredentialEnrollmentView
import com.clerk.ui.clerkTestTagsAsResourceIds
import com.clerk.ui.core.composition.AuthStateProvider
import com.clerk.ui.core.composition.ClerkLogoProvider
import com.clerk.ui.core.composition.LocalAuthState
import com.clerk.ui.core.composition.LocalTelemetryCollector
import com.clerk.ui.core.footer.DevelopmentModeWarningBackground
import com.clerk.ui.core.footer.DevelopmentModeWarningBox
import com.clerk.ui.navigation.ClerkViewModelStoreScope
import com.clerk.ui.navigation.clerkNavigationForwardTransition
import com.clerk.ui.navigation.clerkNavigationPopTransition
import com.clerk.ui.navigation.rememberClerkNavEntryDecorators
import com.clerk.ui.sessiontask.mfa.SessionTaskMfaView
import com.clerk.ui.sessiontask.organization.SessionTaskChooseOrganizationView
import com.clerk.ui.sessiontask.organization.SessionTaskCreateOrganizationView
import com.clerk.ui.signin.SignInFactorOneView
import com.clerk.ui.signin.SignInFactorTwoView
import com.clerk.ui.signin.alternativemethods.SignInFactorAlternativeMethodsView
import com.clerk.ui.signin.clienttrust.SignInClientTrustView
import com.clerk.ui.signin.help.SignInGetHelpView
import com.clerk.ui.signin.password.forgot.SignInFactorOneForgotPasswordView
import com.clerk.ui.signin.password.reset.SessionTaskResetPasswordView
import com.clerk.ui.signin.password.reset.SignInSetNewPasswordView
import com.clerk.ui.signup.code.SignUpCodeField
import com.clerk.ui.signup.code.SignUpCodeView
import com.clerk.ui.signup.collectfield.CollectField
import com.clerk.ui.signup.collectfield.SignUpCollectFieldView
import com.clerk.ui.signup.completeprofile.SignUpCompleteProfileView
import com.clerk.ui.signup.emaillink.SignUpEmailLinkView
import com.clerk.ui.theme.ClerkThemeOverrideProvider
import java.util.UUID
import kotlinx.serialization.Serializable

private val authViewProcessIdentifier = UUID.randomUUID().toString()

/**
 * Prebuilt Clerk authentication flow.
 *
 * When using this as a non-dismissible root authentication view, observe
 * [Clerk.isAuthFlowCompleteFlow] to choose between this view and authenticated content. A session
 * can become active while post-auth steps — session tasks or the biometric credential enrollment
 * prompt — still need to be shown.
 *
 * When your own navigation takes this view off screen and saves its state, as Navigation Compose,
 * Navigation 3 and Fragment back stacks do, the view comes back on the screen it was showing. Its
 * in-progress input comes back too when the destination has its own `ViewModelStoreOwner`: a
 * Navigation Compose destination, a Navigation 3 entry with
 * `rememberViewModelStoreNavEntryDecorator()`, or a Fragment. When the view's `ViewModelStoreOwner`
 * is the Activity, its ViewModels are cleared when it leaves composition, so it comes back with new
 * ViewModels and the input is lost.
 *
 * @param initialIdentifier Optional initial value for the identifier field. Phone-like values are
 *   routed to the phone number field automatically.
 * @param initialFirstName Optional initial value for the first name field during sign-up.
 * @param initialLastName Optional initial value for the last name field during sign-up.
 * @param lockPrefilledFields When `true`, prefilled identifier and sign-up name fields are
 *   read-only.
 * @param persistIdentifiers When `false`, stored auth-start identifiers are cleared and future
 *   edits are kept in memory only for the lifetime of the current view.
 * @param preferGoogleOneTap When `true`, Google social auth uses native Google One Tap if
 *   configured. When `false`, Google social auth always uses browser OAuth.
 * @param startSocialOAuthAsSignUp When `true`, browser OAuth social auth starts from a sign-up
 *   attempt and transfers back to sign-in if the selected account already exists.
 * @param enableRestoreCredentials When `true`, the view uses
 *   [Google Play Restore Credentials](https://developer.android.com/identity/sign-in/restore-credentials)
 *   to keep users signed in when they move the app to a new Android device. On the first launch
 *   after the app is installed or restored onto a device, the start screen silently tries the
 *   restore credential that device setup transferred and completes authentication with it; when
 *   there is none, the start screen works as usual. Later launches never try it again, so a user
 *   whose session ended (sign-out, revocation, or expiry) is not signed back in silently. After the
 *   user signs in or signs up, the view creates a restore credential for them in the background
 *   unless this device already holds theirs. A device holds one restore credential, which belongs
 *   to the user who most recently signed in, and creating it replaces the passkey this device
 *   created for the same user before. Restore credentials are passkeys named "Android restore key",
 *   so this needs passkeys enabled as a first factor for the instance. Signing out through Clerk
 *   deletes the device's restore credential.
 * @param preferredEmailStrategy The email strategy a sign-in starts on when the instance offers
 *   both an email link and an email code. Pass [Strategy.EmailCode] to start on the code, or
 *   [Strategy.EmailLink] to start on the link. It applies only when the sign-in would start on one
 *   of the two and the other is available for the same email address, so a passkey or password
 *   still comes first where it does today. Other strategies have no effect. When `null`, the
 *   starting factor is unchanged.
 * @param unsafeMetadata Custom metadata to attach to users created by the prebuilt sign-up flow.
 *   This metadata is not validated by Clerk and should not contain sensitive information.
 * @param isDismissible When `true`, the auth start screen shows a close affordance.
 * @param onDismiss Called when the user presses the close affordance. When omitted, the close
 *   affordance falls back to the system back dispatcher.
 * @param onAuthComplete Called when authentication completes.
 * @param mode Determines whether the flow starts as sign-in, sign-up, or sign-in-or-up.
 * @param logo Replaces the logo shown by authentication screens. When provided, it takes precedence
 *   over the dashboard-configured logo and the [ClerkTheme.design] logo sizing — the SDK applies no
 *   sizing or spacing, so you are responsible for its layout and accessibility. To only change the
 *   size of the dashboard-configured logo, set [com.clerk.api.ui.ClerkDesign.logoMaxHeight]
 *   instead.
 */
@Composable
public fun AuthView(
  modifier: Modifier = Modifier,
  clerkTheme: ClerkTheme? = null,
  logo: (@Composable () -> Unit)? = null,
  initialIdentifier: String? = null,
  initialFirstName: String? = null,
  initialLastName: String? = null,
  lockPrefilledFields: Boolean = false,
  persistIdentifiers: Boolean = true,
  preferGoogleOneTap: Boolean = true,
  startSocialOAuthAsSignUp: Boolean = false,
  enableRestoreCredentials: Boolean = false,
  preferredEmailStrategy: Strategy? = null,
  unsafeMetadata: Map<String, Any>? = null,
  isDismissible: Boolean = true,
  onDismiss: (() -> Unit)? = null,
  onAuthComplete: () -> Unit = {},
  mode: AuthMode = AuthMode.SignInOrUp,
) {
  ClerkViewModelStoreScope {
    ClerkThemeOverrideProvider(clerkTheme) {
      val fullScreenModifier = Modifier.fillMaxSize().clerkTestTagsAsResourceIds().then(modifier)
      val backStack = rememberNavBackStack(AuthDestination.AuthStart)
      val isAuthNavigationReady = rememberAuthNavigationReady(backStack)
      if (!isAuthNavigationReady) return@ClerkThemeOverrideProvider
      val completeAuthFlow =
        rememberAuthFlowCompletion(isDismissible, enableRestoreCredentials, onAuthComplete)
      val identifierConfig =
        remember(
          initialIdentifier,
          initialFirstName,
          initialLastName,
          lockPrefilledFields,
          persistIdentifiers,
          unsafeMetadata,
          preferredEmailStrategy,
        ) {
          AuthIdentifierConfig(
            initialIdentifier = initialIdentifier,
            initialFirstName = initialFirstName,
            initialLastName = initialLastName,
            lockPrefilledFields = lockPrefilledFields,
            persistIdentifiers = persistIdentifiers,
            unsafeMetadata = unsafeMetadata,
            preferredEmailStrategy = preferredEmailStrategy,
          )
        }
      AuthStateProvider(backStack = backStack, mode = mode, identifierConfig = identifierConfig) {
        ObservePendingSessionTaskRouting(backStack = backStack, isDismissible = isDismissible)
        TrackScreenLoaded(LocalAuthState.current.mode.name)
        ClerkLogoProvider(logo) {
          DevelopmentModeWarningBox(
            modifier = fullScreenModifier,
            background = DevelopmentModeWarningBackground.White,
          ) {
            AuthNavDisplay(
              modifier = Modifier.fillMaxSize(),
              backStack = backStack,
              options =
                AuthNavOptions(
                  preferGoogleOneTap = preferGoogleOneTap,
                  startSocialOAuthAsSignUp = startSocialOAuthAsSignUp,
                  enableRestoreCredentials = enableRestoreCredentials,
                  isDismissible = isDismissible,
                  onDismiss = onDismiss,
                  onAuthComplete = completeAuthFlow,
                ),
            )
          }
        }
      }
    }
  }
}

@Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
@Composable
public fun AuthView(
  modifier: Modifier = Modifier,
  clerkTheme: ClerkTheme? = null,
  logo: (@Composable () -> Unit)? = null,
  initialIdentifier: String? = null,
  initialFirstName: String? = null,
  initialLastName: String? = null,
  lockPrefilledFields: Boolean = false,
  persistIdentifiers: Boolean = true,
  preferGoogleOneTap: Boolean = true,
  startSocialOAuthAsSignUp: Boolean = false,
  enableRestoreCredentials: Boolean = false,
  unsafeMetadata: Map<String, Any>? = null,
  isDismissible: Boolean = true,
  onDismiss: (() -> Unit)? = null,
  onAuthComplete: () -> Unit = {},
  mode: AuthMode = AuthMode.SignInOrUp,
) {
  AuthView(
    modifier = modifier,
    clerkTheme = clerkTheme,
    logo = logo,
    initialIdentifier = initialIdentifier,
    initialFirstName = initialFirstName,
    initialLastName = initialLastName,
    lockPrefilledFields = lockPrefilledFields,
    persistIdentifiers = persistIdentifiers,
    preferGoogleOneTap = preferGoogleOneTap,
    startSocialOAuthAsSignUp = startSocialOAuthAsSignUp,
    enableRestoreCredentials = enableRestoreCredentials,
    preferredEmailStrategy = null,
    unsafeMetadata = unsafeMetadata,
    isDismissible = isDismissible,
    onDismiss = onDismiss,
    onAuthComplete = onAuthComplete,
    mode = mode,
  )
}

@Composable
private fun rememberAuthFlowCompletion(
  isDismissible: Boolean,
  enableRestoreCredentials: Boolean,
  onAuthComplete: () -> Unit,
): () -> Unit {
  val currentOnAuthComplete = rememberUpdatedState(onAuthComplete)
  DisposableEffect(isDismissible) {
    val registration = if (isDismissible) null else Clerk.registerAuthFlow()
    onDispose { registration?.close() }
  }
  return remember(isDismissible, enableRestoreCredentials) {
    {
      completeAuthFlow(
        isDismissible = isDismissible,
        enableRestoreCredentials = enableRestoreCredentials,
        onAuthComplete = currentOnAuthComplete.value,
      )
    }
  }
}

internal fun completeAuthFlow(
  isDismissible: Boolean,
  enableRestoreCredentials: Boolean,
  onAuthComplete: () -> Unit,
) {
  if (!isDismissible) {
    Clerk.markAuthFlowComplete()
  }
  if (enableRestoreCredentials) {
    RestoreCredentialCreation.createInBackground()
  }
  onAuthComplete()
}

@Composable
private fun rememberAuthNavigationReady(backStack: NavBackStack<NavKey>): Boolean {
  val savedProcessIdentifier = rememberSaveable { mutableStateOf(authViewProcessIdentifier) }
  val wasRestoredAfterProcessDeath = savedProcessIdentifier.value != authViewProcessIdentifier

  LaunchedEffect(wasRestoredAfterProcessDeath, backStack) {
    if (wasRestoredAfterProcessDeath) {
      discardRestoredAuthNavigation(backStack)
      savedProcessIdentifier.value = authViewProcessIdentifier
    }
  }
  return !wasRestoredAfterProcessDeath
}

internal fun discardRestoredAuthNavigation(backStack: NavBackStack<NavKey>) {
  while (backStack.size > 1) {
    backStack.removeLastOrNull()
  }
}

@Composable
private fun ObservePendingSessionTaskRouting(
  backStack: NavBackStack<NavKey>,
  isDismissible: Boolean,
) {
  val session = Clerk.sessionFlow.collectAsStateWithLifecycle().value
  val pendingTaskKey = session?.pendingTaskKey
  LaunchedEffect(session?.id, pendingTaskKey, backStack.lastOrNull()) {
    val top = backStack.lastOrNull()
    if (
      session == null &&
        (top.isSessionTaskDestination() || top == AuthDestination.BiometricCredentialEnrollment)
    ) {
      while (backStack.size > 1) {
        backStack.removeLastOrNull()
      }
      return@LaunchedEffect
    }
    val command = authNavigationCommand(AuthRoutingInput.PendingSessionTask(session, top))
    if (command is AuthNavigationCommand.Push) {
      backStack.add(command.destination)
      if (!isDismissible) {
        Clerk.markAuthFlowPending()
      }
    }
  }
}

private data class AuthNavOptions(
  val preferGoogleOneTap: Boolean,
  val startSocialOAuthAsSignUp: Boolean,
  val enableRestoreCredentials: Boolean,
  val isDismissible: Boolean,
  val onDismiss: (() -> Unit)?,
  val onAuthComplete: () -> Unit,
)

@Composable
private fun AuthNavDisplay(
  backStack: NavBackStack<NavKey>,
  options: AuthNavOptions,
  modifier: Modifier = Modifier,
) {
  val authState = LocalAuthState.current
  NavDisplay(
    modifier = modifier,
    backStack = backStack,
    entryDecorators = rememberClerkNavEntryDecorators(),
    transitionSpec = { clerkNavigationForwardTransition() },
    popTransitionSpec = { clerkNavigationPopTransition() },
    predictivePopTransitionSpec = { clerkNavigationPopTransition() },
    onBack = { authState.navigateBack() },
    entryProvider = authEntryProvider(backStack = backStack, options = options),
  )
}

@Suppress("LongMethod")
private fun authEntryProvider(backStack: NavBackStack<NavKey>, options: AuthNavOptions) =
  entryProvider {
    entry<AuthDestination.AuthStart> {
      AuthStartView(
        preferGoogleOneTap = options.preferGoogleOneTap,
        startSocialOAuthAsSignUp = options.startSocialOAuthAsSignUp,
        enableRestoreCredentials = options.enableRestoreCredentials,
        isDismissible = options.isDismissible,
        onDismiss = options.onDismiss,
        onAuthComplete = options.onAuthComplete,
      )
    }
    entry<AuthDestination.SignInFactorOne> {
      SignInFactorOneView(factor = it.factor, onAuthComplete = options.onAuthComplete)
    }
    entry<AuthDestination.SignInFactorOneUseAnotherMethod> {
      SignInFactorAlternativeMethodsView(
        currentFactor = it.currentFactor,
        onAuthComplete = options.onAuthComplete,
      )
    }
    entry<AuthDestination.SignInFactorTwo> {
      SignInFactorTwoView(factor = it.factor, onAuthComplete = options.onAuthComplete)
    }
    entry<AuthDestination.SessionTaskMfa> {
      val authState = LocalAuthState.current
      SessionTaskMfaView(
        onAuthComplete = {
          authState.handleSessionTaskCompletion(Clerk.session, options.onAuthComplete)
        }
      )
    }
    entry<AuthDestination.SessionTaskResetPassword> {
      SessionTaskResetPasswordView(onAuthComplete = options.onAuthComplete)
    }
    entry<AuthDestination.SessionTaskChooseOrganization> {
      val authState = LocalAuthState.current
      SessionTaskChooseOrganizationView(
        onAuthComplete = options.onAuthComplete,
        onCreateOrganization = { creationDefaults, replaceChooser ->
          if (
            replaceChooser &&
              backStack.lastOrNull() == AuthDestination.SessionTaskChooseOrganization
          ) {
            backStack.removeLastOrNull()
          }
          authState.navigateTo(
            AuthDestination.SessionTaskCreateOrganization(
              creationDefaults = creationDefaults,
              showBackButton = !replaceChooser,
            )
          )
        },
      )
    }
    entry<AuthDestination.SessionTaskCreateOrganization> {
      SessionTaskCreateOrganizationView(
        creationDefaults = it.creationDefaults,
        showBackButton = it.showBackButton,
        onAuthComplete = options.onAuthComplete,
      )
    }
    entry<AuthDestination.SignInFactorTwoUseAnotherMethod> {
      SignInFactorAlternativeMethodsView(
        currentFactor = it.currentFactor,
        isSecondFactor = true,
        onAuthComplete = options.onAuthComplete,
      )
    }
    entry<AuthDestination.SignInForgotPassword> {
      SignInFactorOneForgotPasswordView(
        onClickFactor = { navigateToForgotPasswordFactor(backStack, it) },
        onAuthComplete = options.onAuthComplete,
      )
    }
    entry<AuthDestination.SignInSetNewPassword> {
      SignInSetNewPasswordView(onAuthComplete = options.onAuthComplete)
    }
    entry<AuthDestination.SignInGetHelp> { SignInGetHelpView() }
    entry<AuthDestination.SignInClientTrust> {
      SignInClientTrustView(factor = it.factor, onAuthComplete = options.onAuthComplete)
    }
    entry<AuthDestination.SignUpCollectField> {
      SignUpCollectFieldView(field = it.field, onAuthComplete = options.onAuthComplete)
    }
    entry<AuthDestination.SignUpCode> {
      SignUpCodeView(field = it.field, onAuthComplete = options.onAuthComplete)
    }
    entry<AuthDestination.SignUpEmailLink> {
      SignUpEmailLinkView(emailAddress = it.emailAddress, onAuthComplete = options.onAuthComplete)
    }
    entry<AuthDestination.SignUpCompleteProfile> {
      SignUpCompleteProfileView(onAuthComplete = options.onAuthComplete)
    }
    entry<AuthDestination.BiometricCredentialEnrollment> {
      BiometricCredentialEnrollmentView(onAuthComplete = options.onAuthComplete)
    }
  }

internal fun navigateToForgotPasswordFactor(backStack: NavBackStack<NavKey>, factor: Factor) {
  backStack.add(AuthDestination.SignInFactorOne(factor = factor))
}

@Composable
private fun TrackScreenLoaded(mode: String) {
  val telemetryCollector = LocalTelemetryCollector.current
  LaunchedEffect(Unit) {
    telemetryCollector.record(
      TelemetryEvents.viewDidAppear(
        viewName = "AuthView",
        payload = telemetryPayload("mode" to mode),
      )
    )
  }
}

@PreviewLightDark
@Composable
private fun Preview() {
  AuthView()
}

internal object AuthDestination {

  @Serializable data object AuthStart : NavKey

  @Serializable data class SignInFactorOne(val factor: Factor) : NavKey

  @Serializable data class SignInFactorOneUseAnotherMethod(val currentFactor: Factor) : NavKey

  @Serializable data class SignInFactorTwo(val factor: Factor) : NavKey

  @Serializable data object SessionTaskMfa : NavKey

  @Serializable data object SessionTaskResetPassword : NavKey

  @Serializable data object SessionTaskChooseOrganization : NavKey

  @Serializable
  data class SessionTaskCreateOrganization(
    val creationDefaults: OrganizationCreationDefaults? = null,
    val showBackButton: Boolean = true,
  ) : NavKey

  @Serializable data class SignInFactorTwoUseAnotherMethod(val currentFactor: Factor) : NavKey

  @Serializable data object SignInForgotPassword : NavKey

  @Serializable data object SignInSetNewPassword : NavKey

  @Serializable data object SignInGetHelp : NavKey

  @Serializable data class SignInClientTrust(val factor: Factor) : NavKey

  @Serializable data class SignUpCollectField(val field: CollectField) : NavKey

  @Serializable data class SignUpCode(val field: SignUpCodeField) : NavKey

  @Serializable data class SignUpEmailLink(val emailAddress: String) : NavKey

  @Serializable data class SignUpCompleteProfile(val progress: Int) : NavKey

  @Serializable data object BiometricCredentialEnrollment : NavKey
}
