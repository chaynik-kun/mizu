package chaynik.mizu.ui.components.sheets

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import chaynik.mizu.domain.manager.ExternalPlaybackManager
import chaynik.mizu.domain.manager.PermissionManager
import chaynik.mizu.domain.models.*
import mizu.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaybackTargetSheet(onDismissRequest: () -> Unit) {
	val manager = koinInject<ExternalPlaybackManager>()
	val permissions = koinInject<PermissionManager>()
	val state by manager.state.collectAsState()
	val scope = rememberCoroutineScope()
	var discoveryAllowed by remember { mutableStateOf<Boolean?>(null) }
	LaunchedEffect(permissions) { discoveryAllowed = permissions.requestLocalNetworkPermission() }
	DisposableEffect(manager, discoveryAllowed) {
		manager.setDiscoveryActive(discoveryAllowed == true)
		onDispose { manager.setDiscoveryActive(false) }
	}
	val selectTarget: (PlaybackTarget) -> Unit = { target ->
		scope.launch {
			manager.connect(target)
			val result = manager.state.value
			if (result.activeTarget == target && result.errorMessage == null) onDismissRequest()
		}
	}
	ModalBottomSheet(onDismissRequest = onDismissRequest) {
		Column(Modifier.fillMaxWidth().padding(bottom = 28.dp)) {
			Text(stringResource(Res.string.title_play_on), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(24.dp, 8.dp, 24.dp, 12.dp))
			TargetRow(PlaybackTarget.Local, state) { selectTarget(PlaybackTarget.Local) }
			when (discoveryAllowed) {
				true -> {
					TargetGroup("DLNA / UPnP", state.availableTargets.filterIsInstance<PlaybackTarget.Dlna>(), state, selectTarget)
					if (state.availableTargets.isEmpty()) Text(stringResource(Res.string.info_no_devices_found), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp, 16.dp))
				}
				false -> {
					Text(stringResource(Res.string.subtitle_local_network_denied), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp, 8.dp))
					TextButton(onClick = permissions::openPermissionsSettings, modifier = Modifier.padding(horizontal = 16.dp)) {
						Text(stringResource(Res.string.action_open_settings))
					}
				}
				null -> Unit
			}
			state.errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(24.dp, 8.dp)) }
		}
	}
}

@Composable private fun TargetGroup(title: String, targets: List<PlaybackTarget>, state: PlaybackTargetState, click: (PlaybackTarget) -> Unit) {
	if (targets.isEmpty()) return
	Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(24.dp, 16.dp, 24.dp, 4.dp))
	targets.forEach { TargetRow(it, state) { click(it) } }
}

@Composable private fun TargetRow(target: PlaybackTarget, state: PlaybackTargetState, click: () -> Unit) {
	val active = state.activeTarget == target
	val name = when (target) { PlaybackTarget.Local -> stringResource(Res.string.info_this_device); is PlaybackTarget.Dlna -> target.name }
	val detail = when { active && state.connectionState == TargetConnectionState.CONNECTING -> stringResource(Res.string.info_connecting); active && state.connectionState == TargetConnectionState.CONNECTED -> stringResource(Res.string.info_connected); target is PlaybackTarget.Dlna -> target.model; else -> null }
	ListItem(
		headlineContent = { Text(name) },
		supportingContent = detail?.let { { Text(it) } },
		leadingContent = { RadioButton(selected = active, onClick = null) },
		modifier = Modifier.clickable(enabled = state.connectionState != TargetConnectionState.CONNECTING, onClick = click)
	)
}
