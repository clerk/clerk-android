package com.clerk.api.network.model.environment

import com.clerk.api.appversion.appVersionTestEnvironment
import com.clerk.api.network.ClerkApi
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class NativeDeviceBindingDecodingTest {
  @Test
  fun `reads each mode the instance reports`() {
    assertEquals(NativeDeviceBinding.OFF, decode(JsonPrimitive("off")))
    assertEquals(NativeDeviceBinding.OBSERVE, decode(JsonPrimitive("observe")))
    assertEquals(NativeDeviceBinding.ENFORCE, decode(JsonPrimitive("enforce")))
  }

  @Test
  fun `a missing, null or unknown mode is off`() {
    assertEquals(NativeDeviceBinding.OFF, decode(null))
    assertEquals(NativeDeviceBinding.OFF, decode(JsonNull))
    assertEquals(NativeDeviceBinding.OFF, decode(JsonPrimitive("strict")))
  }

  @Test
  fun `only observe and enforce bind devices`() {
    assertEquals(
      listOf(false, true, true),
      NativeDeviceBinding.entries.map { it.bindsDevices },
    )
  }

  @Test
  fun `the mode survives the cached environment`() {
    val environment =
      appVersionTestEnvironment().copy(nativeDeviceBinding = NativeDeviceBinding.ENFORCE)

    val cached =
      ClerkApi.json.decodeFromString(
        Environment.serializer(),
        ClerkApi.json.encodeToString(Environment.serializer(), environment),
      )

    assertEquals(NativeDeviceBinding.ENFORCE, cached.nativeDeviceBinding)
  }

  private fun decode(mode: JsonElement?): NativeDeviceBinding {
    val json = baseEnvironmentJson() - "native_device_binding"
    val withMode = if (mode == null) json else json + ("native_device_binding" to mode)
    return ClerkApi.json
      .decodeFromJsonElement(Environment.serializer(), JsonObject(withMode))
      .nativeDeviceBinding
  }

  private fun baseEnvironmentJson(): Map<String, JsonElement> =
    ClerkApi.json
      .encodeToJsonElement(Environment.serializer(), appVersionTestEnvironment())
      .jsonObject
}
