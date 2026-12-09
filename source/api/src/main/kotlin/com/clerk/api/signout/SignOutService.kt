package com.clerk.api.signout

import com.clerk.api.Clerk
import com.clerk.api.log.ClerkLogger
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.middleware.ManualClientSyncRequest
import com.clerk.api.network.middleware.incoming.responseOrder
import com.clerk.api.network.model.client.Client
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.errorMessage
import com.clerk.api.restorecredentials.RestoreCredentials
import com.clerk.api.session.SessionTokenFetcher
import com.clerk.api.storage.StorageHelper
import com.clerk.api.storage.StorageKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal object SignOutService {

  /**
   * Signs out all accounts by deleting every session on the current client.
   *
   * @return A [ClerkResult] indicating the success or failure of the sign-out operation. Returns
   *   [ClerkResult.Companion.success] with [Unit] on successful sign-out, or the server's
   *   [ClerkResult.Failure] on failure.
   */
  suspend fun signOut(): ClerkResult<Unit, ClerkErrorResponse> {
    val requestClientId = Clerk.clientOrNull?.id
    val signedOutSessionIds = currentSessionIds().toMutableSet()
    val requestDeviceToken = StorageHelper.loadValue(StorageKey.DEVICE_TOKEN)
    val manualClientSyncRequest = ManualClientSyncRequest()
    var serverSignedOut = false
    var signedOutOnDevice = false
    var serverFailure: ClerkResult.Failure<ClerkErrorResponse>? = null

    try {
      when (val result = ClerkApi.session.deleteSessions(manualClientSyncRequest)) {
        is ClerkResult.Success -> {
          serverSignedOut = true
          manualClientSyncRequest.runIfResponseCurrent {
            Clerk.stateStore.applyClientResponse(result.value, result.responseOrder()) { replaced ->
              fenceReplacedSessions(replaced, signedOutSessionIds)
            }
          }
          signedOutSessionIds.forEach(Clerk::removeInvalidatedSession)
        }
        is ClerkResult.Failure -> serverFailure = result
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      ClerkLogger.w("Server sign-out failed: ${e.message}")
      serverFailure = ClerkResult.unknownFailure(e)
    } finally {
      withContext(NonCancellable) {
        RestoreCredentials.clearSilently()
        signedOutOnDevice =
          !serverSignedOut &&
            StorageHelper.compareAndSetDeviceToken(
              expected = manualClientSyncRequest.deviceTokenAfterResponse(requestDeviceToken),
              value = null,
            ) &&
            Clerk.stateStore.applyClientIfStillClient(requestClientId, Client()) { replaced ->
              fenceReplacedSessions(replaced, signedOutSessionIds)
            }
        SessionTokenFetcher.shared.signOut(signedOutSessionIds)
      }
    }

    if (signedOutOnDevice) {
      moveToNewClient()
    }

    return serverFailure ?: ClerkResult.success(Unit)
  }

  private suspend fun moveToNewClient() {
    runCatching {
      val clientResult = Clerk.fetchAndApplyClient {
        ClerkApi.client.getSkippingClientId(manualClientSyncRequest = it)
      }
      if (clientResult is ClerkResult.Failure) {
        ClerkLogger.w("Client refresh after sign-out failed: ${clientResult.errorMessage}")
      }
    }
      .onFailure {
        if (it is CancellationException) throw it
        ClerkLogger.w("Client refresh after sign-out failed: ${it.message}")
      }
  }

  private fun fenceReplacedSessions(replaced: Client?, signedOutSessionIds: MutableSet<String>) {
    signedOutSessionIds += replaced?.sessions.orEmpty().map { it.id }
    SessionTokenFetcher.shared.fenceSignedOutSessions(signedOutSessionIds)
  }

  private fun currentSessionIds(): List<String> =
    Clerk.clientOrNull?.sessions.orEmpty().map { it.id }
}
