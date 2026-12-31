package com.michlind.packagetracker.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.michlind.packagetracker.BuildConfig
import com.michlind.packagetracker.R
import com.michlind.packagetracker.ui.components.AssistantMark

/**
 * The side menu: a small header with the app's icon, the actions, the
 * Personal Assistant on a tinted row with its state, Settings, and the
 * version at the bottom. The rows scroll; the version stays in place.
 *
 * @param assistantConnected null hides the Personal Assistant row (a build
 *   without the cloud settings has nothing to open).
 * @param onSignIn null hides "Sign in": signed in already, or not known yet.
 */
@Composable
internal fun AppDrawerSheet(
    sortLabel: String,
    assistantConnected: Boolean?,
    onSearch: () -> Unit,
    onSort: () -> Unit,
    onStatistics: () -> Unit,
    onAssistant: () -> Unit,
    onSettings: () -> Unit,
    onSignIn: (() -> Unit)? = null
) {
    ModalDrawerSheet(modifier = Modifier.widthIn(max = 320.dp)) {
        Column(modifier = Modifier.fillMaxHeight()) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                DrawerHeader()
                Spacer(Modifier.height(12.dp))
                if (onSignIn != null) {
                    NavigationDrawerItem(
                        label = { Text(stringResource(R.string.sign_in_menu), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        // Google's own colours, so an image and not a tinted icon.
                        icon = {
                            Image(painterResource(R.drawable.ic_google_g), contentDescription = null, modifier = Modifier.size(24.dp))
                        },
                        selected = false,
                        onClick = onSignIn,
                        modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 52.dp)
                    )
                }
                DrawerRow("Search", Icons.Outlined.Search, onSearch)
                DrawerRow("Sort by", Icons.AutoMirrored.Outlined.Sort, onSort, trailing = sortLabel)
                DrawerRow("Statistics", Icons.Outlined.BarChart, onStatistics)
                if (assistantConnected != null) {
                    Spacer(Modifier.height(8.dp))
                    NavigationDrawerItem(
                        label = {
                            Column(modifier = Modifier.padding(vertical = 8.dp)) {
                                Text(
                                    stringResource(R.string.assistant_title),
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (assistantConnected) "Connected" else "Not set up yet",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (assistantConnected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        icon = { AssistantMark(size = 28.dp) },
                        selected = false,
                        onClick = onAssistant,
                        colors = NavigationDrawerItemDefaults.colors(
                            unselectedContainerColor = softTint()
                        ),
                        modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 64.dp)
                    )
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                )
                DrawerRow("Settings", Icons.Outlined.Settings, onSettings)
                Spacer(Modifier.height(8.dp))
            }
            Text(
                text = "Version ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 14.dp)
            )
        }
    }
}

/** The soft tinted area of the header and the assistant row; lighter on dark, where the full tone is heavy. */
@Composable
private fun softTint(): Color {
    val scheme = MaterialTheme.colorScheme
    return scheme.primaryContainer.copy(alpha = if (scheme.surface.luminance() < 0.5f) 0.3f else 0.45f)
}

@Composable
private fun DrawerHeader() {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp),
        shape = RoundedCornerShape(24.dp),
        color = softTint()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // The launcher icon: its drawing sits in the middle of a larger
            // board, so it is drawn bigger than the circle that crops it.
            Box(modifier = Modifier.size(52.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
                Image(
                    painter = painterResource(R.drawable.ic_launcher_background),
                    contentDescription = null,
                    modifier = Modifier.requiredSize(84.dp)
                )
                Image(
                    painter = painterResource(R.drawable.ic_launcher_foreground),
                    contentDescription = null,
                    modifier = Modifier.requiredSize(84.dp)
                )
            }
            Spacer(Modifier.width(14.dp))
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DrawerRow(label: String, icon: ImageVector, onClick: () -> Unit, trailing: String? = null) {
    NavigationDrawerItem(
        label = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        icon = { Icon(icon, contentDescription = null) },
        badge = trailing?.let { { Trailing(it) } },
        selected = false,
        onClick = onClick,
        modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 52.dp)
    )
}

/** A quiet value at the end of a row. */
@Composable
private fun Trailing(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 130.dp)
    )
}
