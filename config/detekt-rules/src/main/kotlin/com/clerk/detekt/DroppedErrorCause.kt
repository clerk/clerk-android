package com.clerk.detekt

import com.intellij.psi.util.PsiTreeUtil
import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtThrowExpression

/**
 * Flags a catch clause that turns the caught exception into a `ClerkResult` failure or a new
 * exception without passing the caught exception along, which loses its type, message, and stack
 * trace.
 */
class DroppedErrorCause(config: Config = Config.empty) :
  Rule(
    config,
    "A failure built from a caught exception must keep that exception, so its cause and details " +
      "reach the caller and the logs.",
  ) {

  override fun visitCatchSection(catchClause: KtCatchClause) {
    super.visitCatchSection(catchClause)
    val name = catchClause.catchParameter?.name?.takeUnless { it == "_" }
    val body = catchClause.catchBody
    if (name == null || body == null || body.references(name)) return
    val replacement = body.failureBuilder() ?: return
    report(
      Finding(
        Entity.from(replacement),
        "This replaces the caught '$name' without passing it on. Pass '$name' as the cause, or " +
          "use ClerkResult.unknownFailure($name).",
      )
    )
  }

  private fun KtExpression.failureBuilder(): KtExpression? =
    PsiTreeUtil.collectElementsOfType(this, KtCallExpression::class.java).firstOrNull {
      it.calleeExpression?.text in FAILURE_BUILDERS
    } ?: PsiTreeUtil.findChildOfType(this, KtThrowExpression::class.java)

  private fun KtExpression.references(name: String): Boolean =
    PsiTreeUtil.collectElementsOfType(this, KtNameReferenceExpression::class.java).any {
      it.getReferencedName() == name
    }

  private companion object {
    val FAILURE_BUILDERS = setOf("apiFailure", "httpFailure", "unknownFailure", "Failure")
  }
}
