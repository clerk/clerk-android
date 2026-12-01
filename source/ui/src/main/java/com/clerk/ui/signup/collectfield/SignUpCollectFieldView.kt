package com.clerk.ui.signup.collectfield

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.clerk.api.Clerk
import com.clerk.api.ui.ClerkTheme
import com.clerk.ui.ClerkTestTags
import com.clerk.ui.R
import com.clerk.ui.auth.AuthStateEffects
import com.clerk.ui.auth.AuthenticationViewState
import com.clerk.ui.auth.PreviewAuthStateProvider
import com.clerk.ui.core.button.standard.ClerkButton
import com.clerk.ui.core.button.standard.ClerkButtonDefaults
import com.clerk.ui.core.button.standard.ClerkTextButton
import com.clerk.ui.core.composition.LocalAuthState
import com.clerk.ui.core.dimens.dp24
import com.clerk.ui.core.input.ClerkPhoneNumberFieldImpl
import com.clerk.ui.core.input.ClerkTextField
import com.clerk.ui.core.scaffold.ClerkThemedAuthScaffold
import com.clerk.ui.theme.ClerkThemeOverrideProvider

@Composable
internal fun SignUpCollectFieldView(
  field: CollectField,
  onAuthComplete: () -> Unit,
  modifier: Modifier = Modifier,
  clerkTheme: ClerkTheme? = null,
) {
  val collectFieldHelper = CollectFieldHelper()
  ClerkThemeOverrideProvider(clerkTheme) {
    SignUpCollectFieldViewImpl(
      collectField = field,
      modifier = modifier,
      collectFieldHelper = collectFieldHelper,
      onAuthComplete = onAuthComplete,
    )
  }
}

@Composable
private fun SignUpCollectFieldViewImpl(
  collectField: CollectField,
  collectFieldHelper: CollectFieldHelper,
  onAuthComplete: () -> Unit,
  modifier: Modifier = Modifier,
  viewModel: CollectFieldViewModel = viewModel(),
) {

  val authState = LocalAuthState.current
  val state by viewModel.state.collectAsStateWithLifecycle()
  val snackbarHostState = remember { SnackbarHostState() }

  AuthStateEffects(authState, state, snackbarHostState, onAuthComplete) { viewModel.resetState() }

  val continueIsEnabled by
    remember(collectField) {
      derivedStateOf {
        when (collectField) {
          CollectField.Email -> authState.signUpEmail.isNotEmpty()
          CollectField.Password -> authState.signUpPassword.isNotEmpty()
          CollectField.Phone -> authState.signUpPhoneNumber.isNotEmpty()
          CollectField.Username -> authState.signUpUsername.isNotEmpty()
        }
      }
    }

  ClerkThemedAuthScaffold(
    modifier = modifier,
    title = collectFieldHelper.title(collectField),
    subtitle = collectFieldHelper.subtitle(collectField),
    hasLogo = false,
    topBarTitle = stringResource(R.string.clerk_sign_up),
    snackbarHostState = snackbarHostState,
    onBackPressed = { authState.navigateBack() },
  ) {
    Column(
      modifier = Modifier.fillMaxWidth(),
      verticalArrangement = Arrangement.spacedBy(dp24, alignment = Alignment.CenterVertically),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      val onSubmit: () -> Unit = {
        if (continueIsEnabled && state !is AuthenticationViewState.Loading) {
          viewModel.updateSignUp(
            collectField,
            email = authState.signUpEmail,
            password = authState.signUpPassword,
            phone = authState.signUpPhoneNumber,
            username = authState.signUpUsername,
          )
        }
      }

      InputField(
        collectField = collectField,
        collectFieldHelper = collectFieldHelper,
        email = authState.signUpEmail,
        onEmailChange = { authState.signUpEmail = it },
        password = authState.signUpPassword,
        onPasswordChange = { authState.signUpPassword = it },
        phone = authState.signUpPhoneNumber,
        onPhoneChange = { authState.signUpPhoneNumber = it },
        username = authState.signUpUsername,
        onUsernameChange = { authState.signUpUsername = it },
        onSubmit = onSubmit,
      )

      ClerkButton(
        text = stringResource(R.string.continue_text),
        onClick = onSubmit,
        modifier = Modifier.fillMaxWidth().testTag(ClerkTestTags.Auth.SignUp.continueButton),
        isEnabled = continueIsEnabled,
        isLoading = state is AuthenticationViewState.Loading,
        icons = ClerkButtonDefaults.icons(trailingIcon = R.drawable.ic_triangle_right),
      )
      if (collectFieldHelper.fieldIsOptional(collectField)) {
        ClerkTextButton(
          text = stringResource(R.string.skip),
          onClick = {
            val signUp = Clerk.auth.currentSignUp
            if (signUp == null) {
              authState.clearBackStack()
            } else {
              authState.setToStepForStatus(signUp = signUp, onAuthComplete = onAuthComplete)
            }
          },
        )
      }
    }
  }
}

@Composable
private fun InputField(
  collectField: CollectField,
  collectFieldHelper: CollectFieldHelper,
  email: String,
  onEmailChange: (String) -> Unit,
  password: String,
  onPasswordChange: (String) -> Unit,
  phone: String,
  onPhoneChange: (String) -> Unit,
  username: String,
  onUsernameChange: (String) -> Unit,
  onSubmit: () -> Unit,
) {
  Column(modifier = Modifier.fillMaxWidth()) {
    when (collectField) {
      CollectField.Email -> {
        ClerkTextField(
          modifier = Modifier.testTag(ClerkTestTags.Auth.SignUp.emailAddress),
          value = email,
          onValueChange = onEmailChange,
          label = collectFieldHelper.label(collectField),
          inputContentType = ContentType.EmailAddress,
          keyboardOptions =
            KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Go),
          keyboardActions = KeyboardActions(onGo = { onSubmit() }),
        )
      }

      CollectField.Password -> {
        ClerkTextField(
          modifier = Modifier.testTag(ClerkTestTags.Auth.SignUp.password),
          value = password,
          onValueChange = onPasswordChange,
          label = collectFieldHelper.label(collectField),
          inputContentType = ContentType.Password,
          visualTransformation = PasswordVisualTransformation(),
          keyboardOptions =
            KeyboardOptions(
              keyboardType = KeyboardType.Password,
              imeAction = ImeAction.Go,
              autoCorrectEnabled = false,
            ),
          keyboardActions = KeyboardActions(onGo = { onSubmit() }),
        )
      }

      CollectField.Phone -> {
        ClerkPhoneNumberFieldImpl(
          inputModifier = Modifier.testTag(ClerkTestTags.Auth.SignUp.phoneNumber),
          value = phone,
          onValueChange = onPhoneChange,
          imeAction = ImeAction.Go,
          keyboardActions = KeyboardActions(onGo = { onSubmit() }),
        )
      }

      CollectField.Username -> {
        ClerkTextField(
          modifier = Modifier.testTag(ClerkTestTags.Auth.SignUp.username),
          value = username,
          onValueChange = onUsernameChange,
          label = collectFieldHelper.label(collectField),
          inputContentType = ContentType.Username,
          keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
          keyboardActions = KeyboardActions(onGo = { onSubmit() }),
        )
      }
    }
  }
}

public enum class CollectField(public val rawValue: String) {

  Email(rawValue = "email_address"),
  Password("password"),
  Phone("phone_number"),
  Username("username"),
}

@PreviewLightDark
@Composable
private fun Preview() {
  PreviewAuthStateProvider {
    SignUpCollectFieldView(field = CollectField.Password, onAuthComplete = {})
  }
}
