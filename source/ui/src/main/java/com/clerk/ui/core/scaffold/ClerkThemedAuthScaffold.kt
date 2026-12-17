@file:Suppress("TooManyFunctions")

package com.clerk.ui.core.scaffold

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.clerk.api.Clerk
import com.clerk.api.session.Session
import com.clerk.api.user.User
import com.clerk.api.user.fullName
import com.clerk.ui.R
import com.clerk.ui.core.appbar.ClerkTopAppBar
import com.clerk.ui.core.button.standard.ClerkButton
import com.clerk.ui.core.button.standard.ClerkButtonConfiguration
import com.clerk.ui.core.button.standard.ClerkButtonDefaults
import com.clerk.ui.core.button.standard.buildButtonTokens
import com.clerk.ui.core.composition.LocalClerkLogoContent
import com.clerk.ui.core.dimens.dp1
import com.clerk.ui.core.dimens.dp12
import com.clerk.ui.core.dimens.dp16
import com.clerk.ui.core.dimens.dp18
import com.clerk.ui.core.dimens.dp24
import com.clerk.ui.core.dimens.dp32
import com.clerk.ui.core.dimens.dp36
import com.clerk.ui.core.dimens.dp8
import com.clerk.ui.core.error.ClerkErrorSnackbar
import com.clerk.ui.core.extensions.withMediumWeight
import com.clerk.ui.core.footer.SecuredByClerkView
import com.clerk.ui.core.header.HeaderTextView
import com.clerk.ui.core.header.HeaderType
import com.clerk.ui.core.input.ClerkTextField
import com.clerk.ui.core.spacers.Spacers
import com.clerk.ui.theme.ClerkMaterialTheme
import kotlinx.coroutines.launch

@Composable
internal fun ClerkThemedAuthScaffold(
  title: String,
  modifier: Modifier = Modifier,
  snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
  onBackPressed: () -> Unit = {},
  subtitle: String? = null,
  hasLogo: Boolean = true,
  topBarTitle: String? = null,
  hasBackButton: Boolean = true,
  usesHostBackAction: Boolean = false,
  trailingContent: (@Composable () -> Unit)? = null,
  identifier: String? = null,
  identifierEditable: Boolean = true,
  onClickIdentifier: () -> Unit = {},
  spacingAfterIdentifier: Dp = dp32,
  showSignedInUserButton: Boolean = true,
  content: @Composable () -> Unit,
) {
  val user = Clerk.userFlow.collectAsStateWithLifecycle().value
  val session = Clerk.sessionFlow.collectAsStateWithLifecycle().value
  val shouldShowLogo =
    shouldShowInstanceLogo(
      hasLogo = hasLogo,
      organizationLogoUrl = Clerk.organizationLogoUrl,
      hasCustomLogo = LocalClerkLogoContent.current != null,
    )
  var showSignedInAccountSheet by remember { mutableStateOf(false) }
  val displayName = user.displayName()
  val displayIdentifier = session?.publicUserData?.identifier ?: user?.username.orEmpty()
  val resolvedTrailingContent =
    trailingContent
      ?: signedInTrailingContent(
        showSignedInUserButton = showSignedInUserButton,
        user = user,
        session = session,
        onClick = { showSignedInAccountSheet = true },
      )
  val scaffoldConfig =
    AuthScaffoldConfig(
      title = title,
      subtitle = subtitle,
      identifier = identifier,
      identifierEditable = identifierEditable,
      onClickIdentifier = onClickIdentifier,
      spacingAfterIdentifier = spacingAfterIdentifier,
    )

  ClerkMaterialTheme {
    Scaffold(
      modifier = Modifier.then(modifier),
      snackbarHost = { ClerkErrorSnackbar(snackbarHostState) },
      topBar = {
        ClerkTopAppBar(
          backgroundColor = ClerkMaterialTheme.colors.background,
          onBackPressed = onBackPressed,
          hasLogo = shouldShowLogo,
          title = topBarTitle,
          hasBackButton = hasBackButton,
          usesHostBackAction = usesHostBackAction,
          trailingContent = resolvedTrailingContent,
        )
      },
    ) { innerPadding ->
      AuthScaffoldContent(innerPadding = innerPadding, config = scaffoldConfig, content = content)
    }

    AuthSignedInAccountSheetHost(
      user = user,
      showSignedInAccountSheet = showSignedInAccountSheet,
      displayName = displayName,
      displayIdentifier = displayIdentifier,
      onDismissRequest = { showSignedInAccountSheet = false },
    )
  }
}

