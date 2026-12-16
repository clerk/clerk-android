@file:Suppress("LongParameterList")

package com.clerk.ui.organizationprofile

import android.annotation.SuppressLint
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import com.clerk.api.Clerk
import com.clerk.api.organizations.Organization
import com.clerk.api.organizations.OrganizationMembership
import com.clerk.api.ui.ClerkTheme
import com.clerk.telemetry.TelemetryEvents
import com.clerk.ui.clerkTestTagsAsResourceIds
import com.clerk.ui.core.composition.LocalTelemetryCollector
import com.clerk.ui.core.composition.TelemetryProvider
import com.clerk.ui.core.footer.DevelopmentModeWarningBox
import com.clerk.ui.core.navigation.rememberDismissHandler
import com.clerk.ui.navigation.ClerkViewModelStoreScope
import com.clerk.ui.navigation.clerkNavigationForwardTransition
import com.clerk.ui.navigation.clerkNavigationPopTransition
import com.clerk.ui.navigation.rememberClerkNavEntryDecorators
import com.clerk.ui.organizationprofile.actions.OrganizationProfileActionConfirmationView
import com.clerk.ui.organizationprofile.actions.OrganizationProfileConfirmationAction
import com.clerk.ui.organizationprofile.custom.LocalOrganizationProfileCustomNavigator
import com.clerk.ui.organizationprofile.custom.OrganizationProfileCustomNavigator
import com.clerk.ui.organizationprofile.custom.OrganizationProfileCustomRouteNavKey
import com.clerk.ui.organizationprofile.custom.OrganizationProfileCustomRow
import com.clerk.ui.organizationprofile.custom.effectiveOrganizationProfileCustomRows
import com.clerk.ui.organizationprofile.domains.OrganizationVerifiedDomainsView
import com.clerk.ui.organizationprofile.invite.OrganizationInviteMembersView
import com.clerk.ui.organizationprofile.members.OrganizationMembersView
import com.clerk.ui.organizationprofile.root.OrganizationProfileAction
import com.clerk.ui.organizationprofile.root.OrganizationProfileRootView
import com.clerk.ui.organizationprofile.update.OrganizationProfileUpdateProfileView
import com.clerk.ui.theme.ClerkThemeOverrideProvider
import kotlinx.collections.immutable.toImmutableList
import kotlinx.serialization.Serializable

/**
 * Organization profile view for managing the active organization.
 *
 * Custom rows are inserted into the root organization profile screen based on their placement; see
 * [com.clerk.ui.organizationprofile.custom.OrganizationProfileCustomRowPlacement]. When tapped, the
 * matching [customDestination] composable is rendered. Custom destinations participate in the
 * navigation back stack and survive activity recreation.
 *
 * When your own navigation takes this view off screen and saves its state, as Navigation Compose,
 * Navigation 3 and Fragment back stacks do, the view comes back on the screen it was showing. Its
 * in-progress input comes back too when the destination has its own `ViewModelStoreOwner`: a
 * Navigation Compose destination, a Navigation 3 entry with
 * `rememberViewModelStoreNavEntryDecorator()`, or a Fragment. When the view's `ViewModelStoreOwner`
 * is the Activity, its ViewModels are cleared when it leaves composition, so it comes back with new
 * ViewModels and the input is lost.
 *
 * @param clerkTheme Optional theme customization for the organization profile UI.
 * @param isDismissible Whether to show a top-level back affordance that calls [onDismiss].
 * @param customRows Custom rows to display on the profile root screen.
 * @param customDestination Composable that renders the destination for a given route key. The route
 *   key matches [OrganizationProfileCustomRow.routeKey] of the tapped row.
 * @param onDismiss Callback when the organization profile view is dismissed. When omitted,
 *   top-level dismissal falls back to the system back dispatcher.
 * @param onComplete Callback when a destructive organization action completes and the profile can
 *   no longer be shown. When omitted, the resolved [onDismiss] handler is used.
 */
