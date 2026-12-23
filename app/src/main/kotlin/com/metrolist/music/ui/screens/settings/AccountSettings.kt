/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.metrolist.music.BuildConfig
import com.metrolist.music.R
import com.metrolist.music.profile.LocalProfile
import com.metrolist.music.ui.component.Material3SettingsGroup
import com.metrolist.music.ui.component.Material3SettingsItem
import com.metrolist.music.ui.component.PreferenceEntry
import com.metrolist.music.ui.theme.NeoBrutalismMetrics
import com.metrolist.music.ui.theme.NeoBrutalismPalette
import com.metrolist.music.ui.theme.isPagaskaDarkTheme
import com.metrolist.music.utils.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The account menu is My Profile only. Pagaska has no YouTube
 * Music login anymore (removed by design): no cookie/token entry,
 * no account sync switches, nothing to log in to. The one identity
 * is the local profile — photo plus name (or the RYVN starting
 * name) — and tapping it opens the profile page, where the
 * optional Listen Together server profile and its consent live.
 * Integrations, Settings, and the update entry stay below.
 */
@Composable
fun AccountSettings(
    navController: NavController,
    onClose: () -> Unit,
    latestVersionName: String,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current

    var profileName by remember { mutableStateOf("") }
    var profilePhoto by remember { mutableStateOf<File?>(null) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            profileName = LocalProfile.participantName(context)
            profilePhoto =
                LocalProfile.photoFile(context).takeIf { LocalProfile.hasPhoto(context) }
        }
    }

    Column(
        modifier =
            Modifier
                .background(
                    if (isPagaskaDarkTheme()) {
                        NeoBrutalismPalette.PanelDark
                    } else {
                        NeoBrutalismPalette.Panel
                    },
                ).padding(16.dp)
                .verticalScroll(rememberScrollState()),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(id = R.string.app_name),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.padding(start = 4.dp),
            )
            Spacer(modifier = Modifier.weight(1f))
            IconButton(onClick = onClose) {
                Icon(painterResource(R.drawable.close), contentDescription = null)
            }
        }

        Spacer(Modifier.height(12.dp))

        Material3SettingsGroup(
            items =
                listOf(
                    Material3SettingsItem(
                        title = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val photo = profilePhoto
                                if (photo != null) {
                                    AsyncImage(
                                        model = photo,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(40.dp).clip(CircleShape),
                                    )
                                } else {
                                    Image(
                                        painter = painterResource(R.drawable.pagaska_logo),
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(40.dp).clip(CircleShape),
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(
                                        text = stringResource(R.string.profile_title),
                                        fontWeight = FontWeight.Bold,
                                    )
                                    if (profileName.isNotEmpty()) {
                                        Text(
                                            text = profileName,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        },
                        onClick = {
                            onClose()
                            navController.navigate("profile")
                        },
                    ),
                ),
            useLowContrast = true,
        )

        Spacer(Modifier.height(12.dp))

        Column(
            modifier =
                Modifier
                    .clip(RoundedCornerShape(NeoBrutalismMetrics.Corner))
                    .background(
                        if (isPagaskaDarkTheme()) {
                            NeoBrutalismPalette.PanelDark
                        } else {
                            NeoBrutalismPalette.Panel
                        },
                    ),
        ) {
            PreferenceEntry(
                title = { Text(stringResource(R.string.integrations)) },
                icon = { Icon(painterResource(R.drawable.integration), null) },
                onClick = {
                    onClose()
                    navController.navigate("settings/integrations")
                },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(
                            if (isPagaskaDarkTheme()) {
                                NeoBrutalismPalette.PanelDark
                            } else {
                                NeoBrutalismPalette.Panel
                            },
                        ),
            )

            Spacer(modifier = Modifier.height(4.dp))

            PreferenceEntry(
                title = { Text(stringResource(R.string.settings)) },
                icon = {
                    BadgedBox(
                        badge = {
                            if (
                                BuildConfig.UPDATER_AVAILABLE &&
                                Updater.isUpdateAvailable(
                                    BuildConfig.VERSION_NAME,
                                    latestVersionName,
                                )
                            ) {
                                Badge()
                            }
                        },
                    ) {
                        Icon(painterResource(R.drawable.settings), contentDescription = null)
                    }
                },
                onClick = {
                    onClose()
                    navController.navigate("settings")
                },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(
                            if (isPagaskaDarkTheme()) {
                                NeoBrutalismPalette.PanelDark
                            } else {
                                NeoBrutalismPalette.Panel
                            },
                        ),
            )

            Spacer(modifier = Modifier.height(4.dp))

            if (
                BuildConfig.UPDATER_AVAILABLE &&
                Updater.isUpdateAvailable(BuildConfig.VERSION_NAME, latestVersionName)
            ) {
                val releaseInfo = Updater.getCachedLatestRelease()
                val downloadUrl = releaseInfo?.let { Updater.getDownloadUrlForCurrentVariant(it) }

                if (downloadUrl != null) {
                    PreferenceEntry(
                        title = {
                            Text(text = stringResource(R.string.new_version_available))
                        },
                        description = latestVersionName,
                        icon = {
                            BadgedBox(badge = { Badge() }) {
                                Icon(painterResource(R.drawable.update), null)
                            }
                        },
                        onClick = {
                            uriHandler.openUri(downloadUrl)
                        },
                    )
                }
            }
        }
    }
}
