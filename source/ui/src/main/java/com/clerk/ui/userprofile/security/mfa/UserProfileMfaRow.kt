package com.clerk.ui.userprofile.security.mfa

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.clerk.api.Clerk
import com.clerk.api.phonenumber.PhoneNumber
import com.clerk.ui.R
import com.clerk.ui.core.badge.Badge
import com.clerk.ui.core.badge.ClerkBadgeType
import com.clerk.ui.core.dimens.dp0
import com.clerk.ui.core.dimens.dp16
import com.clerk.ui.core.dimens.dp18
import com.clerk.ui.core.dimens.dp4
import com.clerk.ui.core.menu.DropDownItem
import com.clerk.ui.core.menu.ItemMoreMenu
import com.clerk.ui.core.spacers.Spacers
import com.clerk.ui.theme.ClerkMaterialTheme
import com.clerk.ui.userprofile.LocalUserProfileState
import com.clerk.ui.userprofile.PreviewUserProfileStateProvider
import com.clerk.ui.userprofile.UserProfileDestination
import com.clerk.ui.util.formattedAsPhoneNumberIfPossible
import kotlinx.collections.immutable.persistentListOf

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UserProfileMfaRow(
  style: Style,
  onError: (String?) -> Unit,
  modifier: Modifier = Modifier,
  isDefault: Boolean = false,
  title: String? = null,
  viewModel: UserProfileMfaViewModel = viewModel(key = style.viewModelKey()),
) {
  val hasHeader = isDefault || title != null
  val state by viewModel.state.collectAsStateWithLifecycle()
  val userProfileState = LocalUserProfileState.current

  ReportMfaRowError(state, onErrorShown = viewModel::clearError, onError = onError)
  if (state is UserProfileMfaViewModel.State.BackupCodesGenerated) {
    LaunchedEffect(Unit) {
      userProfileState.navigateTo(
        UserProfileDestination.BackupCodeView(
          codes = (state as UserProfileMfaViewModel.State.BackupCodesGenerated).codes
        )
      )
      viewModel.resetState()
    }
  }
  ClerkMaterialTheme {
    Row(
      modifier =
        Modifier.fillMaxWidth().background(ClerkMaterialTheme.colors.background).then(modifier),
      horizontalArrangement = Arrangement.spacedBy(dp16),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      MfaIcon(title, hasHeader, style)

      MfaContent(isDefault, title, style)

      Spacer(Modifier.weight(1f))
      MfaMoreMenu(
        style = style,
        enabled = state !is UserProfileMfaViewModel.State.Loading,
        onAction = { action -> viewModel.perform(action, style) },
      )
    }
  }
}

@Composable
internal fun ReportMfaRowError(
  state: UserProfileMfaViewModel.State,
  onErrorShown: (UserProfileMfaViewModel.State.Error) -> Unit = {},
  onError: (String?) -> Unit,
) {
  val error = state as? UserProfileMfaViewModel.State.Error
  val currentOnError by rememberUpdatedState(onError)
  val currentOnErrorShown by rememberUpdatedState(onErrorShown)
  LaunchedEffect(error) {
    if (error != null) {
      currentOnError(error.message)
      currentOnErrorShown(error)
    }
  }
}

@Composable
private fun MfaContent(isDefault: Boolean, title: String?, style: Style) {
  Column(verticalArrangement = Arrangement.Center) {
    if (isDefault) {
      Badge(text = stringResource(R.string.default_text), badgeType = ClerkBadgeType.Secondary)
      Spacers.Vertical.Spacer4()
    }

    title?.let {
      Text(
        text = it,
        style = ClerkMaterialTheme.typography.bodyMedium,
        color = ClerkMaterialTheme.colors.mutedForeground,
      )
    }

    Text(
      text = style.text(),
      style = ClerkMaterialTheme.typography.bodyLarge,
      color = ClerkMaterialTheme.colors.foreground,
    )
  }
}

