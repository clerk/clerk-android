package com.clerk.ui.userprofile.account

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.clerk.api.Clerk
import com.clerk.api.auth.Auth
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.Error
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.ui.R
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class UserProfileAccountSwitcherSheetTest {

  @get:Rule val composeTestRule = createComposeRule()

  private lateinit var auth: Auth

  @Before
  fun setup() {
    auth = mockk()
    mockkObject(Clerk)
    every { Clerk.auth } returns auth
  }

  @After
  fun tearDown() {
    unmockkAll()
  }

  @Test
  fun `a failed sign-out of all accounts does not show an error once the user is signed out`() {
    var signedIn = true
    var dismissed = false
    every { Clerk.isSignedIn } answers { signedIn }
    coEvery { auth.signOut() } coAnswers
      {
        signedIn = false
        networkError()
      }

    showSheet(onDismissRequest = { dismissed = true })
    clickSignOutOfAllAccounts()

    assertTrue(dismissed)
    composeTestRule.onNodeWithText("Network error").assertDoesNotExist()
  }

  @Test
  fun `a failed sign-out of all accounts shows an error while the user is still signed in`() {
    var dismissed = false
    every { Clerk.isSignedIn } returns true
    coEvery { auth.signOut() } returns networkError()

    showSheet(onDismissRequest = { dismissed = true })
    clickSignOutOfAllAccounts()

    assertFalse(dismissed)
    composeTestRule.onNodeWithText("Network error").assertIsDisplayed()
  }

  private fun showSheet(onDismissRequest: () -> Unit) {
    composeTestRule.setContent {
      UserProfileAccountSwitcherSheet(onDismissRequest = onDismissRequest, onAddAccount = {})
    }
  }

  private fun clickSignOutOfAllAccounts() {
    val label = RuntimeEnvironment.getApplication().getString(R.string.sign_out_of_all_accounts)
    composeTestRule.onNodeWithText(label).performClick()
    composeTestRule.waitForIdle()
  }

  private fun networkError(): ClerkResult<Unit, ClerkErrorResponse> =
    ClerkResult.Failure(ClerkErrorResponse(errors = listOf(Error(longMessage = "Network error"))))
}
