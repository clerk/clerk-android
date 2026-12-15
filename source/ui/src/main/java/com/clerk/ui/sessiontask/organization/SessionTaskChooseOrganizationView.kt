package com.clerk.ui.sessiontask.organization

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.clerk.api.Clerk
import com.clerk.api.organizations.OrganizationCreationDefaults
import com.clerk.ui.R
import com.clerk.ui.core.composition.LocalAuthState
import com.clerk.ui.organizationlist.OrganizationAccountListActions
import com.clerk.ui.organizationlist.OrganizationAccountListContent
import com.clerk.ui.organizationlist.OrganizationAccountListHeader
import com.clerk.ui.signin.help.SignInGetHelpView

@Composable
internal fun SessionTaskChooseOrganizationView(
  onAuthComplete: () -> Unit,
  onCreateOrganization: (OrganizationCreationDefaults?, Boolean) -> Unit,
  modifier: Modifier = Modifier,
  viewModel: SessionTaskChooseOrganizationViewModel = viewModel(),
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  val clerkUser by Clerk.userFlow.collectAsStateWithLifecycle()
  val clerkSession by Clerk.sessionFlow.collectAsStateWithLifecycle()
  val authState = LocalAuthState.current

  LaunchedEffect(clerkUser?.id, clerkSession?.id) { viewModel.load() }
  LaunchedEffect(state.completedSession) {
    state.completedSession?.let {
      authState.handleSessionTaskCompletion(it, onAuthComplete)
      viewModel.clearCompletedSession()
    }
  }
  LaunchedEffect(state.canOnlyCreateOrganization, state.creationDefaults) {
    if (state.canOnlyCreateOrganization) {
      onCreateOrganization(state.creationDefaults, true)
    }
  }

  when {
    state.canShowNoOrganizationHelp -> SignInGetHelpView(modifier = modifier)
    else ->
      ChooseOrganizationContent(
        modifier = modifier,
        state = state,
        onErrorShown = viewModel::clearError,
        actions =
          OrganizationAccountListActions(
            onRetryInitialLoad = viewModel::retryLoad,
            onLoadMoreMemberships = viewModel::loadMoreMemberships,
            onLoadMoreInvitations = viewModel::loadMoreInvitations,
            onLoadMoreSuggestions = viewModel::loadMoreSuggestions,
            onSelectPersonalAccount = {},
            onSelectOrganization = viewModel::selectOrganization,
            onAcceptInvitation = viewModel::acceptInvitation,
            onAcceptSuggestion = viewModel::acceptSuggestion,
            onCreateOrganization = { onCreateOrganization(state.creationDefaults, false) },
          ),
      )
  }
}

@Composable
private fun ChooseOrganizationContent(
  state: SessionTaskChooseOrganizationState,
  onErrorShown: () -> Unit,
  actions: OrganizationAccountListActions,
  modifier: Modifier = Modifier,
) {
  SessionTaskOrganizationScaffold(errorMessage = state.errorMessage, onErrorShown = onErrorShown) {
    innerPadding ->
    Box(
      modifier = Modifier.fillMaxSize().padding(innerPadding).then(modifier),
      contentAlignment = Alignment.Center,
    ) {
      if (state.isLoading) {
        CircularProgressIndicator()
      } else {
        OrganizationAccountListContent(
          state = state,
          user = null,
          activeOrganizationId = null,
          header =
            OrganizationAccountListHeader(
              title = stringResource(R.string.choose_an_organization),
              subtitle =
                stringResource(
                  if (state.canCreateOrganization) {
                    R.string.join_an_existing_organization_or_create_a_new_one
                  } else {
                    R.string.join_an_existing_organization
                  }
                ),
            ),
          showPersonalAccount = false,
          showSelectedAccessory = false,
          actions = actions,
        )
      }
    }
  }
}
