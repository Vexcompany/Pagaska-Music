/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.metrolist.music.R
import com.metrolist.music.constants.ListenTogetherServerUrlKey
import com.metrolist.music.listentogether.ListenTogetherServers
import com.metrolist.music.listentogether.ServerProfile
import com.metrolist.music.profile.LocalProfile
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * First-open Privacy & Policy consent, also reachable later from
 * My Profile and the Listen Together screens.
 *
 * Consent is asked once per policy version, not per app version:
 * the answer (version + timestamp) and the anonymous id persist
 * locally across app updates, so the popup does not reappear and
 * the account is not recreated after an update. Only a policy
 * version bump asks again, and the existing anonymous id is kept
 * then too.
 *
 * Before consent nothing is created or sent: no anonymous id, no
 * profile sync, and Listen Together stays off, while the local
 * app and a local-only profile keep working. Tapping Continue
 * (enabled only after the checkbox) records consent, creates the
 * anonymous id, and syncs the current name/photo to the Pagaska
 * server best-effort. "Use local only" (or dismissing) records
 * the answer for this policy version so the popup does not nag
 * on every open; consent can still be given later in My Profile.
 * Existing local profile data is kept whatever the user picks.
 */
@Composable
fun PrivacyConsentDialog(
    onGranted: () -> Unit,
    onDeclined: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checked by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var showFullPolicy by remember { mutableStateOf(false) }
    // Set when the first sync after consent flags the photo; the
    // follow-up explains it before the dialog closes.
    var photoFollowUp by remember { mutableStateOf<ServerProfile.Status?>(null) }

    fun serverBaseUrl(): String =
        ListenTogetherServers.normalizeServerUrl(
            context.dataStore.get(
                ListenTogetherServerUrlKey,
                ListenTogetherServers.defaultServerUrl,
            ),
        )

    fun decline() {
        if (working) return
        working = true
        scope.launch {
            withContext(Dispatchers.IO) { LocalProfile.declinePrivacyPrompt(context) }
            onDeclined()
        }
    }

    fun grant(confirmSuggestive: Boolean = false) {
        if (working) return
        working = true
        scope.launch {
            val outcome =
                withContext(Dispatchers.IO) {
                    // Consent first, then the anonymous id is made
                    // (or the existing one kept), then the profile
                    // is synced to the server best-effort.
                    LocalProfile.grantPrivacyConsent(context)
                    ServerProfile.sync(
                        context = context,
                        baseUrl = serverBaseUrl(),
                        displayName = LocalProfile.participantName(context),
                        confirmSuggestive = confirmSuggestive,
                    )
                }
            working = false
            when (outcome.status) {
                ServerProfile.Status.EXPLICIT_REJECTED,
                ServerProfile.Status.SUGGESTIVE_WARNING,
                -> photoFollowUp = outcome.status

                else -> onGranted()
            }
        }
    }

    if (showFullPolicy) {
        PrivacyPolicyDialog(onDismiss = { showFullPolicy = false })
    }

    val followUp = photoFollowUp
    if (followUp != null) {
        val explicit = followUp == ServerProfile.Status.EXPLICIT_REJECTED
        DefaultDialog(
            onDismiss = onGranted,
            title = {
                Text(
                    text =
                        stringResource(
                            if (explicit) {
                                R.string.profile_photo_explicit_title
                            } else {
                                R.string.profile_photo_suggestive_title
                            },
                        ),
                    fontWeight = FontWeight.Bold,
                )
            },
            buttons = {
                if (!explicit) {
                    PagaskaTextButton(
                        onClick = {
                            photoFollowUp = null
                            grant(confirmSuggestive = true)
                        },
                        enabled = !working,
                    ) {
                        Text(
                            text = stringResource(R.string.profile_photo_continue),
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                PagaskaTextButton(onClick = onGranted, enabled = !working) {
                    Text(stringResource(R.string.privacy_consent_close))
                }
            },
        ) {
            Text(
                text =
                    stringResource(
                        if (explicit) {
                            R.string.profile_photo_explicit_message
                        } else {
                            R.string.profile_photo_suggestive_message
                        },
                    ),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        return
    }

    DefaultDialog(
        onDismiss = { decline() },
        title = {
            Text(
                text = stringResource(R.string.privacy_consent_title),
                fontWeight = FontWeight.Bold,
            )
        },
        buttons = {
            PagaskaTextButton(onClick = { decline() }, enabled = !working) {
                Text(stringResource(R.string.privacy_consent_local_only))
            }
            PagaskaTextButton(
                onClick = { grant() },
                enabled = checked && !working,
            ) {
                Text(
                    text = stringResource(R.string.privacy_consent_continue),
                    fontWeight = FontWeight.Bold,
                )
            }
        },
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
        ) {
            Text(
                text = stringResource(R.string.privacy_consent_summary),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(8.dp))
            PagaskaTextButton(onClick = { showFullPolicy = true }, enabled = !working) {
                Text(
                    text = stringResource(R.string.privacy_consent_read_full),
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = { checked = it },
                    enabled = !working,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.privacy_consent_checkbox),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
            }
            if (working) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.padding(end = 12.dp))
                    Text(
                        text = stringResource(R.string.privacy_consent_working),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

/** The full Privacy & Policy text, readable inside the app. */
@Composable
fun PrivacyPolicyDialog(onDismiss: () -> Unit) {
    DefaultDialog(
        onDismiss = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.privacy_consent_title),
                fontWeight = FontWeight.Bold,
            )
        },
        buttons = {
            PagaskaTextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(R.string.privacy_consent_close),
                    fontWeight = FontWeight.Bold,
                )
            }
        },
    ) {
        Text(
            text = stringResource(R.string.privacy_policy_full),
            style = MaterialTheme.typography.bodyMedium,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
        )
    }
}
