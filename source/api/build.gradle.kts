plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.dokka)
  alias(libs.plugins.kotlin.plugin.serialization)
  alias(libs.plugins.mavenPublish)
}

android {
  namespace = "com.clerk.sdk"
  compileSdk = libs.versions.compileSdk.get().toInt()

  defaultConfig {
    minSdk = libs.versions.minSdk.get().toInt()
    buildConfigField("String", "SDK_VERSION", "\"${property("CLERK_API_VERSION")}\"")
    consumerProguardFiles("consumer-rules.pro")
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  testOptions { unitTests.isIncludeAndroidResources = true }

  buildTypes {
    debug { isMinifyEnabled = false }
    release { isMinifyEnabled = false }
  }

  buildFeatures { buildConfig = true }
  packaging {
    resources {
      excludes += "/META-INF/LICENSE.md"
      excludes += "/META-INF/NOTICE.md"
      excludes += "/META-INF/LICENSE-notice.md"
      excludes += "/META-INF/NOTICE"
      excludes += "/META-INF/LICENSE*"
    }
  }
}

kotlin { explicitApi() }

tasks.withType<Test>().configureEach {
  // Robolectric accesses FileDescriptor internals when initializing Android shared memory.
  jvmArgs("--add-opens=java.base/jdk.internal.access=ALL-UNNAMED")
  val updateContractBaseline =
    providers
      .gradleProperty("updateContractBaseline")
      .map { it.isEmpty() || it.toBoolean() }
      .getOrElse(false)
  systemProperty("updateContractBaseline", updateContractBaseline.toString())
  inputs
    .files("api/api.api")
    .withPropertyName("apiDump")
    .withPathSensitivity(PathSensitivity.RELATIVE)
  if (updateContractBaseline) {
    doNotTrackState("updateContractBaseline rewrites the baseline, which is not a declared output")
  }
}

dokka {
  moduleName.set("Clerk Android API")
  dokkaSourceSets.configureEach {
    includes.from(listOf("module.md"))
    reportUndocumented.set(true)
  }
  dokkaPublications.configureEach { suppressInheritedMembers.set(true) }
}

mavenPublishing {
  coordinates("com.clerk", "clerk-android-api", property("CLERK_API_VERSION") as String)
  publishToMavenCentral()
  // Skip signing for local publishing: ./gradlew publishToMavenLocal
  // -PRELEASE_SIGNING_ENABLED=false
  if (providers.gradleProperty("RELEASE_SIGNING_ENABLED").orNull != "false") {
    signAllPublications()
  }
  pom {
    name.set("Clerk Android API")
    description.set("Core API client for the Clerk Android SDK: authentication, sessions and users")
    inceptionYear.set("2025")
    url.set("https://github.com/clerk/clerk-android")
    licenses {
      license {
        name.set("MIT License")
        url.set("https://github.com/clerk/clerk-android/blob/main/LICENSE")
        distribution.set("https://github.com/clerk/clerk-android/blob/main/LICENSE")
      }
    }
    developers {
      developer {
        id.set("clerk")
        name.set("Clerk")
        url.set("https://clerk.com")
      }
    }
    scm {
      url.set("https://github.com/clerk/clerk-android")
      connection.set("scm:git:git://github.com/clerk/clerk-android.git")
      developerConnection.set("scm:git:ssh://github.com:clerk/clerk-android.git")
    }
  }
}

dependencies {
  constraints {
    implementation(libs.javax.inject)
  }

  api(libs.kotlinx.serialization)

  implementation(platform(libs.compose.bom))
  implementation(libs.androidx.appcompat)
  implementation(libs.androidx.biometric)
  implementation(libs.androidx.browser)
  implementation(libs.androidx.credentials)
  implementation(libs.androidx.lifecycle.process)
  implementation(libs.androidx.playServicesAuth)
  implementation(libs.google.identity)
  implementation(libs.jwt.decode)
  implementation(libs.kotlinx.coroutines)
  implementation(libs.okhttp)
  implementation(libs.okhttp.logging)
  implementation(libs.retrofit)
  implementation(libs.retrofit.kotlinx)

  compileOnly(libs.androidx.compose.foundation)

  testImplementation(platform(libs.compose.bom))
  testImplementation(libs.androidx.appcompat)
  testImplementation(libs.androidx.compose.foundation)
  testImplementation(libs.androidx.core)
  testImplementation(libs.junit)
  testImplementation(libs.kotlin.test)
  testImplementation(libs.kotlin.test.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.mockk)
  testImplementation(libs.nimbus.jose.jwt)
  testImplementation(libs.okhttp.mockwebserver)
  testImplementation(libs.okhttp.tls)
  testImplementation(libs.robolectric)
  testImplementation(libs.snakeyaml.engine)

  androidTestImplementation(platform(libs.compose.bom))
  androidTestImplementation(libs.androidx.compose.runtime)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.junit)
  androidTestImplementation(libs.kotlin.test)

  dokkaPlugin(libs.versioning.plugin)
}
