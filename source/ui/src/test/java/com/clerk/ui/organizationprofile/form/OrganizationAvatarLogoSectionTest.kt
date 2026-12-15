package com.clerk.ui.organizationprofile.form

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.clerk.ui.theme.ClerkMaterialTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OrganizationAvatarLogoSectionTest {

  @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun `the logo button is a drop-down list that reserves a 48 dp touch target`() {
    showSection(enabled = true)

    composeTestRule
      .onNodeWithText("Upload logo")
      .assertHasClickAction()
      .assertIsEnabled()
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList))
    composeTestRule
      .onNodeWithTag(SECTION_TAG)
      .assertHeightIsAtLeast(AVATAR_HEIGHT_DP.dp + SPACING_DP.dp + 48.dp)
  }

  @Test
  fun `tapping the logo button opens the menu and announces it as expanded`() {
    showSection(enabled = true)
    composeTestRule
      .onNodeWithText("Upload logo")
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))

    composeTestRule.onNodeWithText("Upload logo").performClick()
    composeTestRule.waitForIdle()

    composeTestRule
      .onNodeWithText("Upload logo")
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
  }

  @Test
  fun `a disabled logo button is announced as disabled`() {
    showSection(enabled = false)

    composeTestRule.onNodeWithText("Upload logo").assertIsNotEnabled()
  }

  private fun showSection(enabled: Boolean) {
    composeTestRule.setContent {
      ClerkMaterialTheme {
        Box(modifier = Modifier.wrapContentSize().testTag(SECTION_TAG)) {
          OrganizationAvatarLogoSection(
            logoModel = null,
            isLoading = false,
            canRemoveLogo = false,
            enabled = enabled,
            actions =
              LogoUploadActions(
                onPhotoLibraryClick = {},
                onChooseFileClick = {},
                onRemoveClick = {},
              ),
          )
        }
      }
    }
  }

  private companion object {
    const val SECTION_TAG = "logo-section"
    const val AVATAR_HEIGHT_DP = 80
    const val SPACING_DP = 12
  }
}
