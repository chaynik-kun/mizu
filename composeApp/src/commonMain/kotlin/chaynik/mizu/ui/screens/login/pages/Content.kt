package chaynik.mizu.ui.screens.login.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import chaynik.mizu.icons.outlined.ChevronForward
import chaynik.mizu.icons.outlined.Logout
import chaynik.mizu.icons.outlined.Sort
import mizu.composeapp.generated.resources.info_login_tagline
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import com.kyant.capsule.ContinuousCapsule
import kotlinx.coroutines.launch
import mizu.composeapp.generated.resources.Res
import mizu.composeapp.generated.resources.action_log_in
import mizu.composeapp.generated.resources.action_log_out
import mizu.composeapp.generated.resources.error_login_credentials
import mizu.composeapp.generated.resources.error_login_generic
import mizu.composeapp.generated.resources.error_login_timeout
import mizu.composeapp.generated.resources.error_login_tls
import mizu.composeapp.generated.resources.error_login_unknown_host
import mizu.composeapp.generated.resources.info_click_to_retry
import mizu.composeapp.generated.resources.action_open_settings
import mizu.composeapp.generated.resources.info_app_version
import mizu.composeapp.generated.resources.jellyfin_logo
import mizu.composeapp.generated.resources.mizu_logo
import mizu.composeapp.generated.resources.subsonic_logo
import mizu.composeapp.generated.resources.notice_local_network_denied
import mizu.composeapp.generated.resources.option_custom_headers
import mizu.composeapp.generated.resources.subtitle_local_network_denied
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.koinInject
import chaynik.mizu.LocalNavStack
import chaynik.mizu.LocalPlatformContext
import chaynik.mizu.domain.manager.LoginManager
import chaynik.mizu.domain.manager.InitialSyncFailure
import chaynik.mizu.domain.manager.PermissionManager
import chaynik.mizu.domain.manager.PreferenceManager
import chaynik.mizu.domain.server.ServerType
import chaynik.mizu.icons.Icons
import chaynik.mizu.icons.outlined.Error
import chaynik.mizu.ui.components.common.FormButton
import chaynik.mizu.ui.components.dialogs.FormDialog
import chaynik.mizu.ui.core.LoginUiState
import chaynik.mizu.ui.navigation.Screen
import chaynik.mizu.ui.theme.defaultFont

