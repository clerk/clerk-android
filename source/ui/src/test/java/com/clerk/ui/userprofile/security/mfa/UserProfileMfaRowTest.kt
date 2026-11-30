package com.clerk.ui.userprofile.security.mfa

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UserProfileMfaRowTest {

  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun failureState_reportsErrorOnceAcrossRecomposition() {
    val reportedErrors = mutableListOf<String?>()
    val shownErrors = mutableListOf<UserProfileMfaViewModel.State.Error>()
    var recompositionTrigger by mutableIntStateOf(0)
    val failure = UserProfileMfaViewModel.State.Error("Unable to remove this method")

    composeTestRule.setContent {
      ReportMfaRowError(failure, onErrorShown = { shownErrors += it }) { reportedErrors += it }
      Text(recompositionTrigger.toString())
    }
    composeTestRule.waitForIdle()
    composeTestRule.runOnIdle { recompositionTrigger++ }
    composeTestRule.waitForIdle()

    assertEquals(listOf<String?>("Unable to remove this method"), reportedErrors)
    assertEquals(listOf(failure), shownErrors)
  }

  @Test
  fun idleState_reportsNothing() {
    val reportedErrors = mutableListOf<String?>()

    composeTestRule.setContent {
      ReportMfaRowError(UserProfileMfaViewModel.State.Idle) { reportedErrors += it }
    }
    composeTestRule.waitForIdle()

    assertEquals(emptyList(), reportedErrors)
  }
}
