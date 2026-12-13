package com.veladrop.app.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.net.RemoteTabHandoff
import com.veladrop.app.net.TabHandoffHelper
import com.veladrop.app.ui.components.CelestialDialog
import com.veladrop.app.ui.components.CelestialGlassCard
import com.veladrop.app.ui.components.CelestialTextField
import com.veladrop.app.ui.components.PearlPrimaryButton
import com.veladrop.app.ui.components.QuietGlassButton
import com.veladrop.app.ui.theme.HmosTheme

@Composable
internal fun ContinueTabHandoffBar(
    handoff: RemoteTabHandoff,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = HmosTheme.colors
    CelestialGlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 15.dp,
        accentRim = true,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpen)
                .padding(start = 13.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Language,
                contentDescription = null,
                tint = palette.textPrimary,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = "Continue on ${handoff.fromName} · ${handoff.title.ifBlank { handoff.host }}",
                color = palette.textPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Dismiss tab handoff",
                tint = palette.textSecondary,
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDismiss)
                    .padding(5.dp),
            )
        }
    }
}

@Composable
internal fun SendTabHandoffDialog(
    targetName: String,
    onSend: (url: String, title: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val initialClipUrl = remember(context) {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val raw = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            TabHandoffHelper.sanitizeUrl(raw)?.first.orEmpty()
        }.getOrDefault("")
    }
    var urlInput by remember { mutableStateOf(initialClipUrl) }
    var titleInput by remember { mutableStateOf("") }
    val validUrl = remember(urlInput) { TabHandoffHelper.sanitizeUrl(urlInput) != null }

    CelestialDialog(
        onDismissRequest = onDismiss,
        title = "Continue Tab on $targetName",
        subtitle = "Send a browser link to appear as a 1-line handoff in Vela PC Tray.",
        actions = {
            QuietGlassButton(text = "Cancel", height = 36.dp, onClick = onDismiss)
            PearlPrimaryButton(
                text = "Send Tab",
                height = 36.dp,
                enabled = validUrl,
                onClick = {
                    if (validUrl) {
                        onSend(urlInput.trim(), titleInput.trim())
                        onDismiss()
                    }
                },
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CelestialTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                label = "URL (https://...)",
            )
            CelestialTextField(
                value = titleInput,
                onValueChange = { titleInput = it },
                label = "Optional Title",
            )
        }
    }
}
