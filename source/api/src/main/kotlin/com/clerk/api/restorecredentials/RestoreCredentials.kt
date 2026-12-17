package com.clerk.api.restorecredentials

import android.os.Build
import androidx.annotation.RestrictTo
import androidx.annotation.VisibleForTesting
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CreateRestoreCredentialRequest
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetRestoreCredentialOption
import androidx.credentials.RestoreCredential
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.restorecredential.E2eeUnavailableException
import com.clerk.api.Clerk
import com.clerk.api.auth.reportingFailures
import com.clerk.api.auth.types.Strategy
import com.clerk.api.auth.withoutAuthErrorReporting
import com.clerk.api.credentials.CredentialFlowException
import com.clerk.api.credentials.classifyCreateCredentialFailure
import com.clerk.api.credentials.classifyGetCredentialFailure
import com.clerk.api.log.ClerkLogger
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.errorMessage
import com.clerk.api.passkeys.Passkey
import com.clerk.api.signin.SignIn
import com.clerk.api.signin.attemptFirstFactor
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The main entry point for Google Play Restore Credentials operations.
 *
 * Access via [Clerk.restoreCredentials]. Restore credentials use Android Credential Manager to
 * create a system-managed restore key for the current user and silently redeem that key after the
 * app is transferred to a new Android device.
 */
@Suppress("ReturnCount", "TooManyFunctions")
public object RestoreCredentials {

  internal const val PASSKEY_NAME = "Android restore key"

  /** How long the watcher waits before each check of one user snapshot, the first included. */
  @VisibleForTesting
  internal val DEVICE_KEY_CHECK_DELAYS: List<Duration> =
    listOf(Duration.ZERO, 30.seconds, 2.minutes, 10.minutes)

  @VisibleForTesting
  internal var credentialManager: RestoreCredentialManager = RestoreCredentialManagerImpl()

  private val creationMutex = Mutex()

  @Volatile private var creation: CreationAttempt? = null

  private val restoreSignInsCompleted = MutableStateFlow(0)

  /**
   * Creates a restore credential for the current signed-in user.
   *
   * Cloud backup is attempted by default. If the device does not have end-to-end encrypted backup
   * available, creation is retried automatically with device-to-device restore support only.
   *
   * Android keeps one restore credential per app on a device, so this replaces any restore
   * credential the device already holds, and the device's restore credential belongs to the user
   * who most recently created one. The new passkey is named "Android restore key" so users can
   * recognize it in their profile. When the restore credential this device created before belongs
   * to the same user, its passkey is deleted from their account. A previous restore credential that
   * belongs to a different user cannot be deleted from this session and stays on that user's
   * account.
   *
   * @param isCloudBackupEnabled Whether Google Password Manager should back up the restore key to
   *   the cloud when end-to-end encrypted backup is available. A restore key that replaces this one
   *   after Clerk stops it uses the same setting.
   */
  public suspend fun create(
    isCloudBackupEnabled: Boolean = true
  ): ClerkResult<Unit, ClerkErrorResponse> = singleFlight {
    createRecordingOwner(isCloudBackupEnabled)
  }

  /**
   * Creates a restore credential for the current signed-in user unless this device already holds
   * one for them.
   *
   * Every [create] registers a new passkey on the user's account, so this skips users who already
   * hold this device's restore credential, from [create] or from signing in with it, until [clear]
   * removes it. When the passkey that restore credential signs in with is no longer on the user's
   * account, because it was deleted or because Clerk revoked it when its sessions signed out, a new
   * one is created in its place. It also skips instances where passkeys are not a first factor,
   * because the restore credential could not sign anyone in there, and devices where this install
   * cannot record the restore credential it created.
   */
  @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
  public suspend fun createIfMissing(): ClerkResult<Unit, ClerkErrorResponse> = singleFlight {
    createForSignedInUserIfMissing()
  }

  /**
   * Silently signs in with a restore credential transferred by Android device setup.
   *
   * This method does not display credential-selection UI. When no restore credential is available,
   * it returns a credential-flow failure so the host app can continue with its normal sign-in UI.
   */
  public suspend fun signIn(): ClerkResult<SignIn, ClerkErrorResponse> =
    Clerk.auth.reportingFailures { signInWithRestoreCredential() }

