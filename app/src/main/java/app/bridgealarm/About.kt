package app.bridgealarm

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay

internal fun LazyListScope.aboutAlarmoment(a: MainActivity) {
    item(key = "identity") {
        Box(
            Modifier.fillMaxWidth().clip(Shell).background(Ink).heightIn(min = 144.dp),
        ) {
            Landscape(Modifier.align(Alignment.BottomCenter).fillMaxWidth())
            Box(
                Modifier.matchParentSize()
                    .background(
                        Brush.horizontalGradient(
                            listOf(Ink, Ink.copy(alpha = .76f), Color.Transparent),
                        ),
                    ),
            )
            Column(
                Modifier.padding(horizontal = 22.dp, vertical = 19.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Image(painterResource(R.drawable.alarmoment), null, Modifier.size(43.dp))
                Text("Alarmoment", color = Color.White, style = type.headlineLarge)
                Text(
                    tr("Version ", "Versión ") + BuildConfig.VERSION_NAME,
                    color = Lavender,
                    style = type.labelLarge,
                )
            }
        }
    }
    item(key = "developer") {
        Panel {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Badge(Icons.Outlined.Person)
                Column {
                    Hint(tr("Developer", "Desarrollador"))
                    Text("Sergio Correa Martinengo", style = type.titleMedium)
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
            ContactAddress(a)
        }
    }
    item(key = "policies") {
        Panel {
            Privacy(a) { name, show -> DocumentLink(name, Icons.Outlined.PrivacyTip, show) }
            Privacy(a, terms = true) { name, show ->
                DocumentLink(name, Icons.Outlined.Handshake, show)
            }
            FontNotices(a)
            Hint(
                tr(
                    "Manage sharing and delete your account in Groups → Account. Clearing this phone does not delete your account.",
                    "Gestiona lo que compartes y elimina tu cuenta en Grupos → Cuenta. Borrar los datos del teléfono no elimina tu cuenta.",
                ),
            )
            if (a.groups().access.allowed) WebDeletion()
        }
    }
    item(key = "scheduling-policy") {
        Hint(
            tr(
                "Only “Scheduled” means Android accepted the alarm. Calendar changes can take time. Repeating events are checked 45 days ahead.",
                "Solo «Programada» indica que Android aceptó la alarma. Puede haber retrasos. Las repeticiones se revisan con 45 días de anticipación.",
            ),
        )
    }
}

/** The public support address. First-week check-ins reuse it for an optional report. */
internal val supportEmail
    get() = BuildConfig.SUPPORT_EMAIL.ifBlank { "alarmomentapp@gmail.com" }

@Composable
private fun ContactAddress(a: MainActivity) {
    val email = supportEmail
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2400)
            copied = false
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Hint(tr("Support and privacy", "Soporte y privacidad"))
            SelectionContainer {
                Text(email, style = type.titleSmall, color = colors.primary)
            }
        }
        val label =
            if (copied) tr("Email copied", "Correo copiado") else tr("Copy email", "Copiar correo")
        FilledTonalIconButton(
            {
                a.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Alarmoment", email))
                copied = true
            },
            Modifier.size(48.dp).semantics {
                contentDescription = label
                liveRegion = LiveRegionMode.Polite
            },
        ) {
            AnimatedContent(copied, label = "Contact copied") { done ->
                Icon(
                    if (done) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                    null,
                    Modifier.size(21.dp),
                )
            }
        }
    }
}

@Composable
private fun DocumentLink(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    show: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = show).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, tint = colors.primary)
        Text(label, Modifier.weight(1f), style = type.titleSmall)
        Icon(Icons.Outlined.ChevronRight, null, tint = colors.onSurfaceVariant)
    }
}

@Composable
private fun FontNotices(a: MainActivity) {
    var open by rememberSaveable { mutableStateOf(false) }
    val title = tr("Font licenses", "Licencias tipográficas")
    DocumentLink(title, Icons.Outlined.TextFields) { open = true }
    if (open) {
        var font by rememberSaveable { mutableStateOf("Manrope") }
        val fonts =
            mapOf("Manrope" to "manrope-license.txt", "Google Sans" to "google-sans-license.txt")
        val text =
            remember(font) {
                a.assets.open(fonts.getValue(font)).bufferedReader().use { it.readText() }
            }
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = {
                key(font) {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Choices(fonts.keys.toList(), font, { it }) { font = it }
                        SelectionContainer { Text(text, style = type.bodySmall) }
                    }
                }
            },
            confirmButton = { TextButton({ open = false }) { Text(tr("Close", "Cerrar")) } },
        )
    }
}
