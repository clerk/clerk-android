package com.clerk.api.configuration

import android.content.Context
import com.auth0.android.jwt.JWT
import com.clerk.api.Clerk
import com.clerk.api.ClerkConfigurationOptions
import com.clerk.api.Constants.Config.API_TIMEOUT_SECONDS
import com.clerk.api.Constants.Config.BACKOFF_BASE_DELAY_SECONDS
import com.clerk.api.Constants.Config.REFRESH_TOKEN_INTERVAL
import com.clerk.api.Constants.Config.TIMEOUT_MULTIPLIER
import com.clerk.api.appversion.AppBuild
import com.clerk.api.appversion.AppVersionSupport
import com.clerk.api.appversion.UpdateRequiredViewLauncher
import com.clerk.api.biometriccredential.BiometricCredentialStorage
import com.clerk.api.configuration.connectivity.NetworkConnectivityMonitor
import com.clerk.api.configuration.lifecycle.AppLifecycleListener
import com.clerk.api.devicekey.DeviceKeyFactory
import com.clerk.api.devicekey.DeviceKeyHolder
import com.clerk.api.dpop.DpopSigner
import com.clerk.api.dpop.HostSigning
import com.clerk.api.dpop.ServerClock
import com.clerk.api.locale.LocaleProvider
import com.clerk.api.log.ClerkLogger
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.middleware.incoming.UNSUPPORTED_APP_VERSION_CODE
import com.clerk.api.network.model.client.Client
import com.clerk.api.network.model.environment.Environment
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.fold
import com.clerk.api.network.serialization.logSummary
import com.clerk.api.redirect.RedirectCoordinator
import com.clerk.api.restorecredentials.RestoreCredentials
import com.clerk.api.session.GetTokenOptions
import com.clerk.api.session.Session
import com.clerk.api.session.SessionTokenFetcher
import com.clerk.api.session.fetchToken
import com.clerk.api.sharedsession.SharedSessionSyncCoordinator
import com.clerk.api.storage.StorageHelper
import com.clerk.api.storage.StorageKey
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

internal val SHARED_STORAGE_RELOAD_WAIT: Duration = 2.seconds

