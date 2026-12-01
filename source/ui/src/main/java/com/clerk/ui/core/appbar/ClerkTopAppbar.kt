package com.clerk.ui.core.appbar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.PreviewLightDark
import com.clerk.api.Clerk
import com.clerk.api.ui.ClerkDesign
import com.clerk.api.ui.ClerkTheme
import com.clerk.ui.R
import com.clerk.ui.core.avatar.OrganizationLogo
import com.clerk.ui.core.composition.LocalClerkLogoContent
import com.clerk.ui.core.dimens.dp12
import com.clerk.ui.core.dimens.dp24
import com.clerk.ui.core.dimens.dp48
import com.clerk.ui.core.dimens.dp6
import com.clerk.ui.core.dimens.dp68
import com.clerk.ui.core.dimens.dp8
import com.clerk.ui.core.extensions.withMediumWeight
import com.clerk.ui.navigation.LocalClerkHostBackAction
import com.clerk.ui.theme.ClerkMaterialTheme

@Composable
internal fun ClerkTopAppBar(
  onBackPressed: () -> Unit,
  modifier: Modifier = Modifier,
  hasLogo: Boolean = true,
  hasBackButton: Boolean = true,
  usesHostBackAction: Boolean = false,
  title: String? = null,
  backgroundColor: Color? = null,
  clerkTheme: ClerkTheme? = null,
  logoUrl: String? = Clerk.organizationLogoUrl,
  contentPadding: PaddingValues = PaddingValues(),
  trailingContent: (@Composable () -> Unit)? = null,
) {
  val handleBackPressed =
    resolveBackAction(
      hasBackButton = hasBackButton,
      usesHostBackAction = usesHostBackAction,
      onBackPressed = onBackPressed,
      hostBackAction = LocalClerkHostBackAction.current,
    )
  val showsBackButton = handleBackPressed != null

  ClerkMaterialTheme(clerkTheme = clerkTheme) {
    val resolvedBackgroundColor = backgroundColor ?: ClerkMaterialTheme.colors.muted
    Box(modifier = Modifier.fillMaxWidth().then(modifier).background(resolvedBackgroundColor)) {
      Spacer(
        Modifier.fillMaxWidth()
          .background(resolvedBackgroundColor)
          .windowInsetsTopHeight(WindowInsets.statusBars)
      )

      Row(
        modifier =
          Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(contentPadding)
            .padding(vertical = dp8),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        val customLogo = LocalClerkLogoContent.current
        val logoContent: (@Composable () -> Unit)? =
          if (hasLogo) {
            customLogo ?: { OrganizationLogo(clerkTheme = clerkTheme, imageUrl = logoUrl) }
          } else {
            null
          }
        if (trailingContent != null) {
          TopBarWithTrailingContent(
            hasBackButton = showsBackButton,
            onBackPressed = handleBackPressed ?: onBackPressed,
            title = title,
            logoContent = logoContent,
            trailingContent = trailingContent,
          )
        } else {
          TopBarWithLogo(
            hasBackButton = showsBackButton,
            onBackPressed = handleBackPressed ?: onBackPressed,
            title = title,
            logoContent = logoContent,
          )
        }
      }
    }
  }
}

@Composable
private fun RowScope.TopBarWithTrailingContent(
  hasBackButton: Boolean,
  onBackPressed: () -> Unit,
  title: String?,
  logoContent: (@Composable () -> Unit)?,
  trailingContent: @Composable () -> Unit,
) {
  Box(
    modifier = Modifier.size(width = dp68 + dp12, height = dp48),
    contentAlignment = Alignment.CenterStart,
  ) {
    BackButton(hasBackButton = hasBackButton, onBackPressed = onBackPressed)
  }
  Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
    if (title != null) {
      TopBarTitle(title)
    } else {
      logoContent?.invoke()
    }
  }
  Box(
    modifier = Modifier.size(width = dp68 + dp6, height = dp48),
    contentAlignment = Alignment.CenterEnd,
  ) {
    trailingContent()
  }
  Spacer(Modifier.width(dp6))
}

@Composable
private fun RowScope.TopBarWithLogo(
  hasBackButton: Boolean,
  onBackPressed: () -> Unit,
  title: String?,
  logoContent: (@Composable () -> Unit)?,
) {
  BackButton(hasBackButton = hasBackButton, onBackPressed = onBackPressed)
  Spacer(Modifier.weight(1f))
  TopBarTitle(title)
  logoContent?.invoke()
  Spacer(Modifier.weight(1f))
  if (hasBackButton) {
    Spacer(Modifier.size(dp48))
  }
}

@Composable
private fun BackButton(hasBackButton: Boolean, onBackPressed: () -> Unit) {
  if (hasBackButton) {
    IconButton(onClick = onBackPressed) {
      Icon(
        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
        contentDescription = stringResource(R.string.back),
        tint = ClerkMaterialTheme.colors.foreground,
      )
    }
  }
}

@Composable
private fun TopBarTitle(title: String?) {
  title?.let {
    Text(
      text = it,
      modifier = Modifier.semantics { heading() },
      style = ClerkMaterialTheme.typography.titleLarge.withMediumWeight(),
      color = ClerkMaterialTheme.colors.foreground,
    )
  }
}

@PreviewLightDark
@Composable
private fun PreviewClerkTopAppBarr() {
  ClerkMaterialTheme {
    Box(modifier = Modifier.background(color = ClerkMaterialTheme.colors.background)) {
      ClerkTopAppBar(onBackPressed = {})
    }
  }
}

@PreviewLightDark
@Composable
private fun Preview() {
  ClerkMaterialTheme {
    Box(modifier = Modifier.background(color = ClerkMaterialTheme.colors.background)) {
      ClerkTopAppBar(onBackPressed = {}, hasBackButton = false)
    }
  }
}

@PreviewLightDark
@Composable
private fun PreviewLogoMaxHeightOverride() {
  ClerkMaterialTheme {
    Box(modifier = Modifier.background(color = ClerkMaterialTheme.colors.background)) {
      ClerkTopAppBar(
        onBackPressed = {},
        hasBackButton = false,
        clerkTheme = ClerkTheme(design = ClerkDesign(logoMaxHeight = dp24)),
      )
    }
  }
}

@PreviewLightDark
@Composable
private fun PreviewCustomLogo() {
  ClerkMaterialTheme {
    Box(modifier = Modifier.background(color = ClerkMaterialTheme.colors.background)) {
      CompositionLocalProvider(
        LocalClerkLogoContent provides
          {
            Text(
              text = "Custom logo",
              style = ClerkMaterialTheme.typography.titleLarge.withMediumWeight(),
              color = ClerkMaterialTheme.colors.foreground,
            )
          }
      ) {
        ClerkTopAppBar(onBackPressed = {}, hasBackButton = false)
      }
    }
  }
}

@PreviewLightDark
@Composable
private fun PreviewTitle() {
  ClerkMaterialTheme {
    Box(modifier = Modifier.background(color = ClerkMaterialTheme.colors.background)) {
      ClerkTopAppBar(
        onBackPressed = {},
        hasBackButton = true,
        backgroundColor = ClerkMaterialTheme.colors.danger,
        title = "Add email address",
        hasLogo = false,
      )
    }
  }
}
