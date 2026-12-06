package com.clerk.ui.auth

import com.clerk.api.auth.types.Strategy
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.signin.SignIn
import com.clerk.api.signin.startingFirstFactor

private val emailStrategies = setOf(Strategy.EmailCode, Strategy.EmailLink)

internal fun SignIn.startingFirstFactorPreferring(
  emailStrategy: Strategy?,
  default: Factor? = startingFirstFactor,
): Factor? = default?.let { sameEmailFactor(it, emailStrategy) } ?: default

private fun SignIn.sameEmailFactor(emailFactor: Factor, strategy: Strategy?): Factor? {
  val swapsEmailStrategy =
    strategy in emailStrategies &&
      emailFactor.strategyType in emailStrategies &&
      emailFactor.strategyType != strategy
  if (!swapsEmailStrategy) return null

  return supportedFirstFactors.orEmpty().firstOrNull {
    it.strategyType == strategy && it.isForSameEmailAs(emailFactor)
  }
}

private fun Factor.isForSameEmailAs(other: Factor): Boolean {
  val bothHaveEmailAddressIds =
    !emailAddressId.isNullOrBlank() && !other.emailAddressId.isNullOrBlank()
  return if (bothHaveEmailAddressIds) {
    emailAddressId == other.emailAddressId
  } else {
    !safeIdentifier.isNullOrBlank() && safeIdentifier == other.safeIdentifier
  }
}