@OptIn(ExperimentalAnimationApi::class)
@SuppressLint("ComposeUnstableReceiver")
@Composable
public fun OrganizationProfileView(
  modifier: Modifier = Modifier,
  clerkTheme: ClerkTheme? = null,
  isDismissible: Boolean = true,
  customRows: List<OrganizationProfileCustomRow> = emptyList(),
  customDestination: (@Composable (String) -> Unit)? = null,
  onDismiss: (() -> Unit)? = null,
  onComplete: (() -> Unit)? = null,
) {
  ClerkViewModelStoreScope {
    ClerkThemeOverrideProvider(clerkTheme) {
      TelemetryProvider {
        val backStack = rememberNavBackStack(OrganizationProfileDestination.Root)
        val session by Clerk.sessionFlow.collectAsStateWithLifecycle()
        val user by Clerk.userFlow.collectAsStateWithLifecycle()
        val membership = Clerk.organizationMembership
        val organization = membership?.organization ?: Clerk.organization
        val dismissHandler = rememberDismissHandler(onDismiss)
        val completeHandler = onComplete ?: dismissHandler

        LaunchedEffect(Unit) { Clerk.refreshClient() }
        OrganizationProfileEffects(
          organizationId = organization?.id,
          onComplete = completeHandler,
          hasOrganization = organization != null,
        )

        DevelopmentModeWarningBox(modifier = modifier.fillMaxSize().clerkTestTagsAsResourceIds()) {
          if (organization != null) {
            OrganizationProfileNavDisplay(
              modifier = Modifier.fillMaxSize(),
              backStack = backStack,
              organization = organization,
              membership = membership,
              isDismissible = isDismissible,
              customRows = customRows,
              customDestination = customDestination,
              onDismiss = dismissHandler,
              onComplete = completeHandler,
            )
          } else {
            Box(modifier = Modifier.fillMaxSize())
          }
        }

        LaunchedEffect(session?.id, user?.id) {
          if (Clerk.organizationMembership == null && Clerk.organization == null) completeHandler()
        }
      }
    }
  }
}

@OptIn(ExperimentalAnimationApi::class)
@Composable
private fun OrganizationProfileNavDisplay(
  backStack: NavBackStack<NavKey>,
  organization: Organization,
  membership: OrganizationMembership?,
  isDismissible: Boolean,
  customRows: List<OrganizationProfileCustomRow>,
  customDestination: (@Composable (String) -> Unit)?,
  onDismiss: () -> Unit,
  onComplete: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var membersRefreshKey by rememberSaveable { mutableIntStateOf(0) }

  NavDisplay(
    modifier = modifier,
    backStack = backStack,
    entryDecorators = rememberClerkNavEntryDecorators(),
    onBack = {
      handleOrganizationProfileBack(
        isAtRoot = backStack.size == 1,
        isDismissible = isDismissible,
        onDismiss = onDismiss,
        onNavigateBack = { backStack.removeLastOrNull() },
      )
    },
    transitionSpec = { clerkNavigationForwardTransition() },
    popTransitionSpec = { clerkNavigationPopTransition() },
    predictivePopTransitionSpec = { clerkNavigationPopTransition() },
    entryProvider =
      entryProvider {
        organizationProfileEntries(
          backStack = backStack,
          organization = organization,
          membership = membership,
          isDismissible = isDismissible,
          onDismiss = onDismiss,
          membersRefreshKey = membersRefreshKey,
          onInviteMembersComplete = { membersRefreshKey += 1 },
          customRows = customRows,
          customDestination = customDestination,
          onComplete = onComplete,
        )
      },
  )
}

internal fun handleOrganizationProfileBack(
  isAtRoot: Boolean,
  isDismissible: Boolean,
  onDismiss: () -> Unit,
  onNavigateBack: () -> Unit,
) {
  if (isAtRoot) {
    if (isDismissible) onDismiss()
  } else {
    onNavigateBack()
  }
}

@Composable
private fun OrganizationProfileEffects(
  organizationId: String?,
  hasOrganization: Boolean,
  onComplete: () -> Unit,
) {
  val telemetry = LocalTelemetryCollector.current
  val currentHasOrganization by rememberUpdatedState(hasOrganization)
  val currentOnComplete by rememberUpdatedState(onComplete)
  LaunchedEffect(organizationId) {
    if (currentHasOrganization) {
      telemetry.record(TelemetryEvents.viewDidAppear("OrganizationProfileView"))
    } else {
      currentOnComplete()
    }
  }
}

