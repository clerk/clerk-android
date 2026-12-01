package com.clerk.ui.userprofile.common

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.clerk.ui.theme.ClerkMaterialTheme
import com.clerk.ui.userprofile.mfa.AddMfaSmsRow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BottomSheetTopBarTest {

  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun `only the close button is clickable and the title is a heading`() {
    composeTestRule.setContent {
      ClerkMaterialTheme { BottomSheetTopBar(title = "Add email", onClosePressed = {}) }
    }

    composeTestRule.onAllNodes(hasClickAction()).assertCountEquals(1)
    composeTestRule
      .onNodeWithText("Add email")
      .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
  }

  @Test
  fun `the phone row is one selectable radio row`() {
    var selections = 0
    composeTestRule.setContent {
      ClerkMaterialTheme {
        AddMfaSmsRow(
          flag = "🇺🇸",
          regionCode = "US",
          phoneNumber = "+15555550100",
          selected = true,
          onSelected = { selections++ },
        )
      }
    }

    composeTestRule.onAllNodes(isSelectable()).assertCountEquals(1)
    composeTestRule.onNode(isSelectable()).assertIsSelected().performClick()
    assertEquals(1, selections)
  }
}
