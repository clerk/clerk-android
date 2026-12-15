package com.clerk.ui.core.menu

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics

internal fun Modifier.dropdownTrigger(
  expanded: Boolean,
  onExpandedChange: (Boolean) -> Unit,
): Modifier = semantics {
  role = Role.DropdownList
  if (expanded) {
    collapse {
      onExpandedChange(false)
      true
    }
  } else {
    expand {
      onExpandedChange(true)
      true
    }
  }
}
