package com.clerk.ui.reverification

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.clerk.api.auth.types.Strategy
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.Error
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.session.Session
import com.clerk.api.session.SessionVerification
import com.clerk.api.session.fetchToken
import com.clerk.api.session.startVerification
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Before

@OptIn(ExperimentalCoroutinesApi::class)
abstract class ReverificationViewModelTestBase {
  internal val dispatcher = StandardTestDispatcher()
  internal val session = mockk<Session>(relaxed = true) { every { id } returns "sess_1" }
  internal val password = Factor(strategy = Strategy.Password.value)
  internal val email =
    Factor(
      strategy = Strategy.EmailCode.value,
      safeIdentifier = "sam+clerk_test@clerk.dev",
      emailAddressId = "idn_email",
    )
  internal val phone =
    Factor(
      strategy = Strategy.PhoneCode.value,
      safeIdentifier = "+15555550100",
      phoneNumberId = "idn_phone",
    )
  internal val passkey = Factor(strategy = Strategy.Passkey.value)
  internal val resetEmail =
    Factor(strategy = Strategy.ResetPasswordEmailCode.value, emailAddressId = "idn_email")
  internal val totp = Factor(strategy = Strategy.Totp.value)
  internal val formPasswordReset =
    ReverificationResult.PasswordReset("Form-Password-1!", signOutOfOtherSessions = true)
  internal var prefersPassword = false
  internal var biometricCredential = false
  internal val screenStores = mutableMapOf<Pair<ReverificationViewModel, Int>, ViewModelStore>()

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
    mockkStatic(
      "com.clerk.api.session.SessionVerificationExtensionsKt",
      "com.clerk.api.session.SessionVerificationConvenienceExtensionsKt",
      "com.clerk.api.session.SessionKt",
    )
    coEvery { session.fetchToken(any()) } returns ClerkResult.success(mockk(relaxed = true))
  }

  @After
  fun tearDown() {
    screenStores.values.forEach { it.clear() }
    Dispatchers.resetMain()
    unmockkAll()
  }

  internal fun verification(
    status: SessionVerification.Status,
    firstFactors: List<Factor> = listOf(email, password, resetEmail),
    secondFactors: List<Factor> = listOf(totp),
  ) =
    SessionVerification(
      id = "sv_1",
      status = status,
      supportedFirstFactors = firstFactors,
      supportedSecondFactors = secondFactors,
    )

  internal fun failure(code: String, paramName: String? = null) =
    ClerkResult.apiFailure(
      ClerkErrorResponse(
        errors =
          listOf(
            Error(
              message = code,
              longMessage = code,
              code = code,
              meta = paramName?.let { buildJsonObject { put("param_name", it) } },
            )
          )
      )
    )

  internal val sent =
    ClerkResult.success(verification(SessionVerification.Status.NEEDS_FIRST_FACTOR))

  internal val needsSecondFactor =
    ClerkResult.success(verification(SessionVerification.Status.NEEDS_SECOND_FACTOR))

  internal fun startedViewModel(
    start: SessionVerification = verification(SessionVerification.Status.NEEDS_FIRST_FACTOR),
    callerPasswordReset: ReverificationResult.PasswordReset? = null,
  ): ReverificationViewModel {
    coEvery { session.startVerification(any()) } returns ClerkResult.success(start)
    return ReverificationViewModel(
      level = SessionVerification.Level.SECOND_FACTOR,
      sessionId = "sess_1",
      callerPasswordReset = callerPasswordReset,
      currentSession = { session },
      prefersPassword = { prefersPassword },
      hasLocalBiometricCredential = { biometricCredential },
      ioDispatcher = dispatcher,
    )
  }

  internal val ReverificationViewModel.top: ReverificationDestination?
    get() = state.value.backStack.lastOrNull()?.destination

  internal val ReverificationViewModel.topEntryId: Int
    get() = state.value.backStack.last().id

  internal val ReverificationViewModel.destinations: List<ReverificationDestination>
    get() = state.value.backStack.map { it.destination }

  internal fun firstFactor(factor: Factor) =
    ReverificationDestination.FactorEntry(factor, ReverificationStage.FIRST_FACTOR)

  internal fun otherMethods(factor: Factor, stage: ReverificationStage = FIRST) =
    ReverificationDestination.AlternativeMethods(factor, stage)

  internal fun ReverificationViewModel.screen(
    entry: ReverificationEntry = state.value.backStack.last()
  ): ReverificationFactorViewModel {
    val destination = entry.destination as ReverificationDestination.FactorEntry
    val flow = this
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
          ReverificationFactorViewModel(flow, entry.id, destination.factor, destination.stage) as T
      }
    val store = screenStores.getOrPut(this to entry.id) { ViewModelStore() }
    return ViewModelProvider(store, factory)[ReverificationFactorViewModel::class.java]
  }

  internal fun ReverificationViewModel.clearPoppedScreens() {
    val onBackStack = state.value.backStack.map { this to it.id }.toSet()
    screenStores.keys
      .filter { it.first === this && it !in onBackStack }
      .forEach { screenStores.remove(it)?.clear() }
  }

  internal fun ReverificationViewModel.pop() {
    navigateBack()
    clearPoppedScreens()
  }

  internal companion object {
    val FIRST = ReverificationStage.FIRST_FACTOR
    val SECOND = ReverificationStage.SECOND_FACTOR
  }
}
