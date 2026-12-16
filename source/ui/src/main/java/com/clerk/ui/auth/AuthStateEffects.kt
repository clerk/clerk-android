package com.clerk.ui.auth

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.res.stringResource
import com.clerk.ui.R
import kotlinx.coroutines.launch

@Composable
internal fun AuthStateEffects(
  authState: AuthState,
  state: AuthenticationViewState,
  snackbarHostState: SnackbarHostState,
  onAuthComplete: () -> Unit,
  onReset: () -> Unit = {},
) {
  val defaultErrorMessage = stringResource(R.string.something_went_wrong_please_try_again)
  val snackbarScope = rememberCoroutineScope()
  val currentAuthState by rememberUpdatedState(authState)
  val currentOnAuthComplete by rememberUpdatedState(onAuthComplete)
  val currentOnReset by rememberUpdatedState(onReset)
  LaunchedEffect(state, defaultErrorMessage) {
    when (state) {
      is AuthenticationViewState.Error -> {
        val msg = state.message ?: defaultErrorMessage
        snackbarScope.launch { snackbarHostState.showSnackbar(msg) }
        currentOnReset()
      }
      AuthenticationViewState.NotStarted -> currentAuthState.clearBackStack()
      is AuthenticationViewState.Success.SignIn -> {
        currentAuthState.setToStepForStatus(state.signIn, onAuthComplete = currentOnAuthComplete)
        currentOnReset()
      }
      is AuthenticationViewState.Success.SignUp -> {
        currentAuthState.setToStepForStatus(state.signUp, onAuthComplete = currentOnAuthComplete)
        currentOnReset()
      }
      is AuthenticationViewState.Success.SessionTaskComplete -> {
        currentAuthState.handleSessionTaskCompletion(state.session, currentOnAuthComplete)
        currentOnReset()
      }
      else -> Unit
    }
  }
}
