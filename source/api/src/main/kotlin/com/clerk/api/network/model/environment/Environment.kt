package com.clerk.api.network.model.environment

import com.clerk.api.network.ClerkApi
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.serialization.ClerkResult
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class Environment(
  @SerialName("auth_config") val authConfig: AuthConfig,
  @SerialName("display_config") val displayConfig: DisplayConfig,
  @SerialName("user_settings") val userSettings: UserSettings,
  @SerialName("organization_settings")
  val organizationSettings: OrganizationSettings = OrganizationSettings(),
  @SerialName("commerce_settings") val commerceSettings: CommerceSettings = CommerceSettings(),
  @Serializable(with = NativeAppSettingsOrDefaultSerializer::class)
  @SerialName("native_app_settings")
  val nativeAppSettings: NativeAppSettings = NativeAppSettings(),
  @SerialName("native_device_binding")
  val nativeDeviceBinding: NativeDeviceBinding = NativeDeviceBinding.OFF,
) {
  val passkeyIsEnabled: Boolean
    get() = userSettings.attributes.any { (key, value) -> key == "passkey" && value.enabled }

  /**
   * Whether the instance accepts a passkey as a first factor when signing in. An instance can
   * enable passkeys for registration and verification while leaving them out of the sign-in
   * factors, so this is narrower than [passkeyIsEnabled].
   */
  val passkeyFirstFactorIsEnabled: Boolean
    get() =
      userSettings.attributes.any { (key, value) ->
        key == "passkey" && value.enabled && value.usedForFirstFactor
      }

  val mfaIsEnabled: Boolean
    get() = userSettings.attributes.any { (_, value) -> value.enabled && value.usedForSecondFactor }

  val mfaAuthenticatorAppIsEnabled: Boolean
    get() =
      userSettings.attributes["authenticator_app"]?.enabled == true &&
        userSettings.attributes["authenticator_app"]?.usedForSecondFactor == true

  val passwordIsEnabled: Boolean
    get() = userSettings.attributes.any { (key, value) -> key == "password" && value.enabled }

  val usernameIsEnabled: Boolean
    get() = userSettings.attributes.any { (key, value) -> key == "username" && value.enabled }

  val firstNameIsEnabled: Boolean
    get() = userSettings.attributes.any { (key, value) -> key == "first_name" && value.enabled }

  val lastNameIsEnabled: Boolean
    get() = userSettings.attributes.any { (key, value) -> key == "last_name" && value.enabled }

  val emailIsEnabled: Boolean
    get() = userSettings.attributes["email_address"]?.enabled == true

  val phoneNumberIsEnabled: Boolean
    get() = userSettings.attributes["phone_number"]?.enabled == true

  val emailIsImmutable: Boolean
    get() = userSettings.attributes["email_address"]?.immutable == true

  val phoneNumberIsImmutable: Boolean
    get() = userSettings.attributes["phone_number"]?.immutable == true

  val usernameIsImmutable: Boolean
    get() = userSettings.attributes["username"]?.immutable == true

  val mfaPhoneCodeIsEnabled: Boolean
    get() =
      userSettings.attributes.any { (key, value) ->
        key == "phone_number" && value.enabled && value.usedForSecondFactor
      }

  val mfaBackupCodeIsEnabled: Boolean
    get() =
      userSettings.attributes.any { (key, value) ->
        key == "backup_code" && value.enabled && value.usedForSecondFactor
      }

  val biometricSignInIsEnabled: Boolean
    get() = authConfig.nativeSettings.apiEnabled && authConfig.nativeSettings.biometricSignInEnabled

  val biometricCredentialPromptAfterSignInIsEnabled: Boolean
    get() =
      biometricSignInIsEnabled &&
        authConfig.nativeSettings.biometricCredentialPromptAfterSignInEnabled

  val biometricCredentialPromptAfterSignUpIsEnabled: Boolean
    get() =
      biometricSignInIsEnabled &&
        authConfig.nativeSettings.biometricCredentialPromptAfterSignUpEnabled

  companion object {
    suspend fun get(): ClerkResult<Environment, ClerkErrorResponse> = ClerkApi.environment.get()
  }
}

internal fun Environment.enabledFirstFactorAttributes(): List<String> {
  return userSettings.attributes
    .filter { it.value.enabled && it.value.usedForFirstFactor }
    .keys
    .toList()
}
