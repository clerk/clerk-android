package com.clerk.ui.signup.completeprofile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clerk.api.auth.builders.SignUpBuilder
import com.clerk.api.network.serialization.errorMessage
import com.clerk.api.network.serialization.onFailure
import com.clerk.api.network.serialization.onSuccess
import com.clerk.api.signup.SignUp
import com.clerk.api.signup.update
import com.clerk.ui.auth.AuthenticationViewState
import com.clerk.ui.auth.guardSignUp
import com.clerk.ui.core.log.ClerkLog
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val FIRST_NAME_FIELD = "first_name"

internal const val LAST_NAME_FIELD = "last_name"

internal class CompleteProfileViewModel(
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {

  private val _state = MutableStateFlow<AuthenticationViewState>(AuthenticationViewState.Idle)
  val state = _state.asStateFlow()

  fun updateSignUp(firstName: String?, lastName: String?, legalAccepted: Boolean? = null) =
    guardSignUp(_state) { signUp ->
      _state.value = AuthenticationViewState.Loading
      viewModelScope.launch(ioDispatcher) {
        signUp
          .update(signUp.completeProfileUpdateParams(firstName, lastName, legalAccepted))
          .onSuccess {
            withContext(Dispatchers.Main) {
              _state.value = AuthenticationViewState.Success.SignUp(it)
            }
          }
          .onFailure {
            ClerkLog.e("Failed to update sign up: ${it.errorMessage}")
            withContext(Dispatchers.Main) {
              _state.value = AuthenticationViewState.Error(it.errorMessage)
            }
          }
      }
    }

  fun resetState() {
    _state.value = AuthenticationViewState.Idle
  }
}

internal fun SignUp.completeProfileUpdateParams(
  firstName: String?,
  lastName: String?,
  legalAccepted: Boolean?,
): SignUpBuilder.() -> Unit {
  val supportedFirstName = firstName.takeIf {
    supportsField(FIRST_NAME_FIELD) && !it.isNullOrBlank()
  }
  val supportedLastName = lastName.takeIf { supportsField(LAST_NAME_FIELD) && !it.isNullOrBlank() }
  return {
    this.firstName = supportedFirstName
    this.lastName = supportedLastName
    this.legalAccepted = legalAccepted
  }
}

internal fun SignUp.supportsField(field: String): Boolean {
  return requiredFields.contains(field)
}
