package chaynik.mizu.ui.screens.login.pages

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import chaynik.mizu.icons.Icons
import chaynik.mizu.icons.outlined.Artist
import chaynik.mizu.icons.outlined.DataTable
import chaynik.mizu.icons.outlined.Lock
import mizu.composeapp.generated.resources.Res
import mizu.composeapp.generated.resources.action_login_show_password
import mizu.composeapp.generated.resources.action_login_hide_password
import mizu.composeapp.generated.resources.option_account_navidrome_instance
import mizu.composeapp.generated.resources.option_account_password
import mizu.composeapp.generated.resources.option_account_username
import mizu.composeapp.generated.resources.option_allow_insecure_http
import mizu.composeapp.generated.resources.subtitle_allow_insecure_http
import org.jetbrains.compose.resources.stringResource

@Composable
fun LoginScreenFields(
	isBusy: Boolean,
	instanceState: TextFieldState,
	instanceError: Boolean,
	instanceFocusRequester: FocusRequester,
	onInstanceFocusChanged: () -> Unit,
	usernameState: TextFieldState,
	usernameError: Boolean,
	usernameFocusRequester: FocusRequester,
	onUsernameFocusChanged: () -> Unit,
	passwordState: TextFieldState,
	passwordError: Boolean,
	passwordFocusRequester: FocusRequester,
	onPasswordFocusChanged: () -> Unit,
	onLogin: () -> Unit,
	allowInsecureHttp: Boolean,
	onAllowInsecureHttpChange: (Boolean) -> Unit
) {
	var instanceWasFocused by remember { mutableStateOf(false) }
	OutlinedTextField(
		modifier = Modifier
			.fillMaxWidth()
			.focusRequester(instanceFocusRequester)
			.onFocusChanged { state ->
				if (state.isFocused) {
					instanceWasFocused = true
				}
				if (instanceWasFocused && !state.isFocused) onInstanceFocusChanged()
			},
		state = instanceState,
		shape = RoundedCornerShape(18.dp),
		colors = loginFieldColors(),
		leadingIcon = { Icon(Icons.Outlined.DataTable, null, Modifier.size(20.dp)) },
		isError = instanceError,
		label = { Text(stringResource(Res.string.option_account_navidrome_instance)) },
		lineLimits = TextFieldLineLimits.SingleLine,
		enabled = !isBusy,
		keyboardOptions = KeyboardOptions(
			autoCorrectEnabled = false,
			keyboardType = KeyboardType.Uri,
			imeAction = ImeAction.Next,
			showKeyboardOnFocus = true
		),
		onKeyboardAction = KeyboardActionHandler {
			usernameFocusRequester.requestFocus()
		}
	)

	LoginScreenSuggestionChips(instanceState = instanceState, enabled = !isBusy)
	Spacer(Modifier.height(6.dp))

	var usernameWasFocused by remember { mutableStateOf(false) }
	OutlinedTextField(
		modifier = Modifier
			.fillMaxWidth()
			.focusRequester(usernameFocusRequester)
			.onFocusChanged { state ->
				if (state.isFocused) {
					usernameWasFocused = true
				}
				if (usernameWasFocused && !state.isFocused) onUsernameFocusChanged()
			}
			.semantics {
				contentType = ContentType.Username
			},
		state = usernameState,
		shape = RoundedCornerShape(18.dp),
		colors = loginFieldColors(),
		leadingIcon = { Icon(Icons.Outlined.Artist, null, Modifier.size(20.dp)) },
		isError = usernameError,
		label = { Text(stringResource(Res.string.option_account_username)) },
		lineLimits = TextFieldLineLimits.SingleLine,
		enabled = !isBusy,
		keyboardOptions = KeyboardOptions(
			autoCorrectEnabled = false,
			imeAction = ImeAction.Next,
			showKeyboardOnFocus = true
		),
		onKeyboardAction = KeyboardActionHandler {
			passwordFocusRequester.requestFocus()
		}
	)

	Spacer(Modifier.height(6.dp))
	var passwordVisible by remember { mutableStateOf(false) }
	var passwordWasFocused by remember { mutableStateOf(false) }
	OutlinedSecureTextField(
		modifier = Modifier
			.fillMaxWidth()
			.focusRequester(passwordFocusRequester)
			.onFocusChanged { state ->
				if (state.isFocused) {
					passwordWasFocused = true
				}
				if (passwordWasFocused && !state.isFocused) onPasswordFocusChanged()
			}
			.semantics {
				contentType = ContentType.Password
			},
		state = passwordState,
		shape = RoundedCornerShape(18.dp),
		colors = loginFieldColors(),
		leadingIcon = { Icon(Icons.Outlined.Lock, null, Modifier.size(20.dp)) },
		textObfuscationMode = if (passwordVisible && !isBusy) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
		trailingIcon = {
			val description = stringResource(if (passwordVisible) Res.string.action_login_hide_password else Res.string.action_login_show_password)
			IconButton(onClick = { passwordVisible = !passwordVisible }, enabled = !isBusy, modifier = Modifier.semantics { contentDescription = description }) {
				LoginPasswordIcon(passwordVisible)
			}
		},
		isError = passwordError,
		label = { Text(stringResource(Res.string.option_account_password)) },
		enabled = !isBusy,
		keyboardOptions = KeyboardOptions(
			autoCorrectEnabled = false,
			keyboardType = KeyboardType.Password,
			imeAction = ImeAction.Go,
			showKeyboardOnFocus = true
		),
		onKeyboardAction = KeyboardActionHandler {
			onLogin()
		}
	)
	Row(
		modifier = Modifier.fillMaxWidth()
			.toggleable(value = allowInsecureHttp, enabled = !isBusy, role = Role.Checkbox, onValueChange = onAllowInsecureHttpChange)
			.padding(top = 8.dp, bottom = 2.dp),
		verticalAlignment = Alignment.CenterVertically
	) {
		Checkbox(
			checked = allowInsecureHttp,
			onCheckedChange = null,
			modifier = Modifier.size(32.dp),
			enabled = !isBusy
		)
		Column {
			Text(stringResource(Res.string.option_allow_insecure_http), style = MaterialTheme.typography.bodyMedium)
			Text(
				stringResource(Res.string.subtitle_allow_insecure_http),
				style = MaterialTheme.typography.bodySmall,
				color = MaterialTheme.colorScheme.error
			)
		}
	}
}
@Composable
private fun loginFieldColors() = with(MaterialTheme.colorScheme) {
	OutlinedTextFieldDefaults.colors(
		focusedContainerColor = surfaceContainerHigh,
		unfocusedContainerColor = surfaceContainerHigh,
		disabledContainerColor = surfaceContainer,
		errorContainerColor = surfaceContainerHigh,
		unfocusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
		disabledBorderColor = androidx.compose.ui.graphics.Color.Transparent,
		focusedLeadingIconColor = primary,
		unfocusedLeadingIconColor = onSurfaceVariant
	)
}

@Composable
private fun LoginPasswordIcon(visible: Boolean) {
	val tint = MaterialTheme.colorScheme.onSurfaceVariant
	Canvas(Modifier.size(20.dp)) {
		val w = size.width
		val h = size.height
		val stroke = 1.6.dp.toPx()
		val eye = Path().apply {
			moveTo(w * 0.1f, h * 0.5f)
			cubicTo(w * 0.29f, h * 0.14f, w * 0.71f, h * 0.14f, w * 0.9f, h * 0.5f)
			cubicTo(w * 0.71f, h * 0.86f, w * 0.29f, h * 0.86f, w * 0.1f, h * 0.5f)
			close()
		}
		drawPath(eye, tint, style = Stroke(stroke))
		drawCircle(tint, radius = w * 0.14f, style = Stroke(stroke))
		if (visible) drawLine(tint, Offset(w * 0.14f, h * 0.14f), Offset(w * 0.86f, h * 0.86f), strokeWidth = stroke)
	}
}
