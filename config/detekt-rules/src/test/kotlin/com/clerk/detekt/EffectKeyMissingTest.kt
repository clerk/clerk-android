package com.clerk.detekt

import dev.detekt.test.lint
import org.junit.Assert.assertEquals
import org.junit.Test

class EffectKeyMissingTest {
  private val rule = EffectKeyMissing()

  @Test
  fun `flags parameters an effect reads without a key`() {
    val findings =
      rule.lint(
        """
        @Composable
        fun Screen(userId: String, onDone: () -> Unit) {
          LaunchedEffect(Unit) { load(userId); onDone() }
          DisposableEffect(userId) { register(userId, onDone); onDispose { } }
        }
        """
          .trimIndent()
      )

    assertEquals(
      listOf("userId", "onDone", "onDone"),
      findings.map { it.message.substringAfter('\'').substringBefore('\'') },
    )
  }

  @Test
  fun `allows keyed parameters and rememberUpdatedState`() {
    val findings =
      rule.lint(
        """
        @Composable
        fun Screen(userId: String, onDone: () -> Unit) {
          val currentOnDone by rememberUpdatedState(onDone)
          LaunchedEffect(userId) { load(userId); currentOnDone() }
          val state = produceState(initialValue = null, key1 = userId) { value = load(userId) }
          LaunchedEffect(userId) { finish(onDone = currentOnDone) }
        }

        @Composable
        fun Form(viewModel: FormViewModel, snackbarHostState: SnackbarHostState) {
          LaunchedEffect(Unit) { viewModel.errors.collect { snackbarHostState.showSnackbar(it) } }
        }

        fun notComposable(userId: String) {
          LaunchedEffect(Unit) { load(userId) }
        }
        """
          .trimIndent()
      )

    assertEquals(0, findings.size)
  }
}
