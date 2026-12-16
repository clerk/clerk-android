package com.clerk.ui.userprofile.totp

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.clerk.api.network.model.totp.TOTPResource
import com.clerk.api.ui.ClerkTheme
import com.clerk.ui.R
import com.clerk.ui.core.button.standard.ClerkButton
import com.clerk.ui.core.button.standard.ClerkButtonConfiguration
import com.clerk.ui.core.button.standard.ClerkButtonDefaults
import com.clerk.ui.core.dimens.dp1
import com.clerk.ui.core.dimens.dp12
import com.clerk.ui.core.dimens.dp18
import com.clerk.ui.core.dimens.dp24
import com.clerk.ui.core.extensions.markSensitive
import com.clerk.ui.core.spacers.Spacers
import com.clerk.ui.theme.ClerkMaterialTheme
import com.clerk.ui.theme.DefaultColors
import com.clerk.ui.userprofile.PreviewUserProfileStateProvider
import com.clerk.ui.userprofile.common.BottomSheetTopBar
import com.clerk.ui.userprofile.verify.Mode
import kotlinx.coroutines.launch

@Composable
internal fun UserProfileMfaAddTotpView(
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
  onVerify: (Mode) -> Unit,
) {
  UserProfileMfaAddTotpViewImpl(modifier = modifier, onDismiss = onDismiss, onVerify = onVerify)
}

@Composable
internal fun UserProfileMfaAddTotpViewImpl(
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
  viewModel: UserProfileMfaTotpViewModel = viewModel(),
  previewState: UserProfileMfaTotpViewModel.State? = null,
  onVerify: (Mode) -> Unit,
) {

  val collectedState by viewModel.state.collectAsStateWithLifecycle()
  val state = previewState ?: collectedState
  val currentOnDismiss by rememberUpdatedState(onDismiss)
  LaunchedEffect(viewModel) { viewModel.createTotpIfIdle() }
  LaunchedEffect(state) {
    if (state == UserProfileMfaTotpViewModel.State.Cancelled) {
      viewModel.acknowledgeCancellation()
      currentOnDismiss()
    }
  }
  Column(modifier = Modifier.fillMaxWidth().then(modifier)) {
    BottomSheetTopBar(
      title = stringResource(R.string.add_authenticator_application),
      onClosePressed = onDismiss,
    )
    when (state) {
      UserProfileMfaTotpViewModel.State.Idle,
      UserProfileMfaTotpViewModel.State.Cancelled -> Unit
      UserProfileMfaTotpViewModel.State.Loading ->
        Box(
          modifier =
            Modifier.fillMaxWidth()
              .background(color = ClerkMaterialTheme.colors.background)
              .padding(vertical = dp24),
          contentAlignment = Alignment.Center,
        ) {
          CircularProgressIndicator(color = ClerkMaterialTheme.colors.foreground)
        }
      is UserProfileMfaTotpViewModel.State.Error ->
        UserProfileMfaAddTotpError(
          message = state.message ?: stringResource(R.string.something_went_wrong_please_try_again),
          onRetry = viewModel::createTOTPResource,
        )
      is UserProfileMfaTotpViewModel.State.Success ->
        UserProfileMfaAddTotpContent(state = state, onVerify = onVerify)
    }
  }
}

