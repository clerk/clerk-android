package com.clerk.ui.auth

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.res.stringResource
import com.clerk.ui.R

@Composable
internal fun AuthStartStateEffects(
  authState: AuthState,
  state: AuthStartViewModel.AuthState,
  snackbarHostState: SnackbarHostState,
  onAuthComplete: () -> Unit,
  onReset: () -> Unit,
) {
  val defaultErrorMessage = stringResource(R.string.something_went_wrong_please_try_again)
  val currentAuthState by rememberUpdatedState(authState)
  val currentOnAuthComplete by rememberUpdatedState(onAuthComplete)
  val currentOnReset by rememberUpdatedState(onReset)
  LaunchedEffect(state) {
    when (state) {
      is AuthStartViewModel.AuthState.Success.SignInSuccess -> {
        currentAuthState.setToStepForStatus(state.signIn, onAuthComplete = currentOnAuthComplete)
        currentOnReset()
      }
      is AuthStartViewModel.AuthState.Success.SignUpSuccess -> {
        currentAuthState.setToStepForStatus(state.signUp, onAuthComplete = currentOnAuthComplete)
        currentOnReset()
      }
      is AuthStartViewModel.AuthState.OAuthState.SignInSuccess -> {
        currentAuthState.setToStepForStatus(state.signIn, onAuthComplete = currentOnAuthComplete)
        currentOnReset()
      }
      is AuthStartViewModel.AuthState.OAuthState.SignUpSuccess -> {
        currentAuthState.setToStepForStatus(state.signUp, onAuthComplete = currentOnAuthComplete)
        currentOnReset()
      }
      is AuthStartViewModel.AuthState.Error -> {
        snackbarHostState.showSnackbar(state.message ?: defaultErrorMessage)
        currentOnReset()
      }
      is AuthStartViewModel.AuthState.OAuthState.Error -> {
        snackbarHostState.showSnackbar(state.message ?: defaultErrorMessage)
        currentOnReset()
      }
      else -> Unit
    }
  }
}
