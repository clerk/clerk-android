package com.clerk.ui.reverification

import android.app.Activity
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import com.clerk.api.Clerk
import com.clerk.api.biometriccredential.BiometricCredentialAvailability
import com.clerk.api.biometriccredential.BiometricCredentials
import com.clerk.api.network.model.client.Client
import com.clerk.api.session.Session
import com.clerk.api.session.SessionVerification
import com.clerk.api.session.startVerification
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
class ReverificationActivityTest {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
  private val hostController = Robolectric.buildActivity(Activity::class.java).setup()
  private val host = hostController.get()
  private val sessions = MutableStateFlow<Session?>(null)
  private var foreground: Activity = host

  @Before
  fun setUp() {
    ShadowChoreographer.setPaused(true)
    mockkObject(Clerk)
    every { Clerk.foregroundActivity } answers { foreground }
    every { Clerk.sessionFlow } returns sessions
    every { Clerk.session } answers { sessions.value }
    every { Clerk.clientFlow } returns
      MutableStateFlow(mockk<Client>(relaxed = true) { every { id } returns "client_1" })
    every { Clerk.isInitialized } returns MutableStateFlow(true)
    mockkObject(BiometricCredentials)
    every { BiometricCredentials.currentUserLocalAvailability() } returns
      BiometricCredentialAvailability.Unavailable(
        BiometricCredentialAvailability.UnavailableReason.NO_LOCAL_CREDENTIAL
      )
    mockkStatic("com.clerk.api.session.SessionVerificationExtensionsKt")
    coEvery { any<Session>().startVerification(any()) } coAnswers { awaitCancellation() }
  }

  @After
  fun tearDown() {
    scope.cancel()
    ShadowLooper.idleMainLooper()
    unmockkAll()
  }

  private fun present(
    sessionId: String = "sess_1",
    level: SessionVerification.Level = SessionVerification.Level.SECOND_FACTOR,
  ): Deferred<ReverificationOutcome> =
    scope
      .async {
        ReverificationPresenter.shared.present(
          level,
          SignedInIdentity(clientId = "client_1", sessionId = sessionId),
        )
      }
      .also { ShadowLooper.idleMainLooper() }

  private fun launchStartedScreen(): ReverificationActivity = launchStartedScreenController().get()

  private fun launchStartedScreenController() =
    shadowOf(host).nextStartedActivity.let { intent ->
      assertEquals(ReverificationActivity::class.java.name, intent.component?.className)
      Robolectric.buildActivity(ReverificationActivity::class.java, intent).setup()
    }

  @Test
  fun aVerifiedScreenReportsVerifiedOnceTheHostIsBackInFront() {
    sessions.value = mockk(relaxed = true) { every { id } returns "sess_1" }
    val outcome = present()
    val screen = launchStartedScreen()
    hostController.pause()

    screen.onVerified("sess_1", ReverificationResult())
    ShadowLooper.idleMainLooper()

    assertTrue(screen.isFinishing)
    assertFalse(outcome.isCompleted)
    hostController.resume()
    ShadowLooper.idleMainLooper()
    assertEquals(ReverificationOutcome.Verified(), outcome.getCompleted())
  }

  @Test
  fun aVerifiedScreenReportsVerifiedWhenItIsDestroyedBeforeAnyHostIsBack() {
    sessions.value = mockk(relaxed = true) { every { id } returns "sess_1" }
    val outcome = present()
    val controller = launchStartedScreenController()
    hostController.pause()

    controller.get().onVerified("sess_1", ReverificationResult())
    ShadowLooper.idleMainLooper()
    assertFalse(outcome.isCompleted)
    controller.pause().stop().destroy()
    ShadowLooper.idleMainLooper()

    assertEquals(ReverificationOutcome.Verified(), outcome.getCompleted())
  }

  @Test
  fun aHostThatIsNotInFrontCannotOpenTheScreen() {
    foreground = Robolectric.buildActivity(ComponentActivity::class.java).setup().pause().get()

    val outcome = present()

    assertEquals(ReverificationOutcome.NotPresented, outcome.getCompleted())
  }

