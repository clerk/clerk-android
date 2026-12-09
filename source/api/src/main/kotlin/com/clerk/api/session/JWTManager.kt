package com.clerk.api.session

import com.auth0.android.jwt.JWT

/** Abstracts the creation of a JWT object. Used for testing purposes. */
internal interface JWTManager {
  fun createFromString(jwt: String): JWT
}

internal class JWTManagerImpl : JWTManager {
  override fun createFromString(jwt: String): JWT {
    return JWT(jwt)
  }
}

internal fun JWTManager.featuresClaim(jwt: String): String {
  return try {
    createFromString(jwt).getClaim("fea").asString().orEmpty()
  } catch (_: Exception) {
    ""
  }
}

internal fun JWTManager.plansClaim(jwt: String): String {
  return try {
    createFromString(jwt).getClaim("pla").asString().orEmpty()
  } catch (_: Exception) {
    ""
  }
}

internal fun JWTManager.factorVerificationAgeClaim(jwt: String): List<Int>? {
  return try {
    val claim = createFromString(jwt).getClaim("fva")
    val values =
      claim.asList(Integer::class.java)?.map { it.toInt() }
        ?: claim.asList(java.lang.Long::class.java)?.map { it.toInt() }
    values?.takeIf { it.size == 2 }
  } catch (_: Exception) {
    null
  }
}

internal fun JWTManager.issuedAtMillis(jwt: String): Long? {
  return try {
    createFromString(jwt).issuedAt?.time
  } catch (_: Exception) {
    null
  }
}

private const val MILLIS_PER_MINUTE = 60_000L

internal fun ageFactorVerification(
  factorVerificationAge: List<Int>,
  issuedAtMillis: Long?,
  nowMillis: Long,
  estimate: FactorAgeEstimate = FactorAgeEstimate.ROUNDED_DOWN,
): List<Int>? {
  if (issuedAtMillis == null) {
    return factorVerificationAge.takeIf { estimate == FactorAgeEstimate.ROUNDED_DOWN }
  }
  val elapsedMillis = (nowMillis - issuedAtMillis).coerceAtLeast(0L)
  val elapsedMinutes =
    when (estimate) {
      FactorAgeEstimate.ROUNDED_DOWN -> (elapsedMillis / MILLIS_PER_MINUTE).toInt()
      FactorAgeEstimate.OLDEST_POSSIBLE -> oldestPossibleExtraMinutes(elapsedMillis)
    }
  return factorVerificationAge.map { age -> if (age >= 0) age + elapsedMinutes else age }
}

// Clerk's backend floors fva to whole minutes when it issues the token, so a real age is under
// (fva + 1) minutes plus the time since iat. Rounding that time up to whole minutes makes
// `afterMinutes > fva + extra` hold exactly when that bound is within afterMinutes.
private fun oldestPossibleExtraMinutes(elapsedMillis: Long): Int =
  ((elapsedMillis + MILLIS_PER_MINUTE - 1) / MILLIS_PER_MINUTE).toInt()
