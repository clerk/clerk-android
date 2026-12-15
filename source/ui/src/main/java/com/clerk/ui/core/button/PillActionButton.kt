package com.clerk.ui.core.button

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.clerk.ui.core.dimens.dp1
import com.clerk.ui.core.dimens.dp14
import com.clerk.ui.core.dimens.dp2
import com.clerk.ui.core.dimens.dp8
import com.clerk.ui.core.extensions.withMediumWeight
import com.clerk.ui.theme.ClerkMaterialTheme

@Composable
internal fun PillActionButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  isEnabled: Boolean = true,
  isLoading: Boolean = false,
) {
  Surface(
    modifier = modifier.clickable(enabled = isEnabled && !isLoading, onClick = onClick),
    shape = ClerkMaterialTheme.shape,
    color = ClerkMaterialTheme.colors.background,
    border = BorderStroke(dp1, ClerkMaterialTheme.computedColors.buttonBorder),
    shadowElevation = dp2,
  ) {
    Row(
      modifier = Modifier.padding(horizontal = dp14, vertical = dp8),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(dp8),
    ) {
      if (isLoading) {
        CircularProgressIndicator(modifier = Modifier.size(dp14), strokeWidth = dp2)
      }
      Text(
        text = text,
        style = ClerkMaterialTheme.typography.bodySmall.withMediumWeight(),
        color =
          if (isEnabled) {
            ClerkMaterialTheme.colors.foreground
          } else {
            ClerkMaterialTheme.colors.mutedForeground
          },
      )
    }
  }
}