@Composable
fun LoginScreenContent(innerPadding: PaddingValues) {
	val viewModel = koinInject<LoginManager>()
	val loginState by viewModel.loginState.collectAsStateWithLifecycle()

	val instanceState = viewModel.instanceState
	val usernameState = viewModel.usernameState
	val passwordState = viewModel.passwordState

	val isBusy = loginState is LoginUiState.Loading || loginState is LoginUiState.Syncing
	val needsInitialSync = loginState is LoginUiState.NeedsInitialSync
	val canEditCredentials = !isBusy && !needsInitialSync

	val haptics = LocalHapticFeedback.current
	val backStack = LocalNavStack.current
	val platformContext = LocalPlatformContext.current
	val focusManager = LocalFocusManager.current

	val instanceFocusRequester = remember { FocusRequester() }
	val usernameFocusRequester = remember { FocusRequester() }
	val passwordFocusRequester = remember { FocusRequester() }

	val permissionManager = koinInject<PermissionManager>()
	val preferenceManager = koinInject<PreferenceManager>()
	val loginScope = rememberCoroutineScope()
	var localNetworkDenied by rememberSaveable { mutableStateOf(false) }
	val login: () -> Unit = {
		loginScope.launch {
			if (!permissionManager.requestLocalNetworkPermission()) {
				localNetworkDenied = true
				return@launch
			}

			if (!viewModel.login()) {
				haptics.performHapticFeedback(HapticFeedbackType.Reject)
				when {
					viewModel.instanceError -> instanceFocusRequester.requestFocus()
					viewModel.usernameError -> usernameFocusRequester.requestFocus()
					viewModel.passwordError -> passwordFocusRequester.requestFocus()
				}
			}
		}
	}

	val colors = MaterialTheme.colorScheme
	Box(Modifier.fillMaxSize()) {
		Column(
			modifier = Modifier
				.fillMaxSize()
				.padding(innerPadding)
				.consumeWindowInsets(innerPadding)
				.imePadding()
				.verticalScroll(rememberScrollState())
				.padding(horizontal = 12.dp, vertical = 10.dp),
			horizontalAlignment = Alignment.CenterHorizontally
		) {
			LoginBrand()
			Spacer(Modifier.height(10.dp))
			Column(
				modifier = Modifier
					.widthIn(max = 480.dp)
					.fillMaxWidth()
					.background(
						brush = Brush.verticalGradient(listOf(
							lerp(colors.surfaceContainerHigh, colors.primary, 0.1f),
							colors.surfaceContainerLow
						)),
						shape = LoginPanelShape
					)
					.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp)
			) {
				Text(
					text = stringResource(Res.string.action_log_in),
					style = MaterialTheme.typography.titleLarge,
					fontWeight = FontWeight.SemiBold
				)
				Spacer(Modifier.height(8.dp))
				LoginServerPicker(viewModel.serverType, canEditCredentials) { viewModel.serverType = it }
				Spacer(Modifier.height(8.dp))
				LoginScreenError(loginUiState = loginState)
				if (loginState is LoginUiState.NeedsInitialSync) {
					Text(
						text = stringResource(when ((loginState as LoginUiState.NeedsInitialSync).failure) {
							InitialSyncFailure.AuthorizationRequired -> Res.string.error_login_credentials
							InitialSyncFailure.UnknownHost -> Res.string.error_login_unknown_host
							InitialSyncFailure.Timeout -> Res.string.error_login_timeout
							InitialSyncFailure.Tls -> Res.string.error_login_tls
							InitialSyncFailure.Generic, null -> Res.string.error_login_generic
						}),
						color = MaterialTheme.colorScheme.error
					)
				}

				LoginScreenFields(
					isBusy = !canEditCredentials,
					instanceState = instanceState,
					instanceError = viewModel.instanceError,
					instanceFocusRequester = instanceFocusRequester,
					onInstanceFocusChanged = { viewModel.validateInstance() },
					usernameState = usernameState,
					usernameError = viewModel.usernameError,
					usernameFocusRequester = usernameFocusRequester,
					onUsernameFocusChanged = { viewModel.validateUsername() },
					passwordState = passwordState,
					passwordError = viewModel.passwordError,
					passwordFocusRequester = passwordFocusRequester,
					onPasswordFocusChanged = { viewModel.validatePassword() },
					onLogin = login,
					allowInsecureHttp = preferenceManager.allowInsecureHttp,
					onAllowInsecureHttpChange = { preferenceManager.allowInsecureHttp = it }
				)
				Spacer(Modifier.height(10.dp))
				LoginHeadersRow(enabled = canEditCredentials, onClick = dropUnlessResumed {
					if (backStack.lastOrNull() != Screen.Login) return@dropUnlessResumed
					val account = viewModel.loginHeaderAccount()
					if (account != null) {
						focusManager.clearFocus(true)
						backStack.add(Screen.Settings.LoginCustomHeaders(account))
					} else if (viewModel.usernameState.text.isBlank() && viewModel.instanceState.text.isNotBlank()) {
						usernameFocusRequester.requestFocus()
					} else instanceFocusRequester.requestFocus()
				})
				Spacer(Modifier.height(8.dp))
				LoginScreenSyncStatus(loginUiState = loginState)
				Button(
					modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 50.dp),
					onClick = login,
					enabled = !isBusy,
					shape = ContinuousCapsule
				) {
					Icon(Icons.Outlined.Logout, null, Modifier.size(20.dp))
					Text(
						text = stringResource(if (needsInitialSync) Res.string.info_click_to_retry else Res.string.action_log_in),
						modifier = Modifier.padding(start = 8.dp),
						style = MaterialTheme.typography.titleMedium
					)
				}
				if (needsInitialSync) {
					TextButton(onClick = viewModel::logout, enabled = !isBusy, modifier = Modifier.fillMaxWidth()) {
						Text(stringResource(Res.string.action_log_out))
					}
				}
			}
			Text(
				text = stringResource(Res.string.info_app_version, platformContext.appVersion),
				style = MaterialTheme.typography.labelMedium,
				color = colors.onSurfaceVariant,
				modifier = Modifier.padding(top = 8.dp)
			)
		}
		LoginScreenProgress(
			modifier = Modifier.align(Alignment.TopCenter).padding(top = innerPadding.calculateTopPadding()),
			isBusy = isBusy,
			loginUiState = loginState
		)
	}

	if (localNetworkDenied) {
		FormDialog(
			onDismissRequest = { localNetworkDenied = false },
			icon = { Icon(Icons.Outlined.Error, null) },
			title = { Text(stringResource(Res.string.notice_local_network_denied)) },
			content = { Text(stringResource(Res.string.subtitle_local_network_denied)) },
			buttons = {
				FormButton(
					onClick = {
						localNetworkDenied = false
						permissionManager.openPermissionsSettings()
					}
				) {
					Text(stringResource(Res.string.action_open_settings))
				}
			}
		)
	}
}
@Composable
private fun LoginBrand() {
	Row(
		modifier = Modifier.widthIn(max = 480.dp),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(12.dp)
	) {
		Image(
			painter = painterResource(Res.drawable.mizu_logo),
			contentDescription = null,
			contentScale = ContentScale.Fit,
			modifier = Modifier.size(48.dp)
		)
		Column(Modifier.weight(1f, fill = false)) {
			Text(
				text = "Mizu",
				style = MaterialTheme.typography.headlineSmall,
				fontFamily = defaultFont(round = 100f),
				fontWeight = FontWeight.SemiBold
			)
			Text(
				text = stringResource(Res.string.info_login_tagline),
				style = MaterialTheme.typography.bodySmall,
				color = MaterialTheme.colorScheme.onSurfaceVariant
			)
		}
	}
}

