package com.clerk.snapshot.auth

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import com.android.resources.NightMode
import com.android.resources.ScreenOrientation
import com.clerk.api.Clerk
import com.clerk.api.sso.OAuthProvider
import com.clerk.ui.auth.AuthStartViewHelper
import com.clerk.ui.auth.AuthStartViewImpl
import com.clerk.ui.auth.AuthStartViewModel
import com.clerk.ui.auth.FixedAuthStartConfig
import com.clerk.ui.auth.PreviewAuthStateProvider
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class AuthLargeScreenSnapshotTest(private val device: Device) {

  enum class Device(val config: DeviceConfig) {
    Tablet(DeviceConfig.PIXEL_TABLET),
    UnfoldedFoldable(DeviceConfig.PIXEL_9_PRO_FOLD),
    PhoneLandscape(
      DeviceConfig.PIXEL_6_PRO.copy(
        screenWidth = DeviceConfig.PIXEL_6_PRO.screenHeight,
        screenHeight = DeviceConfig.PIXEL_6_PRO.screenWidth,
        orientation = ScreenOrientation.LANDSCAPE,
      )
    ),
  }

  @get:Rule
  val paparazzi =
    Paparazzi(
      deviceConfig = device.config.copy(locale = "en", nightMode = NightMode.NOTNIGHT),
      theme = "android:Theme.Material.Light.NoActionBar",
      renderingMode = SessionParams.RenderingMode.NORMAL,
    )

  @Before
  fun setUp() {
    Clerk.customTheme = null
  }

  @After
  fun tearDown() {
    Clerk.customTheme = null
  }

  @Test
  fun authStartFitsLargeScreen() {
    val authViewHelper =
      AuthStartViewHelper(
        FixedAuthStartConfig(
          enabledFirstFactorAttributes = listOf("email_address"),
          authenticatableSocialProviders = listOf(OAuthProvider.GOOGLE, OAuthProvider.APPLE),
          applicationName = "Acme Co",
        )
      )
    val authStartViewModel = AuthStartViewModel()

    paparazzi.snapshot(name = device.name) {
      PreviewAuthStateProvider {
        AuthStartViewImpl(
          modifier = Modifier.fillMaxSize(),
          authViewHelper = authViewHelper,
          isDismissible = false,
          onDismiss = {},
          onAuthComplete = {},
          authStartViewModel = authStartViewModel,
        )
      }
    }
  }

  companion object {
    @JvmStatic @Parameterized.Parameters(name = "{0}") fun devices() = Device.entries
  }
}
