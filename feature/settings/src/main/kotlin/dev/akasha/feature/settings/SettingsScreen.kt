package dev.akasha.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.akasha.core.datastore.BaseUrlValidation
import dev.akasha.core.datastore.BaseUrlValidator
import dev.akasha.core.datastore.ProbeResult
import dev.akasha.core.datastore.ProviderProbe
import dev.akasha.core.datastore.SettingsRepository
import dev.akasha.core.model.BuiltInTtsProviderIds
import dev.akasha.core.model.LocalTranslationModelState
import dev.akasha.core.model.ProviderKind
import dev.akasha.core.model.ProviderProfile
import dev.akasha.core.model.RoutingPolicy
import kotlinx.coroutines.launch

private enum class SettingsPage { LIST, EDIT, ROUTING }

private sealed interface ConnectionState {
    data object Idle : ConnectionState
    data object Testing : ConnectionState
    data class Connected(val latencyMs: Long) : ConnectionState
    data class Failed(val result: ProbeResult) : ConnectionState
}

/** Provider and routing settings entry point. */
@Composable
fun SettingsScreen(
    repository: SettingsRepository,
    probe: ProviderProbe,
    modifier: Modifier = Modifier,
    onDeleteSessions: suspend () -> Unit = {},
    onExportSessions: () -> Unit = {},
    allowedCleartextHosts: Set<String> = emptySet(),
    localTranslationModelState: LocalTranslationModelState = LocalTranslationModelState.Unavailable,
    onManageLocalTranslationModel: () -> Unit = {},
) {
    val profiles by repository.observeProfiles().collectAsState(initial = emptyList())
    val routingPolicy by repository.observeRoutingPolicy().collectAsState(initial = null)
    val statuses = remember { mutableStateMapOf<String, ConnectionState>() }
    val snackbar = remember { SnackbarHostState() }
    var page by remember { mutableStateOf(SettingsPage.LIST) }
    var editor by remember { mutableStateOf(ProviderEditor()) }

    Box(modifier.fillMaxSize()) {
        when (page) {
            SettingsPage.LIST -> ProviderListPage(
                profiles = profiles,
                statuses = statuses,
                snackbar = snackbar,
                onAdd = {
                    editor = ProviderEditor()
                    page = SettingsPage.EDIT
                },
                onEdit = {
                    editor = ProviderEditor.from(it)
                    page = SettingsPage.EDIT
                },
                onRouting = { page = SettingsPage.ROUTING },
                onDeleteSessions = onDeleteSessions,
                onExportSessions = onExportSessions,
                onDeleted = { profile ->
                    repository.delete(profile.uuid).onSuccess { statuses.remove(profile.uuid) }
                },
            )
            SettingsPage.EDIT -> ProviderEditPage(
                initial = editor,
                probe = probe,
                allowedCleartextHosts = allowedCleartextHosts,
                snackbar = snackbar,
                onConnectionChanged = { statuses[editor.uuid] = it },
                onBack = { page = SettingsPage.LIST },
                onSaved = { profile, apiKey ->
                    repository.upsert(profile, apiKey).onSuccess {
                        page = SettingsPage.LIST
                    }
                },
            )
            SettingsPage.ROUTING -> RoutingPolicyPage(
                profiles = profiles,
                initial = routingPolicy,
                localTranslationModelState = localTranslationModelState,
                snackbar = snackbar,
                onBack = { page = SettingsPage.LIST },
                onManageLocalTranslationModel = onManageLocalTranslationModel,
                onSaved = {
                    repository.setRoutingPolicy(it).onSuccess { page = SettingsPage.LIST }
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderListPage(
    profiles: List<ProviderProfile>,
    statuses: Map<String, ConnectionState>,
    snackbar: SnackbarHostState,
    onAdd: () -> Unit,
    onEdit: (ProviderProfile) -> Unit,
    onRouting: () -> Unit,
    onDeleteSessions: suspend () -> Unit,
    onExportSessions: () -> Unit,
    onDeleted: suspend (ProviderProfile) -> Result<Unit>,
) {
    val scope = rememberCoroutineScope()
    val operationFailedMessage = stringResource(R.string.operation_failed)
    var deleteCandidate by remember { mutableStateOf<ProviderProfile?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.providers_title)) },
                actions = {
                    IconButton(onClick = onExportSessions) {
                        Icon(Icons.Default.Download, contentDescription = stringResource(R.string.export_sessions))
                    }
                    IconButton(onClick = { scope.launch { onDeleteSessions() } }) {
                        Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.delete_all_sessions))
                    }
                    IconButton(onClick = onRouting) {
                        Icon(Icons.Default.Route, contentDescription = stringResource(R.string.routing_title))
                    }
                    IconButton(onClick = onAdd) {
                        Icon(Icons.Default.Add, contentDescription = stringResource(R.string.add_provider))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (profiles.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(stringResource(R.string.no_providers), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(16.dp))
                Button(onClick = onAdd) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Text(stringResource(R.string.add_provider), modifier = Modifier.padding(start = 8.dp))
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(profiles, key = ProviderProfile::uuid) { profile ->
                    ProviderCard(
                        profile = profile,
                        status = statuses[profile.uuid] ?: ConnectionState.Idle,
                        onEdit = { onEdit(profile) },
                        onDelete = { deleteCandidate = profile },
                    )
                }
            }
        }
    }

    deleteCandidate?.let { profile ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text(stringResource(R.string.delete_provider_title)) },
            text = { Text(stringResource(R.string.delete_provider_message, profile.displayName)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteCandidate = null
                    scope.launch {
                        onDeleted(profile).onFailure {
                            snackbar.showSnackbar(operationFailedMessage)
                        }
                    }
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun ProviderCard(
    profile: ProviderProfile,
    status: ConnectionState,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(profile.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(profile.baseUrl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.edit))
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.delete))
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                profile.kinds.forEach { KindBadge(it) }
                Spacer(Modifier.weight(1f))
                ConnectionLabel(status)
            }
        }
    }
}