@Composable
private fun RowScope.MfaIcon(title: String?, hasHeader: Boolean, style: Style) {
  val padding = if (title != null) dp4 else dp0
  if (hasHeader) {
    Icon(
      painter = painterResource(style.icon()),
      tint = ClerkMaterialTheme.colors.mutedForeground,
      contentDescription = null,
      modifier = Modifier.padding(top = padding).size(dp18).align(Alignment.Top),
    )
  } else {
    Box(
      modifier = Modifier.size(dp18).align(Alignment.CenterVertically),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        painter = painterResource(style.icon()),
        tint = ClerkMaterialTheme.colors.mutedForeground,
        contentDescription = null,
        modifier = Modifier.size(dp18),
      )
    }
  }
}

@Composable
internal fun Style.text(): String {
  return when (this) {
    Style.AuthenticatorApp -> stringResource(R.string.authenticator_app)
    is Style.Sms ->
      stringResource(
        R.string.sms_code_with_number,
        this.phoneNumber.phoneNumber.formattedAsPhoneNumberIfPossible,
      )
    Style.BackupCodes -> stringResource(R.string.backup_codes)
  }
}

internal enum class MfaAction {
  Remove,
  SetAsDefault,
  Regenerate,
}

@Composable
internal fun Style.icon(): Int {
  return when (this) {
    Style.AuthenticatorApp -> R.drawable.ic_key
    is Style.Sms -> R.drawable.ic_phone
    Style.BackupCodes -> R.drawable.ic_lock
  }
}

@Stable
internal sealed interface Style {
  data object AuthenticatorApp : Style

  data class Sms(val phoneNumber: PhoneNumber) : Style

  data object BackupCodes : Style
}

internal fun Style.viewModelKey(): String =
  when (this) {
    Style.AuthenticatorApp -> "user-profile-mfa-row-totp"
    is Style.Sms -> "user-profile-mfa-row-sms-${phoneNumber.id}"
    Style.BackupCodes -> "user-profile-mfa-row-backup-codes"
  }

@Composable
private fun MfaMoreMenu(style: Style, enabled: Boolean, onAction: (MfaAction) -> Unit) {
  ItemMoreMenu(
    enabled = enabled,
    dropDownItems =
      persistentListOf(
        DropDownItem(
          id = MfaAction.Remove,
          text = stringResource(R.string.remove),
          danger = true,
          isHidden = style == Style.BackupCodes,
        ),
        DropDownItem(
          id = MfaAction.SetAsDefault,
          text = stringResource(R.string.set_as_default),
          isHidden =
            style !is Style.Sms ||
              (Clerk.user?.totpEnabled != true && style.phoneNumber.defaultSecondFactor),
        ),
        DropDownItem(
          id = MfaAction.Regenerate,
          text = stringResource(R.string.regenerate),
          isHidden = style != Style.BackupCodes,
        ),
      ),
    onClick = onAction,
  )
}

private fun UserProfileMfaViewModel.perform(action: MfaAction, style: Style) {
  when (action) {
    MfaAction.Remove ->
      when (style) {
        Style.AuthenticatorApp -> deleteTotp()
        Style.BackupCodes -> {}
        is Style.Sms -> deletePhoneNumber(style.phoneNumber)
      }

    MfaAction.SetAsDefault -> makeDefaultSecondFactor((style as? Style.Sms)?.phoneNumber)

    MfaAction.Regenerate -> regenerateBackupCodes()
  }
}

@PreviewLightDark
@Composable
private fun Preview() {
  PreviewUserProfileStateProvider {
    ClerkMaterialTheme {
      Column {
        UserProfileMfaRow(style = Style.AuthenticatorApp, onError = {}, isDefault = true)
        UserProfileMfaRow(
          style = Style.Sms(phoneNumber = PhoneNumber(id = "1", phoneNumber = "+15555550100")),
          onError = {},
          title = "Primary",
        )
        UserProfileMfaRow(style = Style.BackupCodes, onError = {})
      }
    }
  }
}
