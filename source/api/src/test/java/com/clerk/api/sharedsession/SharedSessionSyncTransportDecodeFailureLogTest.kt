package com.clerk.api.sharedsession

import android.content.Context
import com.clerk.api.storage.StorageHelper
import com.clerk.api.storage.StorageKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
class SharedSessionSyncTransportDecodeFailureLogTest {
  private lateinit var context: Context

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    StorageHelper.reset(context)
    ShadowLog.clear()
  }

  @After
  fun tearDown() {
    StorageHelper.reset(context)
  }

  @Test
  fun `a local snapshot that fails to decode logs no session token`() {
    val jwt = "eyJhbGciOiJSUzI1NiJ9.c2Vzc2lvbl9zZWNyZXQ.signature"
    val snapshot =
      """
      {
        "schemaVersion": 1,
        "instanceId": "instance",
        "auth": {
          "state": "set",
          "version": "1",
          "client": {
            "id": "client_123",
            "sessions": [{
              "id": "sess_123",
              "status": "active",
              "expire_at": "at path: ${'$'}$jwt JSON input:",
              "last_active_at": 1000,
              "created_at": 1000,
              "updated_at": 1000,
              "last_active_token": { "jwt": "$jwt" }
            }],
            "last_active_session_id": "sess_123"
          }
        }
      }
      """
        .trimIndent()
    StorageHelper.saveValue(StorageKey.SHARED_SESSION_SYNC_SNAPSHOT, snapshot)

    val loaded = ContentProviderSharedSessionSyncTransport(context).loadLocalSnapshot()

    assertNull(loaded)
    val decodeFailures =
      ShadowLog.getLogs().filter { it.msg.contains("Failed to decode shared Clerk state") }
    assertEquals(1, decodeFailures.size)
    val message = decodeFailures.single().msg
    assertFalse(message.contains(jwt))
    assertFalse(message.contains("eyJ"))
    assertFalse(message.contains("$"))
    assertFalse(message.contains("jwt"))
  }
}