@Composable
private fun KindBadge(kind: ProviderKind) {
    Surface(shape = RoundedCornerShape(4.dp), color = kindColor(kind).copy(alpha = 0.14f)) {
        Text(
            kindLabel(kind),
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            color = kindColor(kind),
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun ConnectionLabel(status: ConnectionState) {
    val (color, text) = when (status) {
        ConnectionState.Idle -> MaterialTheme.colorScheme.outline to stringResource(R.string.status_not_tested)
        ConnectionState.Testing -> MaterialTheme.colorScheme.primary to stringResource(R.string.status_testing)
        is ConnectionState.Connected -> Color(0xFF1B7F4B) to stringResource(R.string.status_connected_ms, status.latencyMs)
        is ConnectionState.Failed -> MaterialTheme.colorScheme.error to probeResultText(status.result)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Text(text, modifier = Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelMedium, color = color)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderEditPage(
    initial: ProviderEditor,
    probe: ProviderProbe,
    allowedCleartextHosts: Set<String>,
    snackbar: SnackbarHostState,
    onConnectionChanged: (ConnectionState) -> Unit,
    onBack: () -> Unit,
    onSaved: suspend (ProviderProfile, String?) -> Result<ProviderProfile>,
) {
    val scope = rememberCoroutineScope()
    var state by remember(initial.uuid) { mutableStateOf(initial) }
    var templateExpanded by remember { mutableStateOf(false) }
    var models by remember { mutableStateOf(emptyList<String>()) }
    var connection by remember { mutableStateOf<ConnectionState>(ConnectionState.Idle) }
    var validationError by remember { mutableStateOf<Int?>(null) }
    val operationFailedMessage = stringResource(R.string.operation_failed)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (initial.displayName.isBlank()) R.string.add_provider else R.string.edit_provider)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                ExposedDropdownMenuBox(expanded = templateExpanded, onExpandedChange = { templateExpanded = it }) {
                    OutlinedTextField(
                        value = stringResource(providerTemplates.firstOrNull { it.baseUrl == state.baseUrl }?.nameRes ?: R.string.template_custom),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.provider_template)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(templateExpanded) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(),
                    )
                    ExposedDropdownMenu(expanded = templateExpanded, onDismissRequest = { templateExpanded = false }) {
                        providerTemplates.forEach { template ->
                            val name = stringResource(template.nameRes)
                            DropdownMenuItem(
                                text = { Text(name) },
                                onClick = {
                                    state = state.copy(
                                        displayName = if (template.id == "custom") state.displayName else name,
                                        baseUrl = template.baseUrl,
                                    )
                                    templateExpanded = false
                                },
                            )
                        }
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = state.displayName,
                    onValueChange = { state = state.copy(displayName = it) },
                    label = { Text(stringResource(R.string.provider_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                OutlinedTextField(
                    value = state.baseUrl,
                    onValueChange = { state = state.copy(baseUrl = it) },
                    label = { Text(stringResource(R.string.base_url)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    isError = validationError == R.string.invalid_base_url,
                    supportingText = validationError?.let { { Text(stringResource(it)) } },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                OutlinedTextField(
                    value = state.apiKey,
                    onValueChange = { state = state.copy(apiKey = it) },
                    label = { Text(stringResource(R.string.api_key)) },
                    placeholder = if (state.apiKeyRef.isNotBlank()) ({ Text(stringResource(R.string.api_key_unchanged)) }) else null,
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                Text(stringResource(R.string.provider_capabilities), style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ProviderKind.entries.forEach { kind ->
                        FilterChip(
                            selected = kind in state.kinds,
                            onClick = {
                                val next = if (kind in state.kinds) state.kinds - kind else state.kinds + kind
                                if (next.isNotEmpty()) state = state.copy(kinds = next)
                            },
                            label = { Text(kindLabel(kind)) },
                            leadingIcon = if (kind in state.kinds) ({ Icon(Icons.Default.Check, null, Modifier.size(16.dp)) }) else null,
                        )
                    }
                }
            }
            if (ProviderKind.CHAT in state.kinds) {
                item {
                    ModelField(
                        label = stringResource(R.string.chat_model),
                        value = state.chatModel,
                        models = models,
                        onValueChange = { state = state.copy(chatModel = it) },
                    )
                }
            }
            if (ProviderKind.ASR in state.kinds) {
                item {
                    ModelField(
                        label = stringResource(R.string.asr_model),
                        value = state.asrModel,
                        models = models,
                        onValueChange = { state = state.copy(asrModel = it) },
                    )
                }
            }
            if (ProviderKind.TTS in state.kinds) {
                item {
                    ModelField(
                        label = stringResource(R.string.tts_model),
                        value = state.ttsModel,
                        models = models,
                        onValueChange = { state = state.copy(ttsModel = it) },
                    )
                }
                item {
                    OutlinedTextField(
                        value = state.ttsVoice,
                        onValueChange = { state = state.copy(ttsVoice = it) },
                        label = { Text(stringResource(R.string.tts_voice)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            item {
                HeadersEditor(
                    headers = state.headers,
                    onChange = { state = state.copy(headers = it) },
                )
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.provider_enabled), modifier = Modifier.weight(1f))
                    Switch(checked = state.enabled, onCheckedChange = { state = state.copy(enabled = it) })
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        enabled = connection !is ConnectionState.Testing,
                        onClick = {
                            validationError = validateEditor(state, allowedCleartextHosts)
                            if (validationError == null) {
                                scope.launch {
                                    connection = ConnectionState.Testing.also(onConnectionChanged)
                                    val profile = state.toProfile(timeoutMs = PROBE_TIMEOUT_MS)
                                    val results = state.kinds.map { kind ->
                                        probe.probe(profile.copy(kind = kind), state.apiKey.ifBlank { null })
                                    }
                                    val failure = results.firstOrNull { it !is ProbeResult.Ok }
                                    if (failure == null) {
                                        val availableModels = results.filterIsInstance<ProbeResult.Ok>().flatMap { it.models }.distinct()
                                        models = availableModels
                                        if (state.chatModel.isBlank() && availableModels.isNotEmpty()) {
                                            state = state.copy(chatModel = availableModels.first())
                                        }
                                        connection = ConnectionState.Connected(results.maxOfOrNull { it.latencyMs } ?: 0)
                                            .also(onConnectionChanged)
                                    } else {
                                        connection = ConnectionState.Failed(failure).also(onConnectionChanged)
                                    }
                                }
                            }
                        },
                    ) {
                        if (connection is ConnectionState.Testing) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = null)
                        }
                        Text(stringResource(R.string.test_connection), modifier = Modifier.padding(start = 8.dp))
                    }
                    Button(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            validationError = validateEditor(state, allowedCleartextHosts)
                            if (validationError == null) {
                                scope.launch {
                                    onSaved(state.toProfile(), state.apiKey.ifBlank { null }).onFailure {
                                        snackbar.showSnackbar(operationFailedMessage)
                                    }
                                }
                            }
                        },
                    ) { Text(stringResource(R.string.save)) }
                }
                if (connection !is ConnectionState.Idle && connection !is ConnectionState.Testing) {
                    Spacer(Modifier.height(10.dp))
                    ConnectionLabel(connection)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelField(
    label: String,
    value: String,
    models: List<String>,
    onValueChange: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded && models.isNotEmpty(), onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            singleLine = true,
            trailingIcon = if (models.isNotEmpty()) ({ ExposedDropdownMenuDefaults.TrailingIcon(expanded) }) else null,
            modifier = Modifier.fillMaxWidth().menuAnchor(),
        )
        ExposedDropdownMenu(expanded = expanded && models.isNotEmpty(), onDismissRequest = { expanded = false }) {
            models.forEach { model ->
                DropdownMenuItem(text = { Text(model) }, onClick = {
                    onValueChange(model)
                    expanded = false
                })
            }
        }
    }
}

@Composable
private fun HeadersEditor(headers: List<HeaderField>, onChange: (List<HeaderField>) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.extra_headers), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            IconButton(onClick = { onChange(headers + HeaderField()) }) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.add_header))
            }
        }
        headers.forEach { header ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = header.key,
                    onValueChange = { value -> onChange(headers.map { if (it.id == header.id) it.copy(key = value) else it }) },
                    label = { Text(stringResource(R.string.header_name)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = header.value,
                    onValueChange = { value -> onChange(headers.map { if (it.id == header.id) it.copy(value = value) else it }) },
                    label = { Text(stringResource(R.string.header_value)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { onChange(headers.filterNot { it.id == header.id }) }) {
                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.delete))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoutingPolicyPage(
    profiles: List<ProviderProfile>,
    initial: RoutingPolicy?,
    localTranslationModelState: LocalTranslationModelState,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onManageLocalTranslationModel: () -> Unit,
    onSaved: suspend (RoutingPolicy) -> Result<Unit>,
) {
    val scope = rememberCoroutineScope()
    val chatProfiles = profiles.filter { ProviderKind.CHAT in it.kinds && it.enabled }
    val asrProfiles = profiles.filter { ProviderKind.ASR in it.kinds && it.enabled }
    val ttsProfiles = profiles.filter { ProviderKind.TTS in it.kinds && it.enabled }
    var chatPrimary by remember(initial, profiles) { mutableStateOf(initial?.chatPrimary.orDefault(chatProfiles)) }
    var chatFallback by remember(initial) { mutableStateOf(initial?.chatFallback.orEmpty().toSet()) }
    var asrPrimary by remember(initial, profiles) { mutableStateOf(initial?.asrPrimary.orDefault(asrProfiles)) }
    var ttsPrimary by remember(initial, profiles) {
        mutableStateOf(
            initial?.ttsPrimary?.takeIf { selected ->
                BuiltInTtsProviderIds.isBuiltIn(selected) || ttsProfiles.any { it.uuid == selected }
            } ?: BuiltInTtsProviderIds.LOCAL,
        )
    }
    var offlineOnly by remember(initial) { mutableStateOf(initial?.offlineOnly ?: false) }
    var asrFallback by remember(initial) { mutableStateOf(initial?.asrFallbackToLocal ?: true) }
    var ttsFallback by remember(initial) { mutableStateOf(initial?.ttsFallbackToSystem ?: true) }
    val ttsOptions = buildList {
        add(RoutingOption(BuiltInTtsProviderIds.LOCAL, stringResource(R.string.tts_builtin_local)))
        add(RoutingOption(BuiltInTtsProviderIds.SYSTEM, stringResource(R.string.tts_builtin_system)))
        if (!offlineOnly) addAll(ttsProfiles.map { RoutingOption(it.uuid, it.displayName) })
    }
    LaunchedEffect(offlineOnly, ttsOptions) {
        if (ttsOptions.none { it.id == ttsPrimary }) ttsPrimary = BuiltInTtsProviderIds.LOCAL
    }
    val routingRequiredMessage = stringResource(R.string.routing_provider_required)
    val operationFailedMessage = stringResource(R.string.operation_failed)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.routing_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                ProviderSelector(
                    stringResource(R.string.chat_primary),
                    chatProfiles.map { RoutingOption(it.uuid, it.displayName) },
                    chatPrimary,
                ) { chatPrimary = it }
            }
            if (chatProfiles.isNotEmpty()) {
                item {
                    Text(stringResource(R.string.chat_fallback), style = MaterialTheme.typography.titleSmall)
                    chatProfiles.filterNot { it.uuid == chatPrimary }.forEach { profile ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = profile.uuid in chatFallback,
                                onCheckedChange = { checked ->
                                    chatFallback = if (checked) chatFallback + profile.uuid else chatFallback - profile.uuid
                                },
                            )
                            Text(profile.displayName)
                        }
                    }
                }
            }
            item { HorizontalDivider() }
            item {
                ProviderSelector(
                    stringResource(R.string.asr_primary),
                    asrProfiles.map { RoutingOption(it.uuid, it.displayName) },
                    asrPrimary,
                ) { asrPrimary = it }
            }
            item { SettingSwitch(stringResource(R.string.asr_fallback_local), asrFallback) { asrFallback = it } }
            item {
                ProviderSelector(stringResource(R.string.tts_primary), ttsOptions, ttsPrimary) { ttsPrimary = it }
            }
            if (ttsPrimary != BuiltInTtsProviderIds.SYSTEM) {
                item { SettingSwitch(stringResource(R.string.tts_fallback_system), ttsFallback) { ttsFallback = it } }
            }
            item { SettingSwitch(stringResource(R.string.offline_only), offlineOnly) { offlineOnly = it } }
            item {
                LocalTranslationModelControl(localTranslationModelState, onManageLocalTranslationModel)
            }
            item {
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        if (chatPrimary.isBlank() || asrPrimary.isBlank()) {
                            scope.launch { snackbar.showSnackbar(routingRequiredMessage) }
                        } else {
                            scope.launch {
                                onSaved(
                                    RoutingPolicy(
                                        chatPrimary = chatPrimary,
                                        chatFallback = chatFallback.filter { it != chatPrimary },
                                        asrPrimary = asrPrimary,
                                        asrFallbackToLocal = asrFallback,
                                        ttsPrimary = ttsPrimary,
                                        ttsFallbackToSystem = ttsFallback,
                                        offlineOnly = offlineOnly,
                                    ),
                                ).onFailure { snackbar.showSnackbar(operationFailedMessage) }
                            }
                        }
                    },
                ) { Text(stringResource(R.string.save_routing)) }
            }
        }
    }
}

@Composable
private fun LocalTranslationModelControl(
    state: LocalTranslationModelState,
    onManage: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.local_translation_model), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(
                when (state) {
                    LocalTranslationModelState.Unavailable -> R.string.local_translation_unavailable
                    LocalTranslationModelState.AvailableToDownload -> R.string.local_translation_download_available
                    LocalTranslationModelState.Downloading -> R.string.local_translation_downloading
                    LocalTranslationModelState.Ready -> R.string.local_translation_ready
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state != LocalTranslationModelState.Unavailable) {
            OutlinedButton(onClick = onManage) {
                Icon(
                    if (state == LocalTranslationModelState.AvailableToDownload) {
                        Icons.Default.Download
                    } else {
                        Icons.Default.Settings
                    },
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    stringResource(
                        if (state == LocalTranslationModelState.AvailableToDownload) {
                            R.string.download_local_translation
                        } else {
                            R.string.manage_local_translation
                        },
                    ),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderSelector(
    label: String,
    options: List<RoutingOption>,
    selectedId: String,
    onSelected: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = options.firstOrNull { it.id == selectedId }?.label.orEmpty(),
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            placeholder = { Text(stringResource(R.string.no_compatible_provider)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option.label) }, onClick = {
                    onSelected(option.id)
                    expanded = false
                })
            }
        }
    }
}

private data class RoutingOption(val id: String, val label: String)

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun probeResultText(result: ProbeResult): String = when (result) {
    is ProbeResult.Ok -> stringResource(R.string.status_connected_ms, result.latencyMs)
    is ProbeResult.Unauthorized -> stringResource(R.string.probe_unauthorized)
    is ProbeResult.NotFound -> stringResource(R.string.probe_not_found)
    is ProbeResult.Timeout -> stringResource(R.string.probe_timeout)
    is ProbeResult.SchemaMismatch -> stringResource(R.string.probe_schema_mismatch)
}

private fun validateEditor(editor: ProviderEditor, allowedCleartextHosts: Set<String>): Int? = when {
    editor.displayName.isBlank() -> R.string.provider_name_required
    BaseUrlValidator.validate(editor.baseUrl, allowedCleartextHosts) !is BaseUrlValidation.Valid -> R.string.invalid_base_url
    editor.kinds.isEmpty() -> R.string.capability_required
    else -> null
}

private fun String?.orDefault(profiles: List<ProviderProfile>): String =
    this?.takeIf { selected -> profiles.any { it.uuid == selected } } ?: profiles.firstOrNull()?.uuid.orEmpty()

private fun kindColor(kind: ProviderKind): Color = when (kind) {
    ProviderKind.CHAT -> Color(0xFF1769AA)
    ProviderKind.ASR -> Color(0xFF8A4F00)
    ProviderKind.TTS -> Color(0xFF6A3D9A)
}

@Composable
private fun kindLabel(kind: ProviderKind): String = stringResource(
    when (kind) {
        ProviderKind.CHAT -> R.string.kind_chat
        ProviderKind.ASR -> R.string.kind_asr
        ProviderKind.TTS -> R.string.kind_tts
    },
)

private const val PROBE_TIMEOUT_MS = 1_500L
