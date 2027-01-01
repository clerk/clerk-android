package com.clerk.ui.core.button

import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.clerk.ui.core.button.standard.ClerkButton
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ClerkButtonLoadingClickTest {

  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun clicksAreIgnoredWhileLoading() {
    assertEquals(0, clicksAfterOneTap(isLoading = true))
  }

  @Test
  fun clicksReachOnClickWhenNotLoading() {
    assertEquals(1, clicksAfterOneTap(isLoading = false))
  }

  private fun clicksAfterOneTap(isLoading: Boolean): Int {
    var clicks = 0
    composeTestRule.setContent {
      ClerkButton(
        text = "Continue",
        onClick = { clicks++ },
        isLoading = isLoading,
        modifier = Modifier.testTag(BUTTON_TAG),
      )
    }

    composeTestRule.onNodeWithTag(BUTTON_TAG).performClick()
    composeTestRule.waitForIdle()
    return clicks
  }

  private companion object {
    const val BUTTON_TAG = "clerk_button"
  }
}
