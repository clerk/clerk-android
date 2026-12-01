package com.clerk.ui.userprofile.security.passkey.rename

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.clerk.ui.R
import com.clerk.ui.core.button.standard.ClerkButton
import com.clerk.ui.core.input.ClerkTextField
import com.clerk.ui.core.scaffold.ClerkThemedProfileScaffold
import com.clerk.ui.core.spacers.Spacers
import com.clerk.ui.theme.ClerkMaterialTheme
import com.clerk.ui.userprofile.LocalUserProfileState

@Composable
internal fun UserProfilePasskeyRenameView(
  passkeyId: String,
  passkeyName: String,
  modifier: Modifier = Modifier,
) {

  UserProfilePasskeyRenameViewImpl(
    modifier = modifier,
    passkeyName = passkeyName,
    passkeyId = passkeyId,
  )
}

@Composable
private fun UserProfilePasskeyRenameViewImpl(
  passkeyId: String,
  passkeyName: String,
  modifier: Modifier = Modifier,
  viewModel: UserProfilePasskeyRenameViewModel = viewModel(),
) {
  val userProfileState = LocalUserProfileState.current
  var passkeyNameInput by rememberSaveable(passkeyId) { mutableStateOf(passkeyName) }
  val originalPasskeyName = rememberSaveable(passkeyId) { passkeyName }
  val updatedPasskeyName =
    updatedPasskeyNameOrNull(
      passkeyNameInput = passkeyNameInput,
      originalPasskeyName = originalPasskeyName,
    )
  val state by viewModel.state.collectAsStateWithLifecycle()
  val shownState = state
  val errorMessage =
    when (shownState) {
      is UserProfilePasskeyRenameViewModel.State.Error -> shownState.message
      UserProfilePasskeyRenameViewModel.State.PasskeyNotFound ->
        stringResource(R.string.passkey_not_found)
      else -> null
    }

  LaunchedEffect(state) {
    if (state is UserProfilePasskeyRenameViewModel.State.Success) {
      userProfileState.navigateBack()
      viewModel.resetState()
    }
  }

  ClerkThemedProfileScaffold(
    modifier = modifier,
    hasBackButton = true,
    errorMessage = errorMessage,
    onErrorShown = { viewModel.clearError(shownState) },
    title = stringResource(R.string.rename_passkey),
    onBackPressed = { userProfileState.navigateBack() },
  ) {
    Text(
      text = stringResource(R.string.you_can_change_the_passkey_name),
      style = ClerkMaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
      color = ClerkMaterialTheme.colors.mutedForeground,
    )
    Spacers.Vertical.Spacer20()
    ClerkTextField(
      value = passkeyNameInput,
      onValueChange = { passkeyNameInput = it },
      label = stringResource(R.string.name_of_passkey),
    )
    Spacers.Vertical.Spacer24()
    ClerkButton(
      modifier = Modifier.fillMaxWidth(),
      text = stringResource(R.string.save),
      isEnabled =
        updatedPasskeyName != null && state !is UserProfilePasskeyRenameViewModel.State.Loading,
      isLoading = state is UserProfilePasskeyRenameViewModel.State.Loading,
      onClick = {
        updatedPasskeyName?.let { viewModel.renamePasskey(passkeyId = passkeyId, newName = it) }
      },
    )
  }
}

internal fun updatedPasskeyNameOrNull(
  passkeyNameInput: String,
  originalPasskeyName: String,
): String? {
  return passkeyNameInput.takeIf {
    passkeyNameInput.isNotBlank() && passkeyNameInput != originalPasskeyName
  }
}

@PreviewLightDark
@Composable
private fun Preview() {
  ClerkMaterialTheme {
    UserProfilePasskeyRenameView(passkeyId = "123", passkeyName = "One password")
  }
}
