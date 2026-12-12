package com.clerk.e2e

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.clerk.api.Clerk
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.session.ReverificationConfig
import com.clerk.api.session.ReverificationRequiredException
import com.clerk.api.session.SessionVerification
import com.clerk.ui.reverification.ReverificationCancellationException
import com.clerk.ui.reverification.ReverificationResult
import com.clerk.ui.reverification.reverify
import com.clerk.ui.reverification.reverifyPassingResult
import kotlinx.coroutines.launch

private val firstFactorWithinAMinute =
  ReverificationConfig.Custom(SessionVerification.Level.FIRST_FACTOR, 1)

@Composable
internal fun ReverificationActions() {
  val scope = rememberCoroutineScope()
  var result by remember { mutableStateOf<String?>(null) }
  TextAction("Reverify 1FA", E2ETags.Home.REVERIFY_FIRST_FACTOR) {
    result = null
    scope.launch { result = describe(reverifyFirstFactor()) }
  }
  TextAction("Require 1FA", E2ETags.Home.REQUIRE_RECENT_FIRST_FACTOR) {
    result = null
    scope.launch { result = describe(Clerk.reverify(firstFactorWithinAMinute)) }
  }
  result?.let { Text(it, Modifier.testTag(E2ETags.Home.REVERIFICATION_RESULT)) }
}

private suspend fun reverifyFirstFactor(): ClerkResult<ReverificationResult, Nothing> {
  var asked = false
  return Clerk.reverifyPassingResult { reverification ->
    if (asked) {
      ClerkResult.success(reverification ?: ReverificationResult())
    } else {
      asked = true
      ClerkResult.unknownFailure(ReverificationRequiredException(firstFactorWithinAMinute))
    }
  }
}

private fun describe(outcome: ClerkResult<ReverificationResult, Nothing>): String =
  when (outcome) {
    is ClerkResult.Success ->
      if (outcome.value.passwordReset == null) "Reverified" else "Reverified with a new password"
    is ClerkResult.Failure ->
      if (outcome.throwable is ReverificationCancellationException) "Reverification cancelled"
      else outcome.throwable?.message ?: "Reverification failed"
  }