  /**
   * Signs in with the restore credential the way [signIn] does, but only on the first launch after
   * the app is installed or restored onto a device, and without emitting
   * [com.clerk.api.auth.AuthEvent.Error] when it fails.
   *
   * After this install has signed in with its restore credential, or learned that it has none, it
   * returns a failure without contacting Clerk or Credential Manager. A session that ended without
   * going through this SDK therefore cannot be silently restored on the same install.
   */
  @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
  public suspend fun signInOnFirstLaunch(): ClerkResult<SignIn, ClerkErrorResponse> {
    if (RestoreCredentialStore.read().signInAttempted) {
      return ClerkResult.unknownFailure(
        IllegalStateException("This install already tried its restore credential.")
      )
    }
    return withoutAuthErrorReporting { signInWithRestoreCredential() }
  }

  private suspend fun signInWithRestoreCredential(): ClerkResult<SignIn, ClerkErrorResponse> {
    if (!isSupportedAndroidVersion) return unsupportedPlatformFailure()
    if (Clerk.activeSession != null) {
      return ClerkResult.unknownFailure(
        IllegalStateException("Restore credential sign-in requires a signed-out client.")
      )
    }
    val context =
      Clerk.applicationContext?.get()
        ?: return ClerkResult.unknownFailure(
          IllegalStateException("Clerk must be initialized before restore credential sign-in.")
        )

    val signIn =
      when (
        val createResult =
          ClerkApi.signIn.createSignIn(
            mapOf("strategy" to Strategy.Passkey.value, "locale" to Clerk.locale.value.orEmpty())
          )
      ) {
        is ClerkResult.Success -> createResult.value
        is ClerkResult.Failure -> return createResult
      }

    val nonce =
      signIn.firstFactorVerification?.nonce?.takeIf { it.isNotBlank() }
        ?: return ClerkResult.unknownFailure(
            IllegalStateException("Restore credential sign-in did not return a challenge.")
          )
          .also { clearSignInAttempt(signIn) }

    return attemptWithRestoreCredential(context, signIn, nonce)
  }

  /**
   * Deletes the app's restore credential from this device and its cloud backup.
   *
   * A restore credential creation that is still running is cancelled first, so it cannot store a
   * restore credential after this returns.
   */
  public suspend fun clear(): ClerkResult<Unit, ClerkErrorResponse> {
    creation?.cancelForSignOut()
    return creationMutex.withLock { clearDeviceKey() }
  }

  internal suspend fun clearSilently() {
    if (clear() is ClerkResult.Failure) {
      ClerkLogger.w("Restore credential cleanup did not complete.")
    }
  }

  /**
   * Clears the restore credential after one session signed out, unless sessions remain and the
   * device key is recorded as belonging to a known user other than [signedOutUserId]. An unknown
   * owner or an unknown signed-out user is cleared as before. A creation still in flight is
   * cancelled first, so one that verified for the signed-out user cannot finish after the decision.
   */
  internal suspend fun clearSilentlyAfterSessionSignOut(signedOutUserId: String?) {
    creation?.cancelForSignOut()
    val anotherUserOwnsDeviceKey = creationMutex.withLock {
      val ownerId = RestoreCredentialStore.read().deviceKeyUserId
      val sessionsRemain = Clerk.clientOrNull?.sessions.orEmpty().isNotEmpty()
      sessionsRemain && ownerId != null && signedOutUserId != null && ownerId != signedOutUserId
    }
    if (anotherUserOwnsDeviceKey) {
      ClerkLogger.d("Keeping the restore credential: it belongs to a user who is still signed in.")
      return
    }
    clearSilently()
  }

  internal fun onSignInCompleted(signIn: SignIn) {
    val createdSessionId = signIn.createdSessionId ?: return
    if (RestoreCredentialStore.read().pendingSignInId != signIn.id) return
    RestoreCredentialStore.update { state ->
      if (state.pendingSignInId != signIn.id) {
        state
      } else {
        state.copy(pendingSignInId = null, restoredSessionId = createdSessionId)
      }
    }
    restoreSignInsCompleted.update { it + 1 }
  }

