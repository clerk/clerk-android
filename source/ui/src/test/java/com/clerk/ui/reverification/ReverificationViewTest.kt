package com.clerk.ui.reverification

import androidx.activity.ComponentActivity
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import com.clerk.api.Clerk
import com.clerk.api.auth.types.Strategy
import com.clerk.api.biometriccredential.BiometricCredentials
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.Error
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.session.Session
import com.clerk.api.session.SessionVerification
import com.clerk.api.session.startVerification
import com.clerk.api.session.verifyWithPassword
import com.clerk.ui.ClerkTestTags
import com.clerk.ui.navigation.clerkNavigationForwardTransition
import com.clerk.ui.navigation.clerkNavigationPopTransition
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class ReverificationViewTest {
  @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  private val session = mockk<Session>(relaxed = true) { every { id } returns "sess_1" }

  @Before
  fun setUp() {
    mockkObject(Clerk)
    every { Clerk.sessionFlow } returns MutableStateFlow(session)
    every { Clerk.session } returns session
    every { Clerk.prefersPasswordSignIn } returns true
    mockkObject(BiometricCredentials)
    every { BiometricCredentials.currentUserCanReverifyLocally() } returns false
    mockkStatic("com.clerk.ui.navigation.ClerkNavigationTransitionKt")
    every { clerkNavigationForwardTransition() } returns NO_TRANSITION
    every { clerkNavigationPopTransition() } returns NO_TRANSITION
    mockkStatic(
      "com.clerk.api.session.SessionVerificationExtensionsKt",
      "com.clerk.api.session.SessionVerificationConvenienceExtensionsKt",
    )
    coEvery { session.startVerification(any()) } returns
      ClerkResult.success(
        SessionVerification(
          id = "sv_1",
          status = SessionVerification.Status.NEEDS_FIRST_FACTOR,
          supportedFirstFactors = listOf(Factor(strategy = Strategy.Password.value)),
        )
      )
    coEvery { session.verifyWithPassword(any()) } returns
      ClerkResult.apiFailure(
        ClerkErrorResponse(
          errors =
            listOf(
              Error(
                code = "form_password_incorrect",
                message = INCORRECT,
                longMessage = INCORRECT,
              )
            )
        )
      )
  }

  @After
  fun tearDown() {
    unmockkAll()
  }

  @Test
  fun aRejectedPasswordShowsItsErrorOnTheOpenScreen() {
    composeTestRule.setContent {
      ReverificationView(
        level = SessionVerification.Level.FIRST_FACTOR,
        sessionId = "sess_1",
        onVerified = { _, _ -> },
        onClose = {},
      )
    }
    composeTestRule.waitUntilExactlyOneExists(
      hasTestTag(ClerkTestTags.Reverification.password),
      TIMEOUT_MILLIS,
    )

    composeTestRule
      .onNodeWithTag(ClerkTestTags.Reverification.password)
      .performTextInput("Wrong-Password-1")
    composeTestRule.onNodeWithTag(ClerkTestTags.Reverification.continueButton).performClick()

    composeTestRule.waitUntilExactlyOneExists(hasText(INCORRECT), TIMEOUT_MILLIS)
  }

  @Test
  fun theKeyboardActionOnABreachedPasswordStartsTheReset() {
    coEvery { session.startVerification(any()) } returns
      ClerkResult.success(
        SessionVerification(
          id = "sv_1",
          status = SessionVerification.Status.NEEDS_FIRST_FACTOR,
          supportedFirstFactors =
            listOf(
              Factor(strategy = Strategy.Password.value),
              Factor(
                strategy = Strategy.ResetPasswordEmailCode.value,
                safeIdentifier = "sam+clerk_test@clerk.dev",
                emailAddressId = "idn_email",
              ),
            ),
        )
      )
    coEvery { session.verifyWithPassword(any()) } returns
      ClerkResult.apiFailure(
        ClerkErrorResponse(
          errors = listOf(Error(code = "form_password_pwned", message = PWNED, longMessage = PWNED))
        )
      )
    composeTestRule.setContent {
      ReverificationView(
        level = SessionVerification.Level.FIRST_FACTOR,
        sessionId = "sess_1",
        onVerified = { _, _ -> },
        onClose = {},
      )
    }
    composeTestRule.waitUntilExactlyOneExists(
      hasTestTag(ClerkTestTags.Reverification.password),
      TIMEOUT_MILLIS,
    )
    composeTestRule
      .onNodeWithTag(ClerkTestTags.Reverification.password)
      .performTextInput("Pwned-Evidence-0000")
    composeTestRule.onNodeWithTag(ClerkTestTags.Reverification.continueButton).performClick()
    composeTestRule.waitUntilExactlyOneExists(
      hasTestTag(ClerkTestTags.Reverification.resetPasswordButton),
      TIMEOUT_MILLIS,
    )

    composeTestRule.onNodeWithTag(ClerkTestTags.Reverification.password).performImeAction()

    composeTestRule.waitUntilExactlyOneExists(
      hasTestTag(ClerkTestTags.Reverification.newPassword),
      TIMEOUT_MILLIS,
    )
  }

  private companion object {
    const val PWNED = "Password has been found in an online data breach."
    const val INCORRECT = "Password is incorrect. Try again, or use another method."
    const val TIMEOUT_MILLIS = 5_000L
    val NO_TRANSITION = EnterTransition.None togetherWith ExitTransition.None
  }
}