@Composable
private fun AuthScaffoldContent(
  innerPadding: PaddingValues,
  config: AuthScaffoldConfig,
  content: @Composable () -> Unit,
) {
  Box(
    modifier =
      Modifier.fillMaxSize()
        .background(ClerkMaterialTheme.colors.background)
        .padding(innerPadding)
        .consumeWindowInsets(innerPadding)
        .imePadding()
        .verticalScroll(rememberScrollState()),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier =
        Modifier.widthIn(max = AuthContentMaxWidth)
          .fillMaxWidth()
          .padding(horizontal = dp18)
          .background(ClerkMaterialTheme.colors.background),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      HeaderTextView(text = config.title, type = HeaderType.Title)
      config.subtitle?.let {
        Spacers.Vertical.Spacer8()
        HeaderTextView(text = it, type = HeaderType.Subtitle)
      }
      config.identifier?.let {
        Spacers.Vertical.Spacer8()
        AuthIdentifierView(
          identifier = it,
          editable = config.identifierEditable,
          onClick = config.onClickIdentifier,
        )
      }
      Spacer(modifier = Modifier.height(config.spacingAfterIdentifier))
      content()
      Spacers.Vertical.Spacer32()
      SecuredByClerkView()
    }
  }
}

private val AuthContentMaxWidth = 480.dp

private data class AuthScaffoldConfig(
  val title: String,
  val subtitle: String?,
  val identifier: String?,
  val identifierEditable: Boolean,
  val onClickIdentifier: () -> Unit,
  val spacingAfterIdentifier: Dp,
)