  private suspend fun singleFlight(
    create: suspend () -> ClerkResult<Unit, ClerkErrorResponse>
  ): ClerkResult<Unit, ClerkErrorResponse> = creationMutex.withLock {
    coroutineScope {
      val attempt = CreationAttempt(async(start = CoroutineStart.LAZY) { create() })
      creation = attempt
      try {
        attempt.deferred.await()
      } catch (e: CancellationException) {
        if (!attempt.cancelledForSignOut) throw e
        ensureActive()
        ClerkLogger.d("Restore credential creation stopped for sign-out.")
        ClerkResult.unknownFailure(e)
      } finally {
        creation = null
      }
    }
  }

  /**
   * Replaces this device's restore credential once Clerk stops it, while its user stays signed in.
   *
   * Collects [Clerk.userFlow] until cancelled. A sign-out elsewhere, such as on the phone the
   * restore credential came from, can stop it without this device signing out or going through
   * sign-in again, so each new snapshot of the signed-in user is checked for the passkey the
   * restore credential signs in with. Only a device that already holds a restore credential for
   * that user, or that just signed in with one, is checked, so an app that never created one is
   * left alone. A check that fails is tried again after [DEVICE_KEY_CHECK_DELAYS] until a newer
   * snapshot arrives.
   */
  internal suspend fun replaceDeviceKeyWhenItStops() {
    combine(
        Clerk.userFlow.map { user -> user?.let { it.id to it.passkeys } }.distinctUntilChanged(),
        restoreSignInsCompleted,
      ) { snapshot, _ ->
        snapshot
      }
      .collectLatest { snapshot ->
        val (userId, passkeys) = snapshot ?: return@collectLatest
        for (wait in DEVICE_KEY_CHECK_DELAYS) {
          delay(wait)
          if (checkDeviceKey(userId, passkeys)) return@collectLatest
        }
      }
  }

