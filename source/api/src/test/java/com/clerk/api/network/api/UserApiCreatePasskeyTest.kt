package com.clerk.api.network.api

import com.clerk.api.network.ClerkApi
import com.clerk.api.network.serialization.ClerkApiResultCallAdapterFactory
import com.clerk.api.network.serialization.ClerkApiResultConverterFactory
import com.clerk.api.network.serialization.ClerkResult
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class UserApiCreatePasskeyTest {
  private val requests = mutableListOf<Request>()

  private val userApi: UserApi =
    Retrofit.Builder()
      .baseUrl("https://clerk.example.com/v1/")
      .client(
        OkHttpClient.Builder()
          .addInterceptor { chain ->
            requests += chain.request()
            Response.Builder()
              .request(chain.request())
              .protocol(Protocol.HTTP_1_1)
              .code(200)
              .message("OK")
              .body(PASSKEY.toResponseBody(JSON))
              .build()
          }
          .build()
      )
      .addCallAdapterFactory(ClerkApiResultCallAdapterFactory)
      .addConverterFactory(ClerkApiResultConverterFactory)
      .addConverterFactory(ClerkApi.json.asConverterFactory(JSON))
      .build()
      .create(UserApi::class.java)

  @Test
  fun `restore key registration sends restore_key`() = runTest {
    val result = userApi.createPasskey(restoreKey = true, sessionId = "sess_123")

    assertTrue(result is ClerkResult.Success)
    val request = requests.single()
    assertEquals("/v1/me/passkeys", request.url.encodedPath)
    assertEquals("sess_123", request.url.queryParameter("_clerk_session_id"))
    assertEquals("restore_key=true", request.bodyText())
  }

  @Test
  fun `regular passkey registration sends an empty form`() = runTest {
    val result = userApi.createPasskey(sessionId = "sess_123")

    assertTrue(result is ClerkResult.Success)
    assertEquals("", requests.single().bodyText())
  }

  private fun Request.bodyText(): String = Buffer().also { body!!.writeTo(it) }.readUtf8()

  private companion object {
    val JSON = "application/json; charset=utf-8".toMediaType()
    const val PASSKEY =
      """{"response":{"object":"passkey","id":"idn_123","name":"Passkey","created_at":0,"updated_at":0}}"""
  }
}
