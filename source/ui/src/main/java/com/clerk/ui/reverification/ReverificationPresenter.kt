package com.clerk.ui.reverification

import android.app.Activity
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.clerk.api.Clerk
import com.clerk.api.session.SessionVerification
import com.clerk.ui.core.log.ClerkLog
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ReverificationRequest(
  val id: String,
  val level: SessionVerification.Level,
  val identity: SignedInIdentity,
  val callerPasswordReset: ReverificationResult.PasswordReset? = null,
) {
  internal val outcome = CompletableDeferred<ReverificationOutcome>()
  internal var waiters = 0
  internal var launch: Job? = null

  val isFinished: Boolean
    get() = outcome.isCompleted

  suspend fun awaitEnd() {
    outcome.join()
  }
}

internal fun interface ReverificationDisplay {
  suspend fun show(request: ReverificationRequest): Boolean
}

internal class ReverificationPresenter(
  private val display: ReverificationDisplay,
  private val launchScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
  private val currentIdentity: () -> SignedInIdentity = ::currentSignedInIdentity,
) {
  private val lock = Any()
  private var active: ReverificationRequest? = null

  fun request(id: String): ReverificationRequest? =
    synchronized(lock) { active?.takeIf { it.id == id } }

  suspend fun present(
    level: SessionVerification.Level,
    identity: SignedInIdentity,
    callerPasswordReset: ReverificationResult.PasswordReset? = null,
  ): ReverificationOutcome {
    var step = nextStep(level, identity, callerPasswordReset)
    while (step is Step.Wait) {
      step.request.awaitEnd()
      if (currentIdentity() != identity) return ReverificationOutcome.Cancelled
      step = nextStep(level, identity, callerPasswordReset)
    }
    if (step is Step.Show) launch(step.request)
    return awaitOutcome(step.request)
  }

  fun complete(
    request: ReverificationRequest,
    verifiedSessionId: String?,
    result: ReverificationResult = ReverificationResult(),
  ) {
    val outcome =
      if (request.identity.sessionId == verifiedSessionId) {
        ReverificationOutcome.Verified(result)
      } else {
        ReverificationOutcome.Cancelled
      }
    end(request, outcome)
  }

  fun dismiss(request: ReverificationRequest) {
    end(request, ReverificationOutcome.Cancelled)
  }

  private fun nextStep(
    level: SessionVerification.Level,
    identity: SignedInIdentity,
    callerPasswordReset: ReverificationResult.PasswordReset?,
  ): Step =
    synchronized(lock) {
      val current = active
      when {
        current == null ->
          ReverificationRequest(
              UUID.randomUUID().toString(),
              level,
              identity,
              callerPasswordReset,
            )
            .also {
              it.waiters = 1
              active = it
            }
            .let(Step::Show)
        current.identity == identity && current.level.covers(level) -> {
          current.waiters += 1
          Step.Join(current)
        }
        else -> Step.Wait(current)
      }
    }

  private fun launch(request: ReverificationRequest) {
    val launch =
      launchScope.launch(start = CoroutineStart.LAZY) {
        val shown =
          try {
            display.show(request)
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            ClerkLog.w("Couldn't show the reverification screen: ${e.message}")
            false
          }
        if (!shown) end(request, ReverificationOutcome.NotPresented)
      }
    val started =
      synchronized(lock) {
        if (request.isFinished) {
          false
        } else {
          request.launch = launch
          true
        }
      }
    if (started) launch.start() else launch.cancel()
  }

  private suspend fun awaitOutcome(request: ReverificationRequest): ReverificationOutcome =
    try {
      request.outcome.await()
    } finally {
      val abandoned =
        synchronized(lock) {
          request.waiters -= 1
          (request.waiters == 0 && !request.isFinished).also {
            if (it && active === request) active = null
          }
        }
      if (abandoned) end(request, ReverificationOutcome.Cancelled)
    }

  private fun end(request: ReverificationRequest, outcome: ReverificationOutcome) {
    val launch =
      synchronized(lock) {
        if (active === request) active = null
        request.outcome.complete(outcome)
        request.launch
      }
    launch?.cancel()
  }

  private sealed interface Step {
    val request: ReverificationRequest

    data class Show(override val request: ReverificationRequest) : Step

    data class Join(override val request: ReverificationRequest) : Step

    data class Wait(override val request: ReverificationRequest) : Step
  }

  companion object {
    val shared = ReverificationPresenter(ActivityReverificationDisplay)
  }
}

internal object ActivityReverificationDisplay : ReverificationDisplay {
  override suspend fun show(request: ReverificationRequest): Boolean =
    withContext(Dispatchers.Main.immediate) {
      if (request.isFinished) return@withContext false
      val activity =
        Clerk.foregroundActivity?.takeIf { it.canLaunchReverification }
          ?: return@withContext false.also {
            ClerkLog.w("Couldn't show the reverification screen: the app shows no activity.")
          }
      activity.startActivity(
        ReverificationActivity.intent(activity, request.id, secure = activity.isSecure)
      )
      true
    }
}

private val Activity.isSecure: Boolean
  get() = window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE) != 0

internal val Activity.canLaunchReverification: Boolean
  get() = !isDestroyed && (this is ReverificationActivity || (!isFinishing && isResumed))

private val Activity.isResumed: Boolean
  get() =
    (this as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) ?: true

private fun SessionVerification.Level.covers(level: SessionVerification.Level): Boolean =
  this == level || this == SessionVerification.Level.MULTI_FACTOR
