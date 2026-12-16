package com.clerk.ui.reverification

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

internal class ReverificationActivity : ComponentActivity() {
  private var request: ReverificationRequest? = null
  private var verified: Verified? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (intent.getBooleanExtra(EXTRA_SECURE, false)) {
      window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    val request =
      intent.getStringExtra(EXTRA_REQUEST_ID)?.let(ReverificationPresenter.shared::request)
    if (request == null || request.isFinished) {
      finish()
      return
    }
    this.request = request
    enableEdgeToEdge()
    lifecycleScope.launch {
      request.awaitEnd()
      finish()
    }
    setContent {
      ReverificationView(
        level = request.level,
        sessionId = request.identity.sessionId,
        signOutOfOtherSessions = request.signOutOfOtherSessionsOnReset,
        onVerified = ::onVerified,
        onClose = ::finish,
      )
    }
  }

  internal fun onVerified(sessionId: String, result: ReverificationResult) {
    if (request == null || verified != null) return
    val handoff = HostResumed(this, ::deliverVerified)
    verified = Verified(sessionId, result, handoff)
    application.registerActivityLifecycleCallbacks(handoff)
    finish()
  }

  private fun deliverVerified() {
    val verified = verified ?: return
    application.unregisterActivityLifecycleCallbacks(verified.handoff)
    request?.let {
      ReverificationPresenter.shared.complete(it, verified.sessionId, verified.result)
    }
  }

  override fun finish() {
    if (verified == null) request?.let(ReverificationPresenter.shared::dismiss)
    super.finish()
  }

  override fun onDestroy() {
    if (isFinishing) {
      if (verified != null) deliverVerified()
      else request?.let(ReverificationPresenter.shared::dismiss)
    }
    super.onDestroy()
  }

  private class Verified(
    val sessionId: String,
    val result: ReverificationResult,
    val handoff: HostResumed,
  )

  private class HostResumed(
    private val screen: ReverificationActivity,
    private val onResumed: () -> Unit,
  ) : Application.ActivityLifecycleCallbacks {
    override fun onActivityResumed(activity: Activity) {
      if (activity !== screen) onResumed()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityStarted(activity: Activity) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit
  }

  companion object {
    private const val EXTRA_REQUEST_ID = "com.clerk.ui.reverification.REQUEST_ID"
    private const val EXTRA_SECURE = "com.clerk.ui.reverification.SECURE"

    fun intent(context: Context, requestId: String, secure: Boolean = false): Intent =
      Intent(context, ReverificationActivity::class.java)
        .putExtra(EXTRA_REQUEST_ID, requestId)
        .putExtra(EXTRA_SECURE, secure)
  }
}
