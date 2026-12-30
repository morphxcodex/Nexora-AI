package com.velox.ai.ui.settings

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.velox.ai.permissions.PermissionCatalog
import com.velox.ai.permissions.PermissionGroup
import com.velox.ai.permissions.PermissionItem
import com.velox.ai.permissions.PermissionStatus
import com.velox.ai.ui.components.GradientButton
import com.velox.ai.ui.components.SectionLabel
import com.velox.ai.ui.components.StatusBadge
import com.velox.ai.ui.theme.VeloxTheme

/**
 * A-to-Z permission dashboard. Every capability Velox uses is listed with a live status badge
 * and a Grant button that opens the exact system screen. Status is re-verified whenever the
 * user returns to the app (ON_RESUME). Everything is voluntary – nothing is requested on launch.
 */
@Composable
fun PermissionsSection(vm: SettingsViewModel) {
    val states by vm.permissionStates.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val ext = VeloxTheme.extended

    // Live verification: re-check every permission when the user comes back from Settings.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshPermissions() }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.refreshPermissions()
    }

    fun grant(item: PermissionItem) {
        when (item) {
            is PermissionItem.Runtime -> {
                val perms = vm.runtimePermissions(item)
                if (perms.isNotEmpty()) launcher.launch(perms.toTypedArray())
            }
            is PermissionItem.Special -> {
                val intent = vm.grantIntent(item)
                if (intent != null) {
                    try { context.startActivity(intent) } catch (e: ActivityNotFoundException) {
                        Toast.makeText(context, "This screen is not available on your device", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    val all = PermissionCatalog.all
    val grantedCount = all.count { states[it.id] == PermissionStatus.GRANTED }
    val fraction = if (all.isEmpty()) 1f else grantedCount.toFloat() / all.size

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$grantedCount of ${all.size} granted", style = MaterialTheme.typography.labelMedium, color = ext.emerald, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.width(120.dp).height(6.dp),
                color = ext.accent,
                trackColor = MaterialTheme.colorScheme.outline,
            )
        }
        Spacer(Modifier.height(4.dp))

        PermissionGroup.entries.forEach { group ->
            val items = all.filter { it.group == group }
            if (items.isEmpty()) return@forEach
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel(group.label)
                Spacer(Modifier.width(8.dp))
                Text(group.blurb, style = MaterialTheme.typography.labelSmall, color = ext.textSecondary)
            }
            items.forEach { item ->
                val granted = states[item.id] == PermissionStatus.GRANTED
                PermissionRow(item = item, granted = granted, onGrant = { grant(item) })
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
            }
        }
    }
}

@Composable
private fun PermissionRow(item: PermissionItem, granted: Boolean, onGrant: () -> Unit) {
    val ext = VeloxTheme.extended
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(item.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                if (item.optional) {
                    Spacer(Modifier.width(6.dp))
                    Text("optional", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary)
                }
            }
            Text(item.description, style = MaterialTheme.typography.bodySmall, color = ext.textSecondary)
        }
        Spacer(Modifier.width(10.dp))
        if (granted) {
            StatusBadge(granted = true)
        } else {
            GradientButton("Grant", onGrant, height = 36.dp, modifier = Modifier.width(84.dp))
        }
    }
}
