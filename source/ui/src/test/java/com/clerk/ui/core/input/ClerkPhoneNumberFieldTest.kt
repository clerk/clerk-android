package com.clerk.ui.core.input

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ClerkPhoneNumberFieldTest {

  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun countrySelectorIsAnnouncedAsADropdownWithItsState() {
    composeTestRule.setContent { ClerkPhoneNumberField(value = "", onValueChange = {}) }

    val selector = composeTestRule.onNode(hasRole(Role.DropdownList))
    selector.assert(hasStateDescription("Collapsed"))

    selector.performClick()

    selector.assert(hasStateDescription("Expanded"))
  }

  private fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

  private fun hasStateDescription(description: String) =
    SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, description)
}
