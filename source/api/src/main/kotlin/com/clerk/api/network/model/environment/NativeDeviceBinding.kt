package com.clerk.api.network.model.environment

import com.clerk.api.network.serialization.UnknownFallbackEnumSerializer
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KeepGeneratedSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@OptIn(ExperimentalSerializationApi::class)
@KeepGeneratedSerializer
@Serializable(with = NativeDeviceBinding.Serializer::class)
internal enum class NativeDeviceBinding {
  @SerialName("off") OFF,
  @SerialName("observe") OBSERVE,
  @SerialName("enforce") ENFORCE;

  val bindsDevices: Boolean
    get() = this != OFF

  internal object Serializer :
    UnknownFallbackEnumSerializer<NativeDeviceBinding>(generatedSerializer(), OFF)
}
