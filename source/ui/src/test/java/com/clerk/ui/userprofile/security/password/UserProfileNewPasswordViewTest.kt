package com.clerk.ui.userprofile.security.password

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.viewmodel.compose.viewModel
import com.clerk.api.Clerk
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.user.User
import com.clerk.api.user.updatePassword
import com.clerk.ui.theme.ClerkMaterialTheme
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlin.test.assertEquals
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UserProfileNewPasswordViewTest {

  @get:Rule val composeTestRule = createComposeRule()

  @Before
  fun setUp() {
    val user = mockk<User>()
    mockkObject(Clerk)
    every { Clerk.user } returns user
    mockkStatic("com.clerk.api.user.UserKt")
    coEvery { user.updatePassword(any()) } returns ClerkResult.success(user)
  }

  @After
  fun tearDown() {
    unmockkAll()
  }

  @Test
  fun reopeningAfterASuccessfulChange_staysOpen() {
    var isOpen by mutableStateOf(true)
    var passwordChanges = 0
    lateinit var viewModel: UserProfileChangePasswordViewModel

    composeTestRule.setContent {
      viewModel = viewModel()
      ClerkMaterialTheme {
        if (isOpen) {
          UserProfileNewPasswordView(
            currentPassword = "old",
            passwordAction = PasswordAction.Reset,
            onPasswordChanged = {
              passwordChanges++
              isOpen = false
            },
            onError = {},
            onDismiss = { isOpen = false },
          )
        }
      }
    }
    composeTestRule.runOnIdle { viewModel.resetPassword("old", "new", false) }
    composeTestRule.waitForIdle()
    assertEquals(1, passwordChanges)

    composeTestRule.runOnIdle { isOpen = true }
    composeTestRule.waitForIdle()

    assertEquals(1, passwordChanges)
    composeTestRule.onNodeWithText("Confirm password").assertExists()
  }
}
