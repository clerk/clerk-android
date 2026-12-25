package com.clerk.api.network.useragent

import com.clerk.api.Constants
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ClerkUserAgentTest {
  private val sdk = "ClerkAndroid/${Constants.Http.CURRENT_SDK_VERSION}"

  @After
  fun tearDown() {
    ClerkUserAgent.reset()
  }

  @Test
  fun `build names the app, the platform and the SDK`() {
    assertEquals(
      "MyApp/1.2.0 (Linux; Android 15; Pixel 8) $sdk",
      ClerkUserAgent.build("MyApp", "1.2.0", androidRelease = "15", model = "Pixel 8"),
    )
  }

  @Test
  fun `build leaves out what it does not know`() {
    assertEquals(
      "(Linux; Android) $sdk",
      ClerkUserAgent.build(null, null, androidRelease = null, model = null),
    )
    assertEquals(
      "MyApp (Linux; Android 15) $sdk",
      ClerkUserAgent.build("MyApp", "", androidRelease = "15", model = ""),
    )
  }

  @Test
  fun `build keeps the comment from breaking`() {
    assertEquals(
      "App/1 (Linux; Android 15; Pixel 8 Pro 5G) $sdk",
      ClerkUserAgent.build("App", "1", androidRelease = "15", model = "Pixel 8 (Pro; 5G)é"),
    )
  }

  @Test
  fun `configure uses the app's label, falling back to its package name`() {
    ClerkUserAgent.configure(RuntimeEnvironment.getApplication())

    val value = ClerkUserAgent.value
    assertTrue(value, value.endsWith(sdk))
    assertTrue(value, value.contains("(Linux; Android"))
    assertTrue(value, value.all { it in ' '..'~' })
  }
}