@Composable
private fun AuthIdentifierView(identifier: String, editable: Boolean, onClick: () -> Unit) {
  val configuration =
    ClerkButtonDefaults.configuration(
      style = ClerkButtonConfiguration.ButtonStyle.Secondary,
      emphasis = ClerkButtonConfiguration.Emphasis.High,
    )

  if (editable) {
    ClerkButton(
      paddingValues = PaddingValues(horizontal = dp8),
      modifier = Modifier.defaultMinSize(minWidth = 120.dp),
      text = identifier,
      onClick = onClick,
      isEnabled = true,
      configuration = configuration,
      icons =
        ClerkButtonDefaults.icons(
          trailingIcon = R.drawable.ic_edit,
          trailingIconColor = ClerkMaterialTheme.colors.mutedForeground,
        ),
    )
  } else {
    val tokens = buildButtonTokens(config = configuration, isPressed = false)
    Surface(
      modifier = Modifier.defaultMinSize(minWidth = 120.dp).height(tokens.height),
      shape = ClerkMaterialTheme.shape,
      color = tokens.backgroundColor,
      border = BorderStroke(dp1, ClerkMaterialTheme.colors.shadow.copy(alpha = 0.08f)),
    ) {
      Row(
        modifier = Modifier.padding(horizontal = dp8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
      ) {
        Text(
          text = identifier,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          style = tokens.textStyle,
          color = tokens.foreground,
        )
      }
    }
  }
}

private fun signedInTrailingContent(
  showSignedInUserButton: Boolean,
  user: User?,
  session: Session?,
  onClick: () -> Unit,
): (@Composable () -> Unit)? {
  if (user == null || !shouldShowSignedInUserButton(showSignedInUserButton, session?.status)) {
    return null
  }
  return { AuthSignedInAvatarButton(imageUrl = user.imageUrl, onClick = onClick) }
}

private fun User?.displayName(): String {
  return this?.fullName().orEmpty().takeIf { it.isNotBlank() } ?: this?.username.orEmpty()
}

@Composable
private fun AuthSignedInAvatarButton(
  imageUrl: String?,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val avatarModel =
    remember(imageUrl, context) {
      ImageRequest.Builder(context).data(imageUrl).crossfade(true).build()
    }

  IconButton(modifier = modifier, onClick = onClick) {
    AsyncImage(
      modifier = Modifier.size(dp36).clip(CircleShape),
      model = avatarModel,
      contentDescription = stringResource(R.string.user_avatar),
      contentScale = ContentScale.Crop,
      fallback = painterResource(id = R.drawable.ic_profile),
      onError = {},
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AuthSignedInAccountSheet(
  imageUrl: String?,
  displayName: String,
  displayIdentifier: String,
  onDismissRequest: () -> Unit,
) {
  val context = LocalContext.current
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  val scope = rememberCoroutineScope()
  val avatarModel =
    remember(imageUrl, context) {
      ImageRequest.Builder(context).data(imageUrl).crossfade(true).build()
    }

  ModalBottomSheet(
    onDismissRequest = onDismissRequest,
    sheetState = sheetState,
    containerColor = ClerkMaterialTheme.colors.background,
    contentColor = ClerkMaterialTheme.colors.foreground,
  ) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = dp24, vertical = dp16)) {
      SignedInAccountSheetHeader(
        avatarModel = avatarModel,
        displayName = displayName,
        displayIdentifier = displayIdentifier,
      )
      Spacers.Vertical.Spacer12()
      HorizontalDivider(color = ClerkMaterialTheme.computedColors.border)
      SignOutActionRow {
        val sessionId = Clerk.session?.id ?: return@SignOutActionRow
        scope.launch {
          Clerk.auth.signOut(sessionId = sessionId)
          sheetState.hide()
          onDismissRequest()
        }
      }
    }
  }
}

@Composable
private fun AuthSignedInAccountSheetHost(
  user: User?,
  showSignedInAccountSheet: Boolean,
  displayName: String,
  displayIdentifier: String,
  onDismissRequest: () -> Unit,
) {
  if (showSignedInAccountSheet && user != null) {
    AuthSignedInAccountSheet(
      imageUrl = user.imageUrl,
      displayName = displayName,
      displayIdentifier = displayIdentifier,
      onDismissRequest = onDismissRequest,
    )
  }
}

@Composable
private fun SignedInAccountSheetHeader(
  avatarModel: ImageRequest,
  displayName: String,
  displayIdentifier: String,
) {
  Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    AsyncImage(
      modifier = Modifier.size(dp36).clip(CircleShape),
      model = avatarModel,
      contentDescription = stringResource(R.string.user_avatar),
      contentScale = ContentScale.Crop,
      fallback = painterResource(id = R.drawable.ic_profile),
      onError = {},
    )
    Column(modifier = Modifier.weight(1f).padding(start = dp12)) {
      if (displayName.isNotBlank()) {
        Text(
          text = displayName,
          style = ClerkMaterialTheme.typography.bodyLarge.withMediumWeight(),
          color = ClerkMaterialTheme.colors.foreground,
        )
      }
      if (displayIdentifier.isNotBlank()) {
        Text(
          text = displayIdentifier,
          style = ClerkMaterialTheme.typography.bodyMedium,
          color = ClerkMaterialTheme.colors.mutedForeground,
        )
      }
    }
  }
}

@Composable
private fun SignOutActionRow(onClick: () -> Unit) {
  Row(
    modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = dp16),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      painter = painterResource(id = R.drawable.ic_sign),
      contentDescription = null,
      tint = ClerkMaterialTheme.colors.mutedForeground,
    )
    Text(
      modifier = Modifier.padding(start = dp12),
      text = stringResource(R.string.log_out),
      style = ClerkMaterialTheme.typography.bodyLarge.withMediumWeight(),
      color = ClerkMaterialTheme.colors.foreground,
    )
  }
}

@PreviewLightDark
@Composable
private fun PreviewClerkThemedAuthScaffold() {
  ClerkThemedAuthScaffold(
    onBackPressed = {},
    title = "Welcome back",
    subtitle = "Sign in to continue",
    identifier = "sam@clerk.dev",
  ) {
    ClerkTextField(value = "", onValueChange = {})
  }
}
