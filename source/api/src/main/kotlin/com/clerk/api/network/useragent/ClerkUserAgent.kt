package com.clerk.api.network.useragent

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.clerk.api.Constants

/**
 * Builds the User-Agent the SDK sends, such as `MyApp/1.2.0 (Linux; Android 15; Pixel 8)
 * ClerkAndroid/1.7.0`.
 *
 * Without it OkHttp sends its own `okhttp/<version>`, so Clerk names the device "OkHttp on unknown
 * operating system" in sign-in emails and calls the user's passkeys "OkHttp". Clerk reads the first
 * product as the app and the comment as the platform, as it does for a browser.
 */
internal object ClerkUserAgent {
  // Declared first: [value] reads it while the object initializes.
  private val TOKEN_CHARS: Set<Char> =
    (('a'..'z') + ('A'..'Z') + ('0'..'9') + "!#$%&'*+-.^_`|~".toList()).toSet()

  @Volatile
  var value: String = build(appToken = null, appVersion = null)
    private set

  fun configure(context: Context) {
    val packageManager = context.packageManager
    val label = runCatching {
      context.applicationInfo.loadLabel(packageManager).toString()
    }
      .getOrNull()
    val versionName =
      try {
        packageManager.getPackageInfo(context.packageName, 0).versionName
      } catch (_: PackageManager.NameNotFoundException) {
        null
      }
    value =
      build(
        appToken = token(label).ifEmpty { token(context.packageName) },
        appVersion = versionName?.let(::token),
      )
  }

  fun reset() {
    value = build(appToken = null, appVersion = null)
  }

  internal fun build(
    appToken: String?,
    appVersion: String?,
    androidRelease: String? = Build.VERSION.RELEASE,
    model: String? = Build.MODEL,
  ): String {
    val app =
      appToken
        ?.takeIf { it.isNotEmpty() }
        ?.let { name ->
          appVersion?.takeIf { it.isNotEmpty() }?.let { "$name/$it" } ?: name
        }
    val platform =
      listOfNotNull(
          "Linux",
          "Android" +
            (androidRelease?.let(::comment)?.takeIf { it.isNotEmpty() }?.let { " $it" } ?: ""),
          model?.let(::comment)?.takeIf { it.isNotEmpty() },
        )
        .joinToString("; ")
    val sdk = "ClerkAndroid/${token(Constants.Http.CURRENT_SDK_VERSION)}"
    return listOfNotNull(app, "($platform)", sdk).joinToString(" ")
  }

  /** Keeps the characters an HTTP token allows, which also keeps the header ASCII for OkHttp. */
  private fun token(value: String?): String = value.orEmpty().filter { it in TOKEN_CHARS }

  /** Keeps printable ASCII that can't end or nest the comment. */
  private fun comment(value: String): String =
    value.filter { it in ' '..'~' && it != '(' && it != ')' && it != '\\' && it != ';' }.trim()
}