  @Test
  fun aRequestThatAlreadyEndedOpensNoScreen() {
    val request =
      ReverificationRequest(
          "ended",
          SessionVerification.Level.SECOND_FACTOR,
          SignedInIdentity(clientId = "client_1", sessionId = "sess_1"),
        )
        .also { it.outcome.complete(ReverificationOutcome.Cancelled) }

    val shown = runBlocking { ActivityReverificationDisplay.show(request) }

    assertFalse(shown)
    assertNull(shadowOf(host).nextStartedActivity)
  }

  @Test
  fun aScreenWithoutAPendingRequestCloses() {
    val intent =
      ReverificationActivity.intent(ApplicationProvider.getApplicationContext(), "missing")
    val activity = Robolectric.buildActivity(ReverificationActivity::class.java, intent).setup()

    assertTrue(activity.get().isFinishing)
  }

  @Test
  fun aScreenForASessionThatIsNoLongerSignedInClosesAsCancelled() {
    val outcome = present()
    val controller =
      Robolectric.buildActivity(
          ReverificationActivity::class.java,
          shadowOf(host).nextStartedActivity,
        )
        .setup()
    ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)

    assertTrue(controller.get().isFinishing)
    assertEquals(ReverificationOutcome.Cancelled, outcome.getCompleted())
    controller.pause().stop().destroy()
  }

  @Test
  fun closingTheScreenEndsTheRequestAsCancelled() {
    sessions.value = mockk(relaxed = true) { every { id } returns "sess_1" }
    val outcome = present()
    val controller =
      Robolectric.buildActivity(
          ReverificationActivity::class.java,
          shadowOf(host).nextStartedActivity,
        )
        .setup()
    assertFalse(controller.get().isFinishing)

    controller.get().onBackPressedDispatcher.onBackPressed()
    ShadowLooper.idleMainLooper()

    assertTrue(controller.get().isFinishing)
    controller.pause().stop().destroy()
    ShadowLooper.idleMainLooper()

    assertEquals(ReverificationOutcome.Cancelled, outcome.getCompleted())
  }

  @Test
  fun aRequestThatEndsElsewhereClosesTheScreen() {
    sessions.value = mockk(relaxed = true) { every { id } returns "sess_1" }
    val outcome = present()
    val activity = launchStartedScreen()
    assertFalse(activity.isFinishing)

    outcome.cancel()
    ShadowLooper.idleMainLooper()

    assertTrue(activity.isFinishing)
  }

  @Test
  fun aCallerWaitingAtAnotherLevelOpensItsScreenOverTheClosingOne() {
    sessions.value = mockk(relaxed = true) { every { id } returns "sess_1" }
    val first = present()
    val closing = launchStartedScreen()
    foreground = closing
    present(level = SessionVerification.Level.MULTI_FACTOR)

    closing.finish()
    ShadowLooper.idleMainLooper()

    assertEquals(ReverificationOutcome.Cancelled, first.getCompleted())
    assertEquals(
      ReverificationActivity::class.java.name,
      shadowOf(closing).nextStartedActivity?.component?.className,
    )
  }

  @Test
  fun aSecureHostOpensASecureScreen() {
    sessions.value = mockk(relaxed = true) { every { id } returns "sess_1" }
    host.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    present()

    val screen = launchStartedScreen()

    assertTrue(screen.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
  }

  @Test
  fun aHostWithoutScreenshotProtectionOpensAnUnprotectedScreen() {
    sessions.value = mockk(relaxed = true) { every { id } returns "sess_1" }
    present()

    val screen = launchStartedScreen()

    assertEquals(0, screen.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
  }

  @Test
  fun anActivityThatRefusesTheLaunchReturnsNotPresented() {
    foreground =
      mockk(relaxed = true) {
        every { isFinishing } returns false
        every { isDestroyed } returns false
        every { startActivity(any()) } throws SecurityException("Not allowed")
      }

    val outcome = present()

    assertEquals(ReverificationOutcome.NotPresented, outcome.getCompleted())
  }
}