@Suppress("LongMethod", "LongParameterList")
private fun EntryProviderScope<NavKey>.organizationProfileEntries(
  backStack: NavBackStack<NavKey>,
  organization: Organization,
  membership: OrganizationMembership?,
  isDismissible: Boolean,
  onDismiss: () -> Unit,
  membersRefreshKey: Int,
  onInviteMembersComplete: () -> Unit,
  customRows: List<OrganizationProfileCustomRow>,
  customDestination: (@Composable (String) -> Unit)?,
  onComplete: () -> Unit,
) {
  entry<OrganizationProfileDestination.Root> {
    OrganizationProfileRootView(
      organization = organization,
      membership = membership,
      isDismissible = isDismissible,
      onBackPressed = onDismiss,
      onUpdateProfile = { backStack.add(OrganizationProfileDestination.UpdateProfile) },
      onAction = { action -> backStack.add(action.destination) },
      customRows =
        effectiveOrganizationProfileCustomRows(
            customRows,
            hasDestination = customDestination != null,
          )
          .toImmutableList(),
      onCustomRowClick =
        if (customDestination != null) {
          { routeKey -> backStack.add(OrganizationProfileCustomRouteNavKey(routeKey)) }
        } else {
          {}
        },
    )
  }

  entry<OrganizationProfileDestination.Members> {
    OrganizationMembersView(
      organization = organization,
      membership = membership,
      onBackPressed = { backStack.removeLastOrNull() },
      refreshKey = membersRefreshKey,
      onInviteMembers = { backStack.add(OrganizationProfileDestination.InviteMembers) },
    )
  }

  entry<OrganizationProfileDestination.InviteMembers> {
    OrganizationInviteMembersView(
      organization = organization,
      onComplete = {
        onInviteMembersComplete()
        backStack.removeLastOrNull()
      },
    )
  }

  entry<OrganizationProfileDestination.VerifiedDomains> {
    OrganizationVerifiedDomainsView(
      organization = organization,
      membership = membership,
      onBackPressed = { backStack.removeLastOrNull() },
    )
  }

  entry<OrganizationProfileDestination.UpdateProfile> {
    OrganizationProfileUpdateProfileView(
      organization = organization,
      onBackPressed = { backStack.removeLastOrNull() },
    )
  }

  entry<OrganizationProfileDestination.LeaveOrganization> {
    OrganizationProfileActionConfirmationView(
      action = OrganizationProfileConfirmationAction.LeaveOrganization,
      organization = organization,
      membership = membership,
      onBackPressed = { backStack.removeLastOrNull() },
      onSuccess = onComplete,
    )
  }

  entry<OrganizationProfileDestination.DeleteOrganization> {
    OrganizationProfileActionConfirmationView(
      action = OrganizationProfileConfirmationAction.DeleteOrganization,
      organization = organization,
      membership = membership,
      onBackPressed = { backStack.removeLastOrNull() },
      onSuccess = onComplete,
    )
  }

  entry<OrganizationProfileCustomRouteNavKey> { key ->
    if (customDestination != null) {
      val navigator =
        remember(backStack) {
          OrganizationProfileCustomNavigator(
            pushAction = { routeKey ->
              backStack.add(OrganizationProfileCustomRouteNavKey(routeKey))
            },
            popToRootAction = {
              while (backStack.size > 1) {
                backStack.removeLastOrNull()
              }
            },
            navigateBackAction = { if (backStack.size > 1) backStack.removeLastOrNull() },
          )
        }
      CompositionLocalProvider(LocalOrganizationProfileCustomNavigator provides navigator) {
        customDestination(key.routeKey)
      }
    } else {
      LaunchedEffect(Unit) { backStack.removeLastOrNull() }
    }
  }
}

private val OrganizationProfileAction.destination: OrganizationProfileDestination
  get() =
    when (this) {
      OrganizationProfileAction.Members -> OrganizationProfileDestination.Members
      OrganizationProfileAction.VerifiedDomains -> OrganizationProfileDestination.VerifiedDomains
      OrganizationProfileAction.UpdateProfile -> OrganizationProfileDestination.UpdateProfile
      OrganizationProfileAction.LeaveOrganization ->
        OrganizationProfileDestination.LeaveOrganization
      OrganizationProfileAction.DeleteOrganization ->
        OrganizationProfileDestination.DeleteOrganization
    }

internal sealed interface OrganizationProfileDestination : NavKey {
  @Serializable data object Root : OrganizationProfileDestination

  @Serializable data object Members : OrganizationProfileDestination

  @Serializable data object InviteMembers : OrganizationProfileDestination

  @Serializable data object VerifiedDomains : OrganizationProfileDestination

  @Serializable data object UpdateProfile : OrganizationProfileDestination

  @Serializable data object LeaveOrganization : OrganizationProfileDestination

  @Serializable data object DeleteOrganization : OrganizationProfileDestination
}