  /** Returns whether [passkeys] of [userId] need no further check. */
  private suspend fun checkDeviceKey(userId: String, passkeys: List<Passkey>): Boolean =
    try {
      if (!deviceKeyNeedsCheck(userId, passkeys)) {
        true
      } else {
        val result =
          withContext(NonCancellable) {
            singleFlight { createForSignedInUserIfMissing(replaceOnly = true) }
          }
        if (result is ClerkResult.Failure) {
          ClerkLogger.w("Restore credential check did not complete: ${result.errorMessage}")
        }
        result is ClerkResult.Success
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      // The watcher runs for the life of the app; one failed check must not stop it.
      ClerkLogger.w("Restore credential check failed: ${e.message}")
      false
    }

  private fun deviceKeyNeedsCheck(userId: String, passkeys: List<Passkey>): Boolean {
    val state = RestoreCredentialStore.read()
    val signedInWithDeviceKey =
      state.restoredSessionId != null && state.restoredSessionId == Clerk.session?.id
    if (state.deviceKeyUserId == null) return signedInWithDeviceKey
    if (state.deviceKeyUserId != userId) return false
    val passkeyId = recordedPasskeyId(state, userId) ?: return signedInWithDeviceKey
    return passkeys.none { it.id == passkeyId }
  }

  private fun recordedPasskeyId(state: RestoreCredentialState, userId: String): String? =
    state.deviceKeyPasskeyId ?: state.createdPasskey?.takeIf { it.userId == userId }?.passkeyId

  /**
   * @param replaceOnly Only replace a restore credential this device holds for the signed-in user
   *   and that Clerk stopped; never create one for a user who does not hold it.
   */
  private suspend fun createForSignedInUserIfMissing(
    replaceOnly: Boolean = false
  ): ClerkResult<Unit, ClerkErrorResponse> {
    if (!Clerk.passkeyFirstFactorIsEnabled) {
      ClerkLogger.d("Skipping restore credential creation: passkeys are not a first factor.")
      return ClerkResult.success(Unit)
    }
    val userId = signedInUserId() ?: return signedOutCreationFailure()
    val state = RestoreCredentialStore.read()
    val sessionId = Clerk.session?.id
    if (sessionId != null && sessionId == state.restoredSessionId) {
      recordRestoredPasskey(userId)
      ClerkLogger.d(
        "Skipping restore credential creation: this session used the restore credential."
      )
      return ClerkResult.success(Unit)
    }
    if (userId != state.deviceKeyUserId) {
      if (replaceOnly) return ClerkResult.success(Unit)
      return createRecordingOwner(isCloudBackupEnabled = true)
    }
    val passkeyId = recordedPasskeyId(state, userId)
    if (passkeyId == null || Clerk.user?.passkeys.orEmpty().any { it.id == passkeyId }) {
      ClerkLogger.d("Skipping restore credential creation: this device already has one.")
      return ClerkResult.success(Unit)
    }
    when (val stillHeld = userStillHoldsPasskey(userId, passkeyId)) {
      is ClerkResult.Failure -> return stillHeld
      is ClerkResult.Success ->
        if (stillHeld.value) {
          ClerkLogger.d("Skipping restore credential creation: this device already has one.")
          return ClerkResult.success(Unit)
        }
    }
    if (!RestoreCredentialStore.update { it }) {
      ClerkLogger.w(
        "Skipping restore credential replacement: this device cannot record the new one, so it " +
          "would replace it again on every check."
      )
      return stateNotSavedFailure()
    }
    ClerkLogger.d("Replacing the restore credential: its passkey is gone from the account.")
    return createForSignedInUser(
      isCloudBackupEnabled = state.deviceKeyCloudBackupEnabled ?: true,
      replacing = StoppedDeviceKey(userId = userId, passkeyId = passkeyId),
    )
  }

  /**
   * A restore credential of [userId] whose passkey Clerk stopped. Replacing it keeps the owner
   * recorded throughout: the stopped key protects nothing, and a replacement that fails must leave
   * the device marked for the next check.
   */
  private data class StoppedDeviceKey(val userId: String, val passkeyId: String)

  /**
   * Records that the signed-in user owns the restore credential this session signed in with, and
   * which passkey it is once that can be told. Until then the session stays marked as restored, so
   * a later check with fresher user data tries again.
   */
  private fun recordRestoredPasskey(userId: String) {
    val usedPasskeyId = mostRecentlyUsedRestorePasskeyId()
    RestoreCredentialStore.update {
      if (usedPasskeyId == null) {
        it.copy(deviceKeyUserId = userId)
      } else {
        it.copy(
          deviceKeyUserId = userId,
          deviceKeyPasskeyId = usedPasskeyId,
          restoredSessionId = null,
        )
      }
    }
  }

  /**
   * The passkey that signed this session in with the restore credential. Clerk does not say which
   * passkey verified a sign-in, but it marks the passkey used. Only passkeys named as restore
   * credentials count, so a regular passkey used for a second factor right after is not mistaken
   * for it, unless the user has none by that name, such as after renaming it. A wrong guess only
   * delays noticing that the restore credential stopped working; it is never deleted on the
   * strength of this guess.
   */
  private fun mostRecentlyUsedRestorePasskeyId(): String? {
    val passkeys = Clerk.user?.passkeys.orEmpty()
    return passkeys
      .filter { it.name == PASSKEY_NAME }
      .ifEmpty { passkeys }
      .mapNotNull { passkey -> passkey.lastUsedAt?.let { passkey.id to it } }
      .maxByOrNull { (_, lastUsedAt) -> lastUsedAt }
      ?.first
  }

  /**
   * Asks Clerk whether [userId] still has [passkeyId]. The user held in memory can lag behind a
   * passkey this device just registered, so a passkey missing from it is checked again before the
   * restore credential is replaced. Clerk leaves a revoked restore key out of the user's passkeys,
   * so a missing passkey means the restore credential can no longer sign in. An answer about
   * another user, from a session change while the request ran, is a failure.
   */
  private suspend fun userStillHoldsPasskey(
    userId: String,
    passkeyId: String,
  ): ClerkResult<Boolean, ClerkErrorResponse> =
    when (val result = ClerkApi.user.getUser()) {
      is ClerkResult.Success ->
        if (result.value.id != userId) {
          signedInUserChangedFailure()
        } else {
          ClerkResult.success(result.value.passkeys.any { it.id == passkeyId })
        }
      is ClerkResult.Failure -> result
    }

  /**
   * Creates the restore credential with the owner recorded as unknown until the server verifies it,
   * so a process death mid-creation leaves nothing attributed to a user whose key may not exist,
   * and restores the previous owner only when nothing of theirs can have been replaced.
   */
  private suspend fun createRecordingOwner(
    isCloudBackupEnabled: Boolean
  ): ClerkResult<Unit, ClerkErrorResponse> {
    val previousState = RestoreCredentialStore.read()
    val previousOwnerId = previousState.deviceKeyUserId
    val previousPasskeyId = previousState.deviceKeyPasskeyId
    if (
      !RestoreCredentialStore.update { it.copy(deviceKeyUserId = null, deviceKeyPasskeyId = null) }
    ) {
      ClerkLogger.w(
        "Skipping restore credential creation: this device cannot record who owns it, so a " +
          "sign-out could not tell whether to keep it."
      )
      return stateNotSavedFailure()
    }
    var progress = CreationProgress.NONE
    val forgetUser = {
      RestoreCredentialStore.update {
        when (progress) {
          CreationProgress.NONE ->
            it.copy(deviceKeyUserId = previousOwnerId, deviceKeyPasskeyId = previousPasskeyId)
          CreationProgress.CREDENTIAL_REQUESTED -> it.copy(deviceKeyUserId = null)
          CreationProgress.VERIFIED -> it
        }
      }
    }
    val result =
      try {
        createForSignedInUser(isCloudBackupEnabled) { progress = it }
      } catch (e: CancellationException) {
        forgetUser()
        throw e
      }
    if (result is ClerkResult.Failure) forgetUser()
    return result
  }

  /**
   * How far a creation got before it stopped. The owner is recorded as unknown while a creation is
   * pending, so a process death leaves nothing attributed to a user whose key may not exist, and
   * the previous owner is restored only when the platform request was never issued. Credential
   * Manager can finish a request whose caller was cancelled, and can report a failure after the
   * provider replaced the credential, so once the request is issued the previous owner's key may be
   * gone whatever the outcome.
   */
  private enum class CreationProgress {
    NONE,
    CREDENTIAL_REQUESTED,
    VERIFIED,
  }

  private suspend fun createForSignedInUser(
    isCloudBackupEnabled: Boolean,
    replacing: StoppedDeviceKey? = null,
    onProgress: (CreationProgress) -> Unit = {},
  ): ClerkResult<Unit, ClerkErrorResponse> {
    if (!isSupportedAndroidVersion) return unsupportedPlatformFailure()
    val userId = signedInUserId() ?: return signedOutCreationFailure()
    if (replacing != null && replacing.userId != userId) return signedInUserChangedFailure()
    val context =
      Clerk.applicationContext?.get()
        ?: return ClerkResult.unknownFailure(
          IllegalStateException("Clerk must be initialized before creating a restore credential.")
        )
    val previousPasskey =
      RestoreCredentialStore.read().createdPasskey?.takeIf { it.passkeyId != replacing?.passkeyId }

    return when (val prepareResult = ClerkApi.user.createPasskey(restoreKey = true)) {
      is ClerkResult.Failure -> prepareResult
      is ClerkResult.Success -> {
        val passkeyId = prepareResult.value.id
        val nonce =
          prepareResult.value.registrationChallenge()
            ?: return ClerkResult.unknownFailure(
              IllegalStateException("Restore credential registration did not return a challenge.")
            )

        if (signedInUserId() != userId) return signedInUserChangedFailure()
        onProgress(CreationProgress.CREDENTIAL_REQUESTED)
        val responseJson =
          when (val response = requestRestoreCredential(context, nonce, isCloudBackupEnabled)) {
            is ClerkResult.Success -> response.value
            is ClerkResult.Failure -> return response
          }

        verifyRestoreCredential(
          registered = RestorePasskey(userId = userId, passkeyId = passkeyId),
          responseJson = responseJson,
          isCloudBackupEnabled = isCloudBackupEnabled,
          previousPasskey = previousPasskey,
          onVerified = { onProgress(CreationProgress.VERIFIED) },
        )
      }
    }
  }

  /**
   * Verifies [registered] with Clerk and records it as this device's restore credential. A passkey
   * this device cannot record is removed again: left in place, the device would still record the
   * key it replaced and register another one on every check.
   */
  private suspend fun verifyRestoreCredential(
    registered: RestorePasskey,
    responseJson: String,
    isCloudBackupEnabled: Boolean,
    previousPasskey: RestorePasskey?,
    onVerified: () -> Unit,
  ): ClerkResult<Unit, ClerkErrorResponse> {
    val verificationResult =
      ClerkApi.user.attemptPasskeyVerification(
        passkeyId = registered.passkeyId,
        strategy = Strategy.Passkey.value,
        publicKeyCredential = responseJson,
      )
    if (verificationResult is ClerkResult.Failure) return verificationResult
    val recorded = RestoreCredentialStore.update {
      it.copy(
        deviceKeyUserId = registered.userId,
        deviceKeyPasskeyId = registered.passkeyId,
        deviceKeyCloudBackupEnabled = isCloudBackupEnabled,
        createdPasskey = registered,
      )
    }
    if (!recorded) {
      ClerkLogger.w("Removing the new restore credential passkey: this device could not record it.")
      deletePasskey(registered.passkeyId)
      return stateNotSavedFailure()
    }
    onVerified()
    nameRestorePasskey(registered.passkeyId)
    previousPasskey?.let { deleteReplacedPasskey(it, registered.userId) }
    return ClerkResult.success(Unit)
  }

  private fun Passkey.registrationChallenge(): String? =
    verification?.nonce?.takeIf { it.isNotBlank() }

  private suspend fun requestRestoreCredential(
    context: android.content.Context,
    requestJson: String,
    isCloudBackupEnabled: Boolean,
  ): ClerkResult<String, ClerkErrorResponse> =
    try {
      ClerkResult.success(
        createCredentialWithCloudFallback(context, requestJson, isCloudBackupEnabled).responseJson
      )
    } catch (e: CreateCredentialException) {
      ClerkLogger.e("Restore credential creation failed: ${e.message}")
      classifyCreateCredentialFailure(e)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      ClerkLogger.e("Restore credential creation failed: ${e.message}")
      ClerkResult.unknownFailure(e)
    }

  private suspend fun nameRestorePasskey(passkeyId: String) {
    val result = ClerkApi.user.updatePasskey(passkeyId = passkeyId, name = PASSKEY_NAME)
    if (result is ClerkResult.Failure) {
      ClerkLogger.w("Failed to name the restore credential passkey: ${result.errorMessage}")
    }
  }

  private suspend fun deleteReplacedPasskey(replaced: RestorePasskey, userId: String) {
    if (replaced.userId != userId) {
      ClerkLogger.d(
        "Keeping the replaced restore credential passkey: it belongs to a user who is not signed in."
      )
      return
    }
    deletePasskey(replaced.passkeyId)
  }

  private suspend fun deletePasskey(passkeyId: String) {
    val result = ClerkApi.user.deletePasskey(passkeyId = passkeyId)
    if (result is ClerkResult.Failure) {
      ClerkLogger.w(
        "Failed to delete restore credential passkey $passkeyId: ${result.errorMessage}"
      )
    }
  }

  private suspend fun clearDeviceKey(): ClerkResult<Unit, ClerkErrorResponse> {
    RestoreCredentialStore.update {
      it.copy(
        deviceKeyUserId = null,
        deviceKeyPasskeyId = null,
        deviceKeyCloudBackupEnabled = null,
        pendingSignInId = null,
        restoredSessionId = null,
      )
    }
    if (!isSupportedAndroidVersion) return ClerkResult.success(Unit)
    val context =
      Clerk.applicationContext?.get()
        ?: return ClerkResult.unknownFailure(
          IllegalStateException("Clerk must be initialized before clearing a restore credential.")
        )

    return try {
      credentialManager.clearCredentialState(
        context,
        ClearCredentialStateRequest(ClearCredentialStateRequest.TYPE_CLEAR_RESTORE_CREDENTIAL),
      )
      ClerkResult.success(Unit)
    } catch (e: ClearCredentialException) {
      ClerkLogger.w("Failed to clear restore credential: ${e.message}")
      ClerkResult.unknownFailure(e)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      ClerkLogger.w("Failed to clear restore credential: ${e.message}")
      ClerkResult.unknownFailure(e)
    }
  }

  private fun signedInUserId(): String? = Clerk.user?.id?.takeIf { Clerk.activeSession != null }

  private fun <T : Any> stateNotSavedFailure(): ClerkResult<T, ClerkErrorResponse> =
    ClerkResult.unknownFailure(
      IllegalStateException("Restore credential state could not be saved.")
    )

  private fun <T : Any> signedInUserChangedFailure(): ClerkResult<T, ClerkErrorResponse> =
    ClerkResult.unknownFailure(
      IllegalStateException("The signed-in user changed while checking the restore key.")
    )

  private fun <T : Any> signedOutCreationFailure(): ClerkResult<T, ClerkErrorResponse> =
    ClerkResult.unknownFailure(
      IllegalStateException("A signed-in user is required to create a restore credential.")
    )

  private suspend fun createCredentialWithCloudFallback(
    context: android.content.Context,
    requestJson: String,
    isCloudBackupEnabled: Boolean,
  ) =
    try {
      credentialManager.createCredential(
        context,
        CreateRestoreCredentialRequest(requestJson, isCloudBackupEnabled),
      )
    } catch (e: E2eeUnavailableException) {
      if (!isCloudBackupEnabled) throw e
      ClerkLogger.d(
        "Encrypted cloud backup is unavailable; retrying restore credential creation without it."
      )
      credentialManager.createCredential(
        context,
        CreateRestoreCredentialRequest(requestJson, isCloudBackupEnabled = false),
      )
    }

  private suspend fun attemptWithRestoreCredential(
    context: android.content.Context,
    signIn: SignIn,
    nonce: String,
  ): ClerkResult<SignIn, ClerkErrorResponse> =
    try {
      val request = GetCredentialRequest(listOf(GetRestoreCredentialOption(nonce)))
      val credential = credentialManager.getCredential(context, request).credential
      if (credential !is RestoreCredential) {
        ClerkResult.unknownFailure(
            IllegalStateException("Credential Manager returned a non-restore credential.")
          )
          .also { clearSignInAttempt(signIn) }
      } else {
        signIn
          .attemptFirstFactor(
            SignIn.AttemptFirstFactorParams.Passkey(credential.authenticationResponseJson)
          )
          .also(::rememberSignInAttempt)
      }
    } catch (e: NoCredentialException) {
      RestoreCredentialStore.update { it.copy(signInAttempted = true) }
      restoreCredentialUnavailable(e, signIn)
    } catch (e: GetCredentialException) {
      restoreCredentialUnavailable(e, signIn)
    } catch (e: CancellationException) {
      runCatching { clearSignInAttempt(signIn) }.exceptionOrNull()?.let(e::addSuppressed)
      throw e
    } catch (e: Exception) {
      ClerkLogger.e("Restore credential sign-in failed: ${e.message}")
      ClerkResult.unknownFailure(e).also { clearSignInAttempt(signIn) }
    }

  private fun restoreCredentialUnavailable(
    exception: GetCredentialException,
    signIn: SignIn,
  ): ClerkResult<SignIn, ClerkErrorResponse> {
    ClerkLogger.d("Restore credential sign-in is unavailable: ${exception.message}")
    return classifyGetCredentialFailure(exception, listOf(SignIn.CredentialType.PASSKEY)).also {
      clearSignInAttempt(signIn)
    }
  }

  private fun rememberSignInAttempt(result: ClerkResult<SignIn, ClerkErrorResponse>) {
    when {
      result is ClerkResult.Success && result.value.status == SignIn.Status.COMPLETE -> {
        RestoreCredentialStore.update {
          it.copy(signInAttempted = true, restoredSessionId = result.value.createdSessionId)
        }
        restoreSignInsCompleted.update { it + 1 }
      }
      result is ClerkResult.Success ->
        RestoreCredentialStore.update {
          it.copy(signInAttempted = true, pendingSignInId = result.value.id)
        }
      result is ClerkResult.Failure && result.errorType == ClerkResult.Failure.ErrorType.API ->
        RestoreCredentialStore.update { it.copy(signInAttempted = true) }
    }
  }

  private fun clearSignInAttempt(signIn: SignIn) {
    Clerk.mutateClient { client ->
      client.copy(signIn = null).takeIf { client.signIn?.id == signIn.id }
    }
  }

  private val isSupportedAndroidVersion: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

  private fun <T : Any> unsupportedPlatformFailure(): ClerkResult<T, ClerkErrorResponse> {
    return ClerkResult.unknownFailure(CredentialFlowException.ProviderUnavailable())
  }
}

private class CreationAttempt(val deferred: Deferred<ClerkResult<Unit, ClerkErrorResponse>>) {
  @Volatile
  var cancelledForSignOut: Boolean = false
    private set

  fun cancelForSignOut() {
    cancelledForSignOut = true
    deferred.cancel()
  }
}