@Composable
private fun UserProfileMfaAddTotpContent(
  state: UserProfileMfaTotpViewModel.State,
  onVerify: (Mode) -> Unit,
) {
  val clipboard = LocalClipboard.current
  val scope = rememberCoroutineScope()
  Column(
    modifier = Modifier.fillMaxWidth().padding(horizontal = dp24).padding(vertical = dp24),
    verticalArrangement = Arrangement.spacedBy(dp24),
  ) {
    if (state is UserProfileMfaTotpViewModel.State.Success) {
      Text(
        text = stringResource(R.string.set_up_a_new_sign_in_method),
        style = ClerkMaterialTheme.typography.bodyMedium,
        color = ClerkMaterialTheme.colors.mutedForeground,
      )
      state.totpResource.secret?.let { secret ->
        ValueSection(
          text = secret,
          onClick = {
            scope.launch {
              clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("", secret).markSensitive()))
            }
          },
        )
      }
      Text(
        text = stringResource(R.string.alternatively_if_your_authenticator_supports_totp),
        style = ClerkMaterialTheme.typography.bodyMedium,
        color = ClerkMaterialTheme.colors.mutedForeground,
      )
      state.totpResource.uri?.let { uri ->
        ValueSection(
          text = uri,
          onClick = {
            scope.launch {
              clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("", uri).markSensitive()))
            }
          },
        )
      }
      ClerkButton(
        modifier = Modifier.fillMaxWidth(),
        text = stringResource(R.string.continue_text),
        onClick = { onVerify(Mode.Totp) },
      )
      Spacers.Vertical.Spacer24()
    }
  }
}

@Composable
private fun UserProfileMfaAddTotpError(message: String, onRetry: () -> Unit) {
  Column(
    modifier = Modifier.fillMaxWidth().padding(horizontal = dp24).padding(vertical = dp24),
    verticalArrangement = Arrangement.spacedBy(dp24),
  ) {
    Text(
      text = message,
      style = ClerkMaterialTheme.typography.bodyMedium,
      color = ClerkMaterialTheme.colors.mutedForeground,
    )
    ClerkButton(
      modifier = Modifier.fillMaxWidth(),
      text = stringResource(R.string.try_again),
      onClick = onRetry,
    )
    Spacers.Vertical.Spacer24()
  }
}

@Composable
private fun ValueSection(text: String, onClick: () -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(dp12)) {
    TextDisplayBox(text = text)
    CopyToClipboardButton(onClick = onClick)
  }
}

@Composable
private fun CopyToClipboardButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
  ClerkButton(
    modifier = Modifier.fillMaxWidth().then(modifier),
    text = stringResource(R.string.copy_to_clipboard),
    onClick = onClick,
    icons =
      ClerkButtonDefaults.icons(
        leadingIcon = R.drawable.ic_clipboard,
        leadingIconColor = ClerkMaterialTheme.colors.mutedForeground,
      ),
    configuration =
      ClerkButtonDefaults.configuration(
        style = ClerkButtonConfiguration.ButtonStyle.Secondary,
        emphasis = ClerkButtonConfiguration.Emphasis.High,
      ),
  )
}

@Composable
private fun TextDisplayBox(text: String, modifier: Modifier = Modifier) {
  Box(
    modifier =
      Modifier.fillMaxWidth()
        .background(color = ClerkMaterialTheme.colors.muted, shape = ClerkMaterialTheme.shape)
        .border(
          dp1,
          color = ClerkMaterialTheme.computedColors.inputBorder,
          shape = ClerkMaterialTheme.shape,
        )
        .padding(vertical = dp18, horizontal = dp18)
        .then(modifier)
  ) {
    Text(
      modifier = Modifier.align(Alignment.Center),
      text = text,
      style = ClerkMaterialTheme.typography.bodyMedium,
      color = ClerkMaterialTheme.colors.foreground,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@PreviewLightDark
@Composable
private fun Preview() {
  val fakeResource =
    TOTPResource(
      id = "totp_123",
      secret = "JBSWY3DPEHPK3PXP",
      uri =
        "otpauth://totp/Example:User?secret=JBSWY3DPEHPK3PXP&issuer=Example&algorithm=SHA1&digits=6&period=30",
      verified = false,
      backupCodes = emptyList(),
      createdAt = 1_700_000_000_000,
      updatedAt = 1_700_000_000_000,
    )
  PreviewUserProfileStateProvider {
    ClerkMaterialTheme(clerkTheme = ClerkTheme(colors = DefaultColors.clerk)) {
      UserProfileMfaAddTotpViewImpl(
        previewState = UserProfileMfaTotpViewModel.State.Success(totpResource = fakeResource),
        onDismiss = {},
        onVerify = {},
      )
    }
  }
}
