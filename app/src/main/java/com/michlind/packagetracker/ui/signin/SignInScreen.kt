package com.michlind.packagetracker.ui.signin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.michlind.packagetracker.R
import com.michlind.packagetracker.data.cloudsync.SignInResult
import com.michlind.packagetracker.ui.assistantsetup.GoogleButton
import com.michlind.packagetracker.ui.assistantsetup.MainButton

/** "Sign in" in the side menu: why, what is saved online, and Google's button. */
@Composable
fun SignInScreen(
    onBack: () -> Unit,
    onOpenAssistant: () -> Unit,
    viewModel: SignInViewModel = hiltViewModel()
) {
    val status by viewModel.status.collectAsStateWithLifecycle()
    val assistantConnected by viewModel.assistantConnected.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val result by viewModel.result.collectAsStateWithLifecycle()
    // The Activity: Google's account picker is shown on top of it.
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearMessage()
        }
    }
    SignInPage(
        // Signed in only once the restore is over as well.
        signedIn = status.account != null && !busy,
        email = status.account?.email,
        result = result,
        busy = busy,
        assistantConnected = assistantConnected,
        onSignIn = { viewModel.signIn(context) },
        onOpenAssistant = onOpenAssistant,
        onBack = onBack,
        snackbarHostState = snackbarHostState
    )
}

/** Stateless, so the screenshot tests draw the same page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SignInPage(
    signedIn: Boolean,
    email: String?,
    result: SignInResult?,
    busy: Boolean,
    assistantConnected: Boolean,
    onSignIn: () -> Unit,
    onOpenAssistant: () -> Unit,
    onBack: () -> Unit,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() }
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.assistant_back))
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (signedIn) {
                    MainButton(R.string.onboarding_done, true, false, onBack)
                    if (!assistantConnected) {
                        TextButton(onClick = onOpenAssistant, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.assistant_connect))
                        }
                    }
                } else {
                    GoogleButton(enabled = !busy, busy = busy, onClick = onSignIn)
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp, vertical = 8.dp)
        ) {
            if (signedIn) SignedIn(email, result) else Reasons()
        }
    }
}

@Composable
private fun Reasons() {
    Title(stringResource(R.string.sign_in_title))
    Spacer(Modifier.height(28.dp))
    Reason(Icons.Outlined.BarChart, R.string.sign_in_keep_title, R.string.sign_in_keep_body)
    Reason(Icons.Outlined.SmartToy, R.string.sign_in_assistant_title, R.string.sign_in_assistant_body)
    Reason(Icons.Outlined.CloudUpload, R.string.sign_in_saved_title, R.string.sign_in_saved_body)
}

@Composable
private fun SignedIn(email: String?, result: SignInResult?) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(48.dp))
        Icon(
            Icons.Outlined.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(72.dp)
        )
        Spacer(Modifier.height(20.dp))
        Title(stringResource(R.string.sign_in_done_title))
        if (email != null) {
            Spacer(Modifier.height(6.dp))
            Text(email, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(20.dp))
        val restored = result?.restored ?: 0
        Text(
            text = when {
                result?.backupRead == false -> stringResource(R.string.sign_in_backup_unread)
                restored > 0 -> pluralStringResource(R.plurals.sign_in_restored, restored, restored)
                else -> stringResource(R.string.sign_in_done_body)
            },
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun Title(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.semantics { heading() }
    )
}

@Composable
private fun Reason(icon: ImageVector, title: Int, body: Int) {
    Row(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp), horizontalArrangement = Arrangement.Start) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text(
                stringResource(body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
