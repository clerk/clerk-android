package com.clerk.ui.organizationprofile.invite

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.clerk.api.organizations.Role
import com.clerk.ui.theme.ClerkMaterialTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OrganizationInviteMembersRoleDropdownTest {

  @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun `the role trigger is a drop-down list that reserves a 48 dp touch target`() {
    showRoleSelector()

    composeTestRule
      .onNodeWithText("Member")
      .assertHasClickAction()
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, SemanticsRole.DropdownList))
    composeTestRule.onNodeWithTag(SELECTOR_TAG).assertHeightIsAtLeast(48.dp)
  }

  @Test
  fun `tapping the role trigger opens the role menu and announces it as expanded`() {
    showRoleSelector()
    composeTestRule
      .onNodeWithText("Member")
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))

    composeTestRule.onNodeWithText("Member").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Admin").assertExists()
    composeTestRule
      .onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, SemanticsRole.DropdownList))
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
  }

  private fun showRoleSelector() {
    composeTestRule.setContent {
      ClerkMaterialTheme {
        Box(modifier = Modifier.wrapContentSize().testTag(SELECTOR_TAG)) {
          RoleSelector(
            roles = listOf(role("org:member", "Member"), role("org:admin", "Admin")),
            selectedRoleKey = "org:member",
            isLoading = false,
            onSelectRole = {},
          )
        }
      }
    }
  }

  private fun role(key: String, name: String): Role =
    Role(id = key, key = key, name = name, permissions = emptyList(), createdAt = 1, updatedAt = 1)

  private companion object {
    const val SELECTOR_TAG = "role-selector"
  }
}