@Composable
private fun LoginServerPicker(selectedType: ServerType, enabled: Boolean, onSelect: (ServerType) -> Unit) {
	val colors = MaterialTheme.colorScheme
	Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
		ServerType.entries.forEach { type ->
			val selected = type == selectedType
			val foreground = if (selected) colors.onPrimary else colors.onSurface
			Row(
				modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
					.clip(ContinuousCapsule)
					.background(if (selected) colors.primary else colors.surfaceContainer)
					.border(1.dp, if (selected) colors.primary else colors.outlineVariant, ContinuousCapsule)
					.selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = { onSelect(type) })
					.padding(horizontal = 6.dp, vertical = 8.dp),
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
			) {
				val jellyfin = type == ServerType.JELLYFIN
				Image(
					painter = painterResource(if (jellyfin) Res.drawable.jellyfin_logo else Res.drawable.subsonic_logo),
					contentDescription = null,
					modifier = Modifier.size(22.dp)
				)
				Text(
					text = if (jellyfin) "Jellyfin" else "Subsonic /\nNavidrome",
					modifier = Modifier.weight(1f, fill = false),
					color = foreground,
					textAlign = TextAlign.Center,
					style = if (jellyfin) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelMedium
				)
			}
		}
	}
}

@Composable
private fun LoginHeadersRow(enabled: Boolean, onClick: () -> Unit) {
	val colors = MaterialTheme.colorScheme
	Row(
		modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
			.clip(RoundedCornerShape(18.dp))
			.background(colors.surfaceContainerHigh)
			.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
			.padding(horizontal = 12.dp, vertical = 8.dp),
		horizontalArrangement = Arrangement.spacedBy(8.dp),
		verticalAlignment = Alignment.CenterVertically
	) {
		Icon(Icons.Outlined.Sort, null, Modifier.size(18.dp), tint = colors.primary)
		Text(stringResource(Res.string.option_custom_headers), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
		Icon(Icons.Outlined.ChevronForward, null, Modifier.size(18.dp), tint = colors.primary)
	}
}

private val LoginPanelShape = GenericShape { size, _ ->
	val w = size.width
	val h = size.height
	val radius = minOf(w * 0.1f, h * 0.12f)
	val dip = radius * 0.42f
	moveTo(0f, radius)
	quadraticTo(0f, 0f, radius, 0f)
	lineTo(w * 0.33f, 0f)
	cubicTo(w * 0.42f, 0f, w * 0.42f, dip, w * 0.51f, dip)
	lineTo(w - radius, dip)
	quadraticTo(w, dip, w, radius + dip)
	lineTo(w, h - radius)
	quadraticTo(w, h, w - radius, h)
	lineTo(radius, h)
	quadraticTo(0f, h, 0f, h - radius)
	close()
}