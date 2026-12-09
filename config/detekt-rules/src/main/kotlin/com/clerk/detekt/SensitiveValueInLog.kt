package com.clerk.detekt

import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassLiteralExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.psi.KtValueArgumentList

/**
 * Flags a log call that writes a token, secret, session ID, nonce, or raw redirect URI.
 *
 * The rule reads the names in each argument of `ClerkLogger`, `ClerkLog`, and `android.util.Log`
 * calls. A value passed through `SafeUriLog.describe` is allowed, and so is a value reduced to
 * something that can't leak it, such as its `size` or `::class`.
 */
class SensitiveValueInLog(config: Config = Config.empty) :
  Rule(
    config,
    "Logs must not contain tokens, secrets, session IDs, nonces, or full redirect URIs: " +
      "apps ship their logs to third parties.",
  ) {

  override fun visitCallExpression(expression: KtCallExpression) {
    super.visitCallExpression(expression)
    if (!expression.isLogCall()) return
    expression.valueArguments
      .mapNotNull { it.getArgumentExpression() }
      .flatMap { it.valueReferences() }
      .filter { it.isSensitive() }
      .forEach { reference ->
        report(
          Finding(
            Entity.from(reference),
            "'${reference.text}' may hold a token, secret, session ID, nonce, or redirect URI. " +
              "Log a non-sensitive summary instead, or pass a URI through SafeUriLog.describe.",
          )
        )
      }
  }

  private fun KtCallExpression.isLogCall(): Boolean {
    val receiver = (parent as? KtDotQualifiedExpression)?.receiverExpression?.text
    return receiver in LOGGERS && calleeExpression?.text in LOG_LEVELS
  }

  private fun KtExpression.valueReferences(): List<KtExpression> =
    PsiTreeUtil.collectElementsOfType(this, KtNameReferenceExpression::class.java)
      .map { it.outermostChain() }
      .distinct()
      .filterNot { it.isRedacted() }

  private fun KtExpression.outermostChain(): KtExpression {
    var chain: KtExpression = this
    while (true) {
      val parent = chain.parent
      chain =
        when {
          parent is KtQualifiedExpression -> parent
          parent is KtCallExpression && parent.calleeExpression == chain -> parent
          else -> return chain
        }
    }
  }

  private fun KtExpression.isRedacted(): Boolean =
    generateSequence<PsiElement>(this) { it.parent }
      .takeWhile { it !is KtCallExpression || !it.isLogCall() }
      .any { it is KtClassLiteralExpression || it.isSanitizerArgument() } ||
      lastSelector() in SAFE_SELECTORS

  private fun PsiElement.isSanitizerArgument(): Boolean {
    val call = (this as? KtValueArgumentList)?.parent as? KtCallExpression ?: return false
    val receiver = (call.parent as? KtDotQualifiedExpression)?.receiverExpression?.text
    return receiver == "SafeUriLog" && call.calleeExpression?.text == "describe"
  }

  private fun KtExpression.lastSelector(): String? =
    when (this) {
      is KtDotQualifiedExpression -> selectorExpression?.text?.substringBefore('(')
      is KtSafeQualifiedExpression -> selectorExpression?.text?.substringBefore('(')
      else -> null
    }

  private fun KtExpression.isSensitive(): Boolean {
    val name = withoutArguments().replace(Regex("[^A-Za-z.]"), "").lowercase()
    val words = name.split('.')
    return SENSITIVE_WORDS.any { word -> words.any { it.contains(word) } } ||
      name.endsWith("session.id") ||
      name.contains("sessionid")
  }

  private fun KtExpression.withoutArguments(): String {
    var stripped = text
    while (true) {
      val next = stripped.replace(Regex("\\([^()]*\\)"), "")
      if (next == stripped) return stripped
      stripped = next
    }
  }

  private companion object {
    val LOGGERS = setOf("ClerkLogger", "ClerkLog", "Log", "android.util.Log")
    val LOG_LEVELS = setOf("e", "w", "i", "d", "v", "wtf")
    val SENSITIVE_WORDS =
      setOf(
        "token",
        "jwt",
        "secret",
        "password",
        "nonce",
        "cookie",
        "authorization",
        "redirecturi",
        "redirecturl",
        "callbackuri",
        "callbackurl",
      )
    val SAFE_SELECTORS =
      setOf(
        "size",
        "length",
        "isEmpty",
        "isNotEmpty",
        "isNullOrEmpty",
        "isBlank",
        "isNotBlank",
        "isNullOrBlank",
        "logSummary",
        "simpleName",
      )
  }
}
