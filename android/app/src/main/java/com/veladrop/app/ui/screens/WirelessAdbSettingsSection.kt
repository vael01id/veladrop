package com.veladrop.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.net.WirelessAdbHelper
import com.veladrop.app.ui.components.CelestialPalette
import com.veladrop.app.ui.components.CelestialSwitch
import com.veladrop.app.ui.components.QuietGlassButton

@Composable
internal fun WirelessAdbSettingsSection(
    enabled: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onNotifyPcScan: () -> Unit,
) {
    val palette = CelestialPalette
    val context = LocalContext.current
    var statusTick by remember { mutableIntStateOf(0) }
    val hasGrant = remember(enabled, statusTick) {
        if (enabled) WirelessAdbHelper.hasWriteSecureSettings(context) else false
    }
    val adbWifiOn = remember(enabled, statusTick) {
        if (enabled) WirelessAdbHelper.isWirelessDebuggingEnabled(context) else false
    }

    val cardShape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(palette.backgroundElevated)
            .border(0.75.dp, palette.hairline, cardShape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleEnabled(!enabled) }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Wireless ADB Helper (Opt-in)",
                    color = palette.textPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "Hidden by default, non-root companion for PC auto-connect",
                    color = palette.textSecondary,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                )
            }
            CelestialSwitch(
                checked = enabled,
                onCheckedChange = onToggleEnabled,
            )
        }

        if (enabled) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 12.dp),
                thickness = 0.6.dp,
                color = palette.hairline,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Wireless debugging: ${if (adbWifiOn) "ON" else "OFF"} · Auto-enable permission: ${if (hasGrant) "Granted" else "Optional"}",
                    color = palette.textSecondary,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    QuietGlassButton(
                        text = if (hasGrant) "Enable & Notify PC" else "Notify PC",
                        height = 34.dp,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (hasGrant && !adbWifiOn) {
                                WirelessAdbHelper.tryEnableWirelessDebugging(context)
                                statusTick += 1
                            }
                            onNotifyPcScan()
                        },
                    )
                    QuietGlassButton(
                        text = "Dev Options",
                        height = 34.dp,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            WirelessAdbHelper.openDeveloperOptions(context)
                        },
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(2.dp))
}
