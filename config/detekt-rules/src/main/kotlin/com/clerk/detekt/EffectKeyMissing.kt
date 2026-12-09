package com.clerk.detekt

import com.intellij.psi.util.PsiTreeUtil
import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtValueArgumentName
import org.jetbrains.kotlin.psi.ValueArgument

/**
 * Flags a parameter of a composable that a restartable effect reads without listing it as a key.
 *
 * Compose keeps running the effect started with the first value, so when the caller passes a new
 * value the effect keeps using the old one. Add the parameter to the effect's keys, or read it
 * through `rememberUpdatedState` when the effect must not restart. Parameters typed as a ViewModel
 * or a remembered state holder are skipped, because their identity stays the same for the life of
 * the screen.
 */
class EffectKeyMissing(config: Config = Config.empty) :
  Rule(
    config,
    "LaunchedEffect, DisposableEffect, and produceState must list every composable parameter " +
      "they read as a key, or read it through rememberUpdatedState.",
  ) {

  override fun visitNamedFunction(function: KtNamedFunction) {
    super.visitNamedFunction(function)
    if (function.annotationEntries.none { it.shortName?.asString() == "Composable" }) return
    val parameters =
      function.valueParameters
        .filterNot { parameter ->
          val type = parameter.typeReference?.text.orEmpty().removeSuffix("?")
          STABLE_HOLDER_SUFFIXES.any { type.endsWith(it) }
        }
        .mapNotNull { it.name }
        .toSet()
    if (parameters.isEmpty()) return
    PsiTreeUtil.collectElementsOfType(function, KtCallExpression::class.java)
      .filter { it.calleeExpression?.text in EFFECTS && it.nearestFunction() == function }
      .forEach { effect -> reportMissingKeys(effect, parameters) }
  }

  private fun reportMissingKeys(effect: KtCallExpression, parameters: Set<String>) {
    val bodyArgument = effect.bodyArgument() ?: return
    val body = bodyArgument.getArgumentExpression() ?: return
    val keys =
      effect.valueArguments
        .filter { it != bodyArgument && !effect.isInitialValue(it) }
        .flatMap { it.getArgumentExpression()?.referencedNames().orEmpty() }
        .toSet()
    PsiTreeUtil.collectElementsOfType(body, KtNameReferenceExpression::class.java)
      .filter { it.getReferencedName() in parameters && it.getReferencedName() !in keys }
      .filterNot { it.parent is KtValueArgumentName }
      .distinctBy { it.getReferencedName() }
      .forEach { reference ->
        report(
          Finding(
            Entity.from(reference),
            "${effect.calleeExpression?.text} reads '${reference.getReferencedName()}' but " +
              "doesn't list it as a key, so it keeps the first value. Add it to the keys, or " +
              "read it through rememberUpdatedState.",
          )
        )
      }
  }

  private fun KtCallExpression.bodyArgument(): ValueArgument? {
    val candidate =
      valueArguments.firstOrNull { it.getArgumentName()?.asName?.asString() in BODY_NAMES }
        ?: lambdaArguments.lastOrNull()
        ?: valueArguments.lastOrNull { it.getArgumentName() == null && !isInitialValue(it) }
    return candidate?.takeIf { it.getArgumentExpression() is KtLambdaExpression }
  }

  private fun KtCallExpression.isInitialValue(argument: ValueArgument): Boolean {
    if (calleeExpression?.text != "produceState") return false
    val name = argument.getArgumentName()?.asName?.asString()
    return name == "initialValue" || (name == null && argument == valueArguments.firstOrNull())
  }

  private fun KtElement.referencedNames(): List<String> =
    PsiTreeUtil.collectElementsOfType(this, KtNameReferenceExpression::class.java).map {
      it.getReferencedName()
    }

  private fun KtCallExpression.nearestFunction(): KtNamedFunction? =
    PsiTreeUtil.getParentOfType(this, KtNamedFunction::class.java)

  private companion object {
    val EFFECTS = setOf("LaunchedEffect", "DisposableEffect", "produceState")
    val BODY_NAMES = setOf("block", "effect", "producer")
    val STABLE_HOLDER_SUFFIXES =
      setOf(
        "ViewModel",
        "HostState",
        "ListState",
        "GridState",
        "ScrollState",
        "PagerState",
        "SheetState",
        "FocusRequester",
      )
  }
}
