package com.clerk.ui.core.menu

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.stringResource
import com.clerk.ui.R

@Composable
@ReadOnlyComposable
internal fun menuStateDescription(expanded: Boolean): String =
  stringResource(if (expanded) R.string.menu_expanded else R.string.menu_collapsed)
