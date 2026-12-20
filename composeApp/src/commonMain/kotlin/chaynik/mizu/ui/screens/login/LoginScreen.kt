package chaynik.mizu.ui.screens.login

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.Composable
import chaynik.mizu.ui.screens.login.pages.LoginScreenContent

@Composable
fun LoginScreen() {
	val base = MaterialTheme.colorScheme
	val dark = base.surface.luminance() < 0.5f
	val primary = if (dark) Color(0xFF00D6D8) else Color(0xFF00676B)
	val onPrimary = if (dark) Color(0xFF002022) else Color.White
	MaterialTheme(colorScheme = base.copy(
		primary = primary,
		onPrimary = onPrimary,
		primaryContainer = if (dark) Color(0xFF004D50) else Color(0xFF9DF1F2),
		onPrimaryContainer = if (dark) Color(0xFF9DF1F2) else Color(0xFF002022),
		surfaceTint = primary
	)) {
		Scaffold { innerPadding ->
			LoginScreenContent(innerPadding = innerPadding)
		}
	}
}