internal class ConfigurationManager(
  private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
  private companion object {
    const val MAX_INITIALIZATION_RETRY_DELAY_SECONDS = 60L
    const val LIFECYCLE_REFRESH_MAX_DEFER_MS = 5_000L
  }

  private val refreshMutex = Mutex()

  internal var context: WeakReference<Context>? = null
    set(value) {
      field = value
    }

  private var storageInitialized = false

  private val _isInitialized = MutableStateFlow(false)

  /**
   * Public read-only state flow indicating SDK initialization completion.
   *
   * Emits true when both client and environment data have been successfully loaded.
   */
  val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

  private val _initializationError = MutableStateFlow<Throwable?>(null)

  val initializationError: StateFlow<Throwable?> = _initializationError.asStateFlow()

  internal lateinit var publishableKey: String

  @Volatile private var hasConfigured = false

  private var storedOptions: ClerkConfigurationOptions? = null

  private val tokenRefreshLock = Any()

  private var refreshJob: Job? = null

  private var refreshJobSessionId: String? = null

  private var activeSessionWatchJob: Job? = null

  private var initializationJob: Job? = null

  /** Pending retry, replaced when another refresh starts. */
  private var initializationRetryJob: Job? = null

  /** Monotonic token used to ignore stale refreshes from an older configuration. */
  @Volatile private var configurationVersion = 0

  private val sharedDeviceTokenFenceGeneration = AtomicInteger()

  @Volatile private var deviceKeyHolder: DeviceKeyHolder? = null

  @Volatile
  internal var hostSigning: HostSigning? = null
    private set

  private enum class RefreshMode {
    INITIALIZATION,
    DEVICE_TOKEN_UPDATE,
  }

  private data class RefreshAttempt(
    val options: ClerkConfigurationOptions?,
    val retryDelaySeconds: Long,
    val expectedConfigurationVersion: Int,
  ) {
    fun nextRetry(): RefreshAttempt =
      copy(
        retryDelaySeconds =
          (retryDelaySeconds * 2).coerceIn(
            BACKOFF_BASE_DELAY_SECONDS,
            MAX_INITIALIZATION_RETRY_DELAY_SECONDS,
          )
      )
  }

  private fun ensureStorageInitialized() {
    if (!storageInitialized) {
      context?.get()?.let { context ->
        StorageHelper.initialize(context)
        BiometricCredentialStorage.initialize(context)
        storageInitialized = true
        ClerkLogger.d("Storage initialized")
      }
    }
  }

  private fun hydrateCachedStateIfNeeded(baseUrl: String) {
    val cachedState = CachedClerkState.loadIfNeeded(publishableKey, baseUrl) ?: return
    if (cachedState.restoreMissingState()) {
      _isInitialized.value = true
      _initializationError.value = null
    }
  }

  /**
   * Configures the Clerk SDK with the provided application context and publishable key.
   *
   * This method performs the following initialization steps:
   * 1. Stores application context safely using WeakReference
   * 2. Extracts API base URL from publishable key (synchronous - fast)
   * 3. Configures the Clerk API client (synchronous - fast)
   * 4. Initializes storage and restores cached client/environment state (async)
   * 5. Initiates background client and environment data refresh (async)
   * 6. Sets up application lifecycle monitoring (async)
   *
   * @param context The application context used for storage and API configuration.
   * @param publishableKey The publishable key from Clerk Dashboard for API authentication.
   * @param options Additional configuration options.
   * @throws IllegalStateException if called multiple times.
   * @throws IllegalArgumentException if publishableKey format is invalid, or if
   *   [ClerkConfigurationOptions.proxyUrl] is not an https URL with a host and no credentials,
   *   query or fragment.
   */
  @Synchronized
  fun configure(
    context: Context,
    publishableKey: String,
    options: ClerkConfigurationOptions?,
  ): Boolean {
    if (hasConfigured) {
      ClerkLogger.w(
        "ConfigurationManager.configure() called multiple times. Ignoring subsequent calls."
      )
      return false
    }

    try {
      val configuredVersion = configureSdkState(context, publishableKey, options)
      initializationJob = launchInitialization(options, configuredVersion)

      ClerkLogger.d(
        "ConfigurationManager configured successfully - background initialization started"
      )
      return true
    } catch (e: Exception) {
      hasConfigured = false
      ClerkLogger.e("Failed to configure ConfigurationManager: ${e.message}")
      throw e
    }
  }

  private fun configureSdkState(
    context: Context,
    publishableKey: String,
    options: ClerkConfigurationOptions?,
  ): Int {
    configurationVersion += 1
    val configuredVersion = configurationVersion
    this.context = WeakReference(context.applicationContext)
    this.storedOptions = options
    this.publishableKey = publishableKey
    Clerk.configuredPublishableKey = publishableKey
    Clerk.initializedPublishableKey = publishableKey
    LocaleProvider.initialize()

    val baseUrl =
      options?.proxyUrl?.let(ProxyUrlValidator::requireSecure)
        ?: PublishableKeyHelper().extractApiUrl(publishableKey)
    Clerk.baseUrl = baseUrl
    Clerk.applicationId = context.applicationContext.packageName
    AppVersionSupport.configure(AppBuild.from(context.applicationContext))
    UpdateRequiredViewLauncher.start(
      context = context.applicationContext,
      enabled = options?.updateRequiredViewEnabled != false,
    )

    StorageHelper.prepare(context.applicationContext)
    Clerk.configureSharedSessionSync(
      context = context.applicationContext,
      publishableKey = publishableKey,
      config = options?.sharedSessionSync,
    )
    BiometricCredentialStorage.initialize(context.applicationContext)
    val deviceKeyHolder = DeviceKeyHolder { DeviceKeyFactory.create(context.applicationContext) }
    this.deviceKeyHolder = deviceKeyHolder
    val deviceBinding =
      scope.resolveDeviceBinding(
        optOut = signingOptOut(options),
        holder = deviceKeyHolder,
        instanceBindsDevices = { Clerk.environment?.nativeDeviceBinding?.bindsDevices == true },
      )
    val serverClock = ServerClock(Clock.System)
    hostSigning =
      if (options?.hostSignsRequests == true) {
        HostSigning(DpopSigner(deviceBinding, serverClock, DEVICE_KEY_WAIT), serverClock)
      } else {
        null
      }
    ClerkApi.configure(
      baseUrl = Clerk.baseUrl,
      context = context.applicationContext,
      customHeaders = options?.customHeaders.orEmpty(),
      deviceBinding = deviceBinding,
      serverClock = serverClock,
    )
    hasConfigured = true
    configureConnectivityMonitor(context.applicationContext)
    return configuredVersion
  }

  private fun launchInitialization(
    options: ClerkConfigurationOptions?,
    configuredVersion: Int,
  ): Job = scope.launch {
    val attempt =
      RefreshAttempt(
        options = options,
        retryDelaySeconds = 0,
        expectedConfigurationVersion = configuredVersion,
      )
    if (!restoreLocalState(configuredVersion)) return@launch
    Clerk.sharedSessionSyncCoordinator?.let { adoptSiblingStateThenDropDeviceBoundToken(it) }
    activeSessionWatchJob = startTokenRefreshWhenASessionBecomesActive()
    scope.launch { RestoreCredentials.replaceDeviceKeyWhenItStops() }
    Clerk.biometricCredentials.retryPendingLocalCredentialCleanup()
    val dataRefreshJob = async {
      refreshClientAndEnvironment(attempt, RefreshMode.INITIALIZATION)
    }
    AppLifecycleListener.configure {
      if (hasConfigured) {
        scope.launch {
          Clerk.sharedSessionSyncCoordinator?.reloadFromSharedStorage()
          if (shouldRefreshOnForeground(attempt.options)) {
            deferForegroundRefreshDuringPendingAuth()
            refreshClientAndEnvironment(attempt, RefreshMode.INITIALIZATION)
          }
          startTokenRefresh()
        }
      }
    }
    dataRefreshJob.await()
  }

  @Synchronized
  private fun restoreLocalState(configuredVersion: Int): Boolean {
    if (configuredVersion != configurationVersion || !hasConfigured || context?.get() == null) {
      return false
    }
    ensureStorageInitialized()
    hydrateCachedStateIfNeeded(Clerk.baseUrl)
    return true
  }

  private suspend fun adoptSiblingStateThenDropDeviceBoundToken(
    coordinator: SharedSessionSyncCoordinator
  ) {
    awaitSiblingReloadWithin(coordinator, SHARED_STORAGE_RELOAD_WAIT)
    dropDeviceBoundToken()
  }

  private suspend fun awaitSiblingReloadWithin(
    coordinator: SharedSessionSyncCoordinator,
    wait: Duration,
  ) {
    val reload = scope.async { coordinator.reloadFromSharedStorage() }
    try {
      if (withTimeoutOrNull(wait) { reload.await() } == null) {
        ClerkLogger.w(
          "Shared session sync: siblings did not answer within $wait, starting without them"
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      ClerkLogger.w(
        "Shared session sync: reload failed, starting without siblings: ${e.javaClass.name}"
      )
    }
  }

  private fun dropDeviceBoundToken() {
    val deviceToken = StorageHelper.loadValue(StorageKey.DEVICE_TOKEN) ?: return
    if (!isDeviceBound(deviceToken)) return
    ClerkLogger.i("Dropping a device-bound token: shared session sync keeps this client unbound")
    setDeviceToken(deviceToken = null, expectedDeviceToken = deviceToken)
  }

  fun isConfigured(): Boolean = hasConfigured

  suspend fun deleteDeviceKey(): Boolean = scope.async { deleteDeviceKeyNow() }.await()

  suspend fun deviceBindingProof(method: String, url: String, authorization: String?): String? {
    val signing = hostSigning ?: return null
    val proof = scope.async { signing.proof(method, url, authorization) }
    return try {
      proof.await()
    } catch (e: CancellationException) {
      currentCoroutineContext().ensureActive()
      throw IOException("Clerk was reset while this request waited for a proof", e)
    }
  }

  private fun deleteDeviceKeyNow(): Boolean {
    val holder = deviceKeyHolder
    val context = context?.get()
    if (holder == null || context == null) return false
    return try {
      holder.deleteKey { DeviceKeyFactory.delete(context) }.getOrThrow()
      true
    } catch (e: Exception) {
      ClerkLogger.w("Failed to delete the device key: ${e.javaClass.name}")
      false
    }
  }

  @Synchronized
  fun reset() {
    configurationVersion += 1
    sharedDeviceTokenFenceGeneration.incrementAndGet()
    Clerk.stopSharedSessionSync()
    scope.coroutineContext.cancelChildren()
    initializationJob?.cancel()
    refreshJob?.cancel()
    activeSessionWatchJob?.cancel()
    initializationJob = null
    initializationRetryJob = null
    refreshJob = null
    refreshJobSessionId = null
    activeSessionWatchJob = null
    context = null
    deviceKeyHolder = null
    hostSigning = null
    storageInitialized = false
    hasConfigured = false
    storedOptions = null
    publishableKey = ""
    _isInitialized.value = false
    _initializationError.value = null
    NetworkConnectivityMonitor.stop()
    AppLifecycleListener.stop()
  }

  fun fenceClientResponsesAfterSharedDeviceTokenChange() {
    sharedDeviceTokenFenceGeneration.incrementAndGet()
  }

  private fun startTokenRefreshWhenASessionBecomesActive(): Job = scope.launch {
    Clerk.sessionFlow
      .map { session -> session?.takeIf { it.status == Session.SessionStatus.ACTIVE }?.id }
      .distinctUntilChanged()
      .collect { sessionId ->
        if (sessionId == null) stopTokenRefresh() else startTokenRefreshUnlessRunningFor(sessionId)
      }
  }

  private fun stopTokenRefresh() {
    synchronized(tokenRefreshLock) {
      refreshJob?.cancel()
      refreshJob = null
      refreshJobSessionId = null
    }
  }

  private fun startTokenRefresh() {
    if (!canStartTokenRefresh()) return
    synchronized(tokenRefreshLock) { relaunchTokenRefresh() }
  }

  private fun startTokenRefreshUnlessRunningFor(sessionId: String) {
    if (!canStartTokenRefresh()) return
    synchronized(tokenRefreshLock) {
      if (refreshJob?.isActive == true && refreshJobSessionId == sessionId) return
      relaunchTokenRefresh()
    }
  }

  private fun canStartTokenRefresh(): Boolean {
    ClerkLogger.d(
      "startTokenRefresh() called - debugMode: ${Clerk.debugMode}, hasConfigured: $hasConfigured"
    )

    if (!hasConfigured) {
      ClerkLogger.w("Cannot start token refresh - not configured")
      return false
    }
    return true
  }

  private fun relaunchTokenRefresh() {
    refreshJob?.cancel()
    refreshJobSessionId = Clerk.activeSession?.id
    refreshJob = scope.launch { refreshActiveSessionTokenUntilBackgroundedOrSignedOut() }
  }

  private suspend fun CoroutineScope.refreshActiveSessionTokenUntilBackgroundedOrSignedOut() {
    while (isActive && !AppLifecycleListener.isInBackground) {
      val session = Clerk.activeSession
      if (session == null) {
        if (Clerk.debugMode) {
          ClerkLogger.d("No active session available for token refresh")
        }
        return
      }
      startSessionTokenFetch(session)
      delay(REFRESH_TOKEN_INTERVAL.seconds)
    }
  }

  private fun CoroutineScope.startSessionTokenFetch(session: Session) {
    if (!AppVersionSupport.status.value.isSupported) return
    try {
      if (Clerk.debugMode) {
        ClerkLogger.d("Refreshing the session token")
      }
      // Use async to avoid blocking the refresh loop
      async { session.fetchToken(GetTokenOptions(skipCache = false)) }
    } catch (e: Exception) {
      ClerkLogger.w("Token refresh failed: ${e.message}")
    }
  }

  suspend fun updateDeviceToken(deviceToken: String): ClerkResult<Unit, ClerkErrorResponse> {
    val validationError = validateDeviceTokenUpdate(deviceToken)
    if (validationError != null) return validationError

    ensureStorageInitialized()
    val previousDeviceToken = StorageHelper.loadValue(StorageKey.DEVICE_TOKEN)
    if (previousDeviceToken != deviceToken) {
      val targetsDifferentClient =
        deviceTokenTargetsDifferentClient(previous = previousDeviceToken, next = deviceToken)
      fenceClientResponsesAfterSharedDeviceTokenChange()
      StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, deviceToken)
      if (targetsDifferentClient) {
        resetClientStateForDeviceTokenChange()
      }
    }

    return refreshClientAndEnvironment(
      attempt = currentRefreshAttempt(),
      mode = RefreshMode.DEVICE_TOKEN_UPDATE,
      skipClientId = true,
    )
  }

  /**
   * Compare-and-set for framework integrations. A blank [expectedDeviceToken] is treated as null
   * (no stored token), since storage never holds a blank token. Returns false without touching
   * storage when Clerk is not configured (for example during reset or re-initialization).
   */
  fun setDeviceToken(deviceToken: String?, expectedDeviceToken: String?): Boolean {
    require(deviceToken == null || deviceToken.isNotBlank()) { "Device token must not be blank" }
    if (!hasConfigured) {
      ClerkLogger.w("Ignoring setDeviceToken: Clerk is not initialized")
      return false
    }

    ensureStorageInitialized()
    val expected = expectedDeviceToken?.takeIf { it.isNotBlank() }
    var changed = false
    val swapped =
      StorageHelper.compareAndSetDeviceToken(expected = expected, value = deviceToken) {
        // Fence inside the swap so no refresh can observe the new token with the old fence.
        fenceClientResponsesAfterSharedDeviceTokenChange()
        changed = true
      }
    if (changed && deviceTokenTargetsDifferentClient(previous = expected, next = deviceToken)) {
      resetClientStateForDeviceTokenChange()
      queueRefreshAfterDeviceTokenChange()
    }
    return swapped
  }

  suspend fun clearDeviceToken(): ClerkResult<Unit, ClerkErrorResponse> {
    val validationError = validateDeviceTokenClear()
    if (validationError != null) return validationError

    ensureStorageInitialized()
    StorageHelper.deleteValue(StorageKey.DEVICE_TOKEN)
    resetClientStateForDeviceTokenChange()

    val result =
      refreshClientAndEnvironment(
        attempt = currentRefreshAttempt(),
        mode = RefreshMode.DEVICE_TOKEN_UPDATE,
        skipClientId = true,
      )
    StorageHelper.deleteValue(StorageKey.DEVICE_TOKEN)
    return result
  }

  /**
   * Refreshes client state for the current device token. Keeps initialization semantics (retry with
   * backoff and error reporting) when [initialization] is set or the SDK has not initialized yet.
   * Launched separately so it can be called while holding [refreshMutex].
   */
  private fun queueRefreshAfterDeviceTokenChange(
    attempt: RefreshAttempt = currentRefreshAttempt(),
    initialization: Boolean = false,
  ) {
    val mode =
      if (initialization || !_isInitialized.value) RefreshMode.INITIALIZATION
      else RefreshMode.DEVICE_TOKEN_UPDATE
    scope.launch {
      refreshClientAndEnvironment(attempt = attempt, mode = mode, skipClientId = true)
    }
  }

  private fun currentRefreshAttempt(): RefreshAttempt =
    RefreshAttempt(
      options = storedOptions,
      retryDelaySeconds = 0,
      expectedConfigurationVersion = configurationVersion,
    )

  // Launches in a new coroutine so retries triggered inside the mutex do not deadlock.
  private fun queueClientAndEnvironmentRefresh(attempt: RefreshAttempt = currentRefreshAttempt()) {
    scope.launch { refreshClientAndEnvironment(attempt, RefreshMode.INITIALIZATION) }
  }

  private fun validateDeviceTokenUpdate(
    deviceToken: String
  ): ClerkResult<Unit, ClerkErrorResponse>? {
    return when {
      deviceToken.isBlank() ->
        ClerkResult.unknownFailure(IllegalArgumentException("Device token must not be blank"))
      !hasConfigured ->
        ClerkResult.unknownFailure(
          IllegalStateException("Clerk must be initialized before updating the device token")
        )
      else -> null
    }
  }

  private fun validateDeviceTokenClear(): ClerkResult<Unit, ClerkErrorResponse>? {
    return when {
      !hasConfigured ->
        ClerkResult.unknownFailure(
          IllegalStateException("Clerk must be initialized before clearing the device token")
        )
      else -> null
    }
  }

  /**
   * Waits (up to [LIFECYCLE_REFRESH_MAX_DEFER_MS]) for any in-flight browser-based auth flow to
   * finish before the foreground refresh runs.
   *
   * Returning from a Custom Tab foregrounds the app, which would otherwise immediately refresh the
   * client and rotate the device token out from under the redemption request that is still in
   * flight, failing its response-freshness check.
   */
  private suspend fun deferForegroundRefreshDuringPendingAuth() {
    if (!hasPendingAuthFlow()) return
    ClerkLogger.d("Deferring lifecycle refresh while auth completion is in progress")
    withTimeoutOrNull(LIFECYCLE_REFRESH_MAX_DEFER_MS) {
      RedirectCoordinator.hasPendingRedirect.first { pending -> !pending }
    }
  }

  internal fun hasPendingAuthFlow(): Boolean = RedirectCoordinator.hasPendingRedirect.value

  internal fun shouldRefreshOnForeground(options: ClerkConfigurationOptions?): Boolean =
    options?.autoRefreshOnForeground != false || !AppVersionSupport.status.value.isSupported

  private suspend fun refreshClientAndEnvironment(
    attempt: RefreshAttempt,
    mode: RefreshMode,
    skipClientId: Boolean = false,
  ): ClerkResult<Unit, ClerkErrorResponse> {
    val failure = validateRefreshPreconditions(mode, attempt.expectedConfigurationVersion)
    if (failure != null) return failure

    return refreshMutex.withLock {
      val lockedFailure = validateRefreshPreconditions(mode, attempt.expectedConfigurationVersion)
      if (lockedFailure != null) return@withLock lockedFailure

      if (mode == RefreshMode.INITIALIZATION) {
        initializationRetryJob?.cancel()
        initializationRetryJob = null
      }

      try {
        if (Clerk.debugMode) {
          ClerkLogger.d("Starting client and environment refresh")
        }

        if (attempt.retryDelaySeconds == 0L && mode == RefreshMode.INITIALIZATION) {
          _initializationError.value = null
        }

        executeRefresh(attempt = attempt, mode = mode, skipClientId = skipClientId)
      } catch (e: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        if (mode == RefreshMode.INITIALIZATION) {
          handleInitializationFailure(error = e, attempt = attempt)
        }
        ClerkResult.unknownFailure(e)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        ClerkLogger.e("Exception during client and environment refresh: ${e.message}")
        if (mode == RefreshMode.INITIALIZATION) {
          handleInitializationFailure(error = e, attempt = attempt)
        }
        ClerkResult.unknownFailure(e)
      }
    }
  }

  private fun validateRefreshPreconditions(
    mode: RefreshMode,
    expectedConfigurationVersion: Int,
  ): ClerkResult<Unit, ClerkErrorResponse>? =
    when {
      expectedConfigurationVersion != configurationVersion -> staleConfigurationFailure()
      !hasConfigured -> {
        ClerkLogger.w("Attempted to refresh before configuration. Skipping.")
        ClerkResult.unknownFailure(
          IllegalStateException("Clerk must be initialized before refreshing")
        )
      }
      context?.get() == null -> {
        ClerkLogger.w(
          "Application context no longer available. Cannot refresh client and environment."
        )
        val error = IllegalStateException("Application context no longer available")
        if (mode == RefreshMode.INITIALIZATION) {
          _initializationError.value = error
        }
        ClerkResult.unknownFailure(error)
      }
      else -> null
    }

  private suspend fun executeRefresh(
    attempt: RefreshAttempt,
    mode: RefreshMode,
    skipClientId: Boolean,
  ): ClerkResult<Unit, ClerkErrorResponse> {
    return withTimeout((API_TIMEOUT_SECONDS * TIMEOUT_MULTIPLIER)) {
      val expectedDeviceTokenFenceGeneration = sharedDeviceTokenFenceGeneration.get()
      val clientUpdateCountAtStart = Clerk.clientUpdateCount
      val (clientResult, environmentResult) = fetchRefreshData(skipClientId)

      if (attempt.expectedConfigurationVersion != configurationVersion || !hasConfigured) {
        return@withTimeout staleConfigurationFailure()
      }

      if (expectedDeviceTokenFenceGeneration != sharedDeviceTokenFenceGeneration.get()) {
        ClerkLogger.d("Discarding refresh started before a shared device-token change")
        // A discarded initialization must stay an initialization, or a failed follow-up would
        // leave the SDK uninitialized with no retry and no reported error.
        val initialization = mode == RefreshMode.INITIALIZATION
        queueRefreshAfterDeviceTokenChange(
          attempt = if (initialization) attempt else currentRefreshAttempt(),
          initialization = initialization,
        )
        return@withTimeout ClerkResult.success(Unit)
      }

      handleClientResult(clientResult)
      handleEnvironmentResult(environmentResult)

      when {
        clientResult is ClerkResult.Success && environmentResult is ClerkResult.Success ->
          handleSuccessfulRefresh(
            clientResult = clientResult,
            clientUpdateCountAtStart = clientUpdateCountAtStart,
            environment = environmentResult.value,
          )
        else -> {
          if (environmentResult is ClerkResult.Success && clientResult.isUnsupportedAppVersion()) {
            Clerk.updateEnvironment(environmentResult.value)
          }
          handleRefreshFailure(
            clientResult = clientResult,
            environmentResult = environmentResult,
            mode = mode,
            attempt = attempt,
          )
        }
      }
    }
  }

  private fun staleConfigurationFailure(): ClerkResult.Failure<ClerkErrorResponse> {
    return ClerkResult.unknownFailure(
      IllegalStateException("Clerk configuration changed during refresh")
    )
  }

  private suspend fun fetchRefreshData(
    skipClientId: Boolean
  ): Pair<ClerkResult<Client, ClerkErrorResponse>, ClerkResult<Environment, ClerkErrorResponse>> =
    coroutineScope {
      val clientDeferred = async {
        if (skipClientId) Client.getSkippingClientId() else Client.get()
      }
      val environmentDeferred = async { Environment.get() }
      clientDeferred.await() to environmentDeferred.await()
    }

  private fun handleSuccessfulRefresh(
    clientResult: ClerkResult.Success<Client>,
    clientUpdateCountAtStart: Long,
    environment: Environment,
  ): ClerkResult<Unit, ClerkErrorResponse> {
    initializationRetryJob?.cancel()
    initializationRetryJob = null
    updateClerkState(clientResult, clientUpdateCountAtStart, environment)
    _isInitialized.value = true
    _initializationError.value = null

    launchPostRefreshTasks()

    if (Clerk.debugMode) {
      ClerkLogger.d("Client and environment refresh completed successfully")
    }

    return ClerkResult.success(Unit)
  }

  private fun launchPostRefreshTasks() {
    scope.launch { Clerk.activeSession?.id?.let(::startTokenRefreshUnlessRunningFor) }
  }

  private fun handleRefreshFailure(
    clientResult: ClerkResult<Client, ClerkErrorResponse>,
    environmentResult: ClerkResult<Environment, ClerkErrorResponse>,
    mode: RefreshMode,
    attempt: RefreshAttempt,
  ): ClerkResult.Failure<ClerkErrorResponse> {
    val errorMessage =
      "Failed to refresh client and environment -" +
        " client: ${clientResult.javaClass.simpleName}," +
        " environment: ${environmentResult.javaClass.simpleName}"
    ClerkLogger.e(errorMessage)

    val failure =
      selectRefreshFailure(
        clientResult = clientResult,
        environmentResult = environmentResult,
        fallbackMessage = errorMessage,
      )

    if (mode == RefreshMode.INITIALIZATION) {
      handleInitializationFailure(
        error = failure.throwable ?: IllegalStateException(errorMessage),
        attempt = attempt,
        unsupportedAppVersion = clientResult.isUnsupportedAppVersion(),
      )
    }

    return failure
  }

  private fun selectRefreshFailure(
    clientResult: ClerkResult<Client, ClerkErrorResponse>,
    environmentResult: ClerkResult<Environment, ClerkErrorResponse>,
    fallbackMessage: String,
  ): ClerkResult.Failure<ClerkErrorResponse> {
    return when {
      clientResult is ClerkResult.Failure -> clientResult
      environmentResult is ClerkResult.Failure -> environmentResult
      else ->
        ClerkResult.Failure(
          error = null,
          throwable = IllegalStateException(fallbackMessage),
          errorType = ClerkResult.Failure.ErrorType.UNKNOWN,
        )
    }
  }

  private fun handleInitializationFailure(
    error: Throwable,
    attempt: RefreshAttempt,
    unsupportedAppVersion: Boolean = false,
  ) {
    if (!hasConfigured || attempt.expectedConfigurationVersion != configurationVersion) {
      return
    }

    val hasUsableState = Clerk.clientFlow.value != null && Clerk.environment != null
    _isInitialized.value = hasUsableState
    _initializationError.value = if (hasUsableState || unsupportedAppVersion) null else error

    if (hasUsableState) {
      ClerkLogger.w("Initialization refresh failed; continuing with cached Clerk state")
    }

    initializationRetryJob = scope.launch { retryInitialization(attempt.nextRetry()) }
  }

  private suspend fun retryInitialization(attempt: RefreshAttempt) {
    ClerkLogger.d("Retrying initialization in ${attempt.retryDelaySeconds}s")

    delay(attempt.retryDelaySeconds.seconds)
    while (AppLifecycleListener.isInBackground && !AppVersionSupport.status.value.isSupported) {
      delay(attempt.retryDelaySeconds.seconds)
    }

    if (attempt.expectedConfigurationVersion != configurationVersion) {
      return
    }

    queueClientAndEnvironmentRefresh(attempt)
  }

  /**
   * Manually triggers a reinitialization attempt.
   *
   * This method can be called by developers when initialization has failed and they want to retry
   * manually, for example after network connectivity is restored.
   *
   * @return true if reinitialization was started, false if SDK is not configured or already
   *   initialized.
   */
  fun reinitialize(): Boolean {
    if (!hasConfigured) {
      ClerkLogger.w("Cannot reinitialize - SDK not configured. Call Clerk.initialize() first.")
      return false
    }

    if (_isInitialized.value) {
      ClerkLogger.d("SDK already initialized. Skipping reinitialization.")
      return false
    }

    ClerkLogger.d("Manual reinitialization requested")
    _initializationError.value = null
    queueClientAndEnvironmentRefresh()
    return true
  }

  private fun configureConnectivityMonitor(context: Context) {
    NetworkConnectivityMonitor.configure(context) {
      if (!_isInitialized.value && hasConfigured) {
        ClerkLogger.d("Connectivity restored - attempting automatic reinitialization")
        scope.launch {
          _initializationError.value = null
          refreshClientAndEnvironment(currentRefreshAttempt(), RefreshMode.INITIALIZATION)
        }
      } else if (_isInitialized.value) {
        if (Clerk.debugMode) {
          ClerkLogger.d("Connectivity restored - SDK already initialized, refreshing data")
        }
        scope.launch {
          refreshClientAndEnvironment(currentRefreshAttempt(), RefreshMode.INITIALIZATION)
        }
      }
    }
  }

  private fun handleClientResult(result: ClerkResult<Client, *>) {
    result.fold(
      onSuccess = { client ->
        if (Clerk.debugMode) {
          ClerkLogger.d("Client loaded successfully: ${client.id}")
        }
      },
      onFailure = { failure ->
        ClerkLogger.e("Failed to load client: ${failure.logSummary()}")
      },
    )
  }

  private fun handleEnvironmentResult(result: ClerkResult<Environment, *>) {
    result.fold(
      onSuccess = { environment ->
        if (Clerk.debugMode) {
          ClerkLogger.d("Environment loaded successfully: ${environment.authConfig}")
        }
      },
      onFailure = { failure ->
        ClerkLogger.e("Failed to load environment: ${failure.logSummary()}")
      },
    )
  }

  /**
   * Updates the Clerk singleton state with successfully loaded data.
   *
   * This method is called only when both client and environment data have been loaded successfully.
   */
  private fun updateClerkState(
    clientResult: ClerkResult.Success<Client>,
    clientUpdateCountAtStart: Long,
    environment: Environment,
  ) {
    Clerk.updateClientIfUnchangedSince(clientUpdateCountAtStart, clientResult)
    Clerk.updateEnvironment(environment)

    if (Clerk.debugMode) {
      val current = Clerk.clientFlow.value
      ClerkLogger.d(
        "Clerk state updated - Client ID: ${current?.id}, Sessions: ${current?.sessions?.size}"
      )
    }
  }
}

private const val DEVICE_TOKEN_CLIENT_ID_CLAIM = "id"

private fun ClerkResult<*, ClerkErrorResponse>.isUnsupportedAppVersion(): Boolean =
  this is ClerkResult.Failure &&
    error?.errors.orEmpty().any { it.code == UNSUPPORTED_APP_VERSION_CODE }

/**
 * Whether [next] belongs to a different client than the in-memory state, so that state must be
 * dropped rather than kept across a same-client rotation. Clearing always counts. For an opaque
 * token whose client cannot be read, the caller relies on the response fence alone.
 */
private fun deviceTokenTargetsDifferentClient(previous: String?, next: String?): Boolean {
  val nextClientId = deviceTokenClientId(next)
  return when {
    next == null -> true
    nextClientId == null -> false
    else ->
      nextClientId !=
        (deviceTokenClientId(previous) ?: Clerk.clientFlow.value?.id?.takeIf { it.isNotBlank() })
  }
}

private fun deviceTokenClientId(token: String?): String? =
  token
    ?.let { runCatching { JWT(it).getClaim(DEVICE_TOKEN_CLIENT_ID_CLAIM).asString() } }
    ?.getOrNull()
    ?.takeIf { it.isNotBlank() }

/** Drops client, session and token caches that belonged to the previous device token. */
private fun resetClientStateForDeviceTokenChange() {
  val previousSessionIds = mutableSetOf<String>()
  Clerk.stateStore.applyClient(Client()) { replaced ->
    previousSessionIds += replaced?.sessions.orEmpty().map { it.id }
    SessionTokenFetcher.shared.fenceSignedOutSessions(previousSessionIds)
  }
  Clerk.clearSessionAndUserState()
  SessionTokenFetcher.shared.signOut(previousSessionIds)
}
