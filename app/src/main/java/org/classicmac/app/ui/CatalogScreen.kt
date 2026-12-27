package org.classicmac.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import org.classicmac.app.ClassicMacViewModel
import org.classicmac.app.catalog.CatalogEntry
import org.classicmac.app.catalog.CatalogType
import org.classicmac.app.catalog.DOWNLOAD_ERROR
import org.classicmac.app.catalog.PROGRESS_BYTES
import org.classicmac.app.catalog.parseArchiveUrl
import org.classicmac.app.data.DiskFormat
import org.classicmac.app.data.MacModel
import org.classicmac.app.data.MachineProfile

@Composable
internal fun CatalogScreen(manifestUrl: String, profiles: List<MachineProfile>, model: ClassicMacViewModel) {
    var query by rememberSaveable { mutableStateOf("") }
    var system by rememberSaveable { mutableStateOf<String?>(null) }
    var machine by rememberSaveable { mutableStateOf<MacModel?>(null) }
    var type by rememberSaveable { mutableStateOf<CatalogType?>(null) }
    var format by rememberSaveable { mutableStateOf<DiskFormat?>(null) }
    var use by remember { mutableStateOf<CatalogEntry?>(null) }
    val state = model.catalogState
    LaunchedEffect(manifestUrl) { model.refreshCatalog(manifestUrl) }

    val versions = state.entries.map { it.systemVersion }.distinct().sorted()
    val selectedVersion = system?.takeIf { it in versions }
    val matching = state.entries.filter { entry ->
        val matchesQuery = query.isBlank() || (listOf(entry.title, entry.systemVersion) + entry.tags +
            entry.models.map { it.label }).any { it.contains(query.trim(), ignoreCase = true) }
        matchesQuery && (selectedVersion == null || entry.systemVersion == selectedVersion) &&
            (machine == null || machine in entry.models) && (type == null || type == entry.type) &&
            (format == null || format == entry.format)
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("이미지 검색") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
            )
            if (manifestUrl.isNotBlank()) {
                TextButton(
                    onClick = { model.refreshCatalog(manifestUrl) },
                    enabled = !state.loading,
                ) { Text("새로고침") }
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterDropdown("버전", selectedVersion, versions, { it }) { system = it }
            FilterDropdown("모델", machine, MacModel.entries.toList(), { it.label }) { machine = it }
            FilterDropdown("종류", type, CatalogType.entries.toList(), { it.label }) { type = it }
            FilterDropdown("형식", format, DiskFormat.entries.toList(), { it.label }) { format = it }
        }
        if (state.loading || model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.notice?.let {
            Text(
                it,
                Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (matching.isEmpty() && !state.loading) {
            Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
                Text(if (state.entries.isEmpty()) "카탈로그에 아직 항목이 없습니다." else "이 필터에 맞는 항목이 없습니다.")
            }
        }
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(matching, key = { it.id }) { entry ->
                CatalogCard(entry, model) { use = entry }
            }
        }
    }
    use?.let { entry ->
        val compatible = profiles.filter {
            entry.supports(it) && it.disks.size < it.model.drives &&
                (it.model.supportsLiveMedia || it.id != model.running?.profile?.id)
        }
        AlertDialog(
            onDismissRequest = { use = null },
            title = { Text("이미지 사용") },
            text = {
                Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                    Text(entry.title, style = MaterialTheme.typography.bodyMedium)
                    compatible.forEach { profile ->
                        TextButton(onClick = {
                            use = null
                            model.useCatalogImage(entry, profile)
                        }) {
                            val verb = if (model.running?.profile?.id == profile.id) "넣기" else "추가"
                            Text("${profile.name}에 $verb")
                        }
                    }
                    if (compatible.isEmpty()) {
                        Text("드라이브가 비어 있는 호환 프로필이 없습니다.")
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    use = null
                    model.useCatalogImage(entry)
                }) { Text("새 머신") }
            },
            dismissButton = { TextButton(onClick = { use = null }) { Text("취소") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> FilterDropdown(
    title: String,
    selected: T?,
    options: List<T>,
    label: (T) -> String,
    onChoose: (T?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = selected != null,
            onClick = { open = true },
            label = { Text(if (selected == null) title else label(selected)) },
            trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp)) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("전체") },
                onClick = { open = false; onChoose(null) },
                enabled = selected != null,
            )
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(label(option)) },
                    onClick = { open = false; onChoose(option) },
                    enabled = option != selected,
                )
            }
        }
    }
}

@Composable
private fun CatalogCard(entry: CatalogEntry, model: ClassicMacViewModel, use: () -> Unit) {
    val worksFlow = remember(entry.sha256) { model.catalog.observe(entry) }
    val works by worksFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val work = works.firstOrNull { !it.state.isFinished } ?: works.firstOrNull()
    val downloaded = model.catalog.downloaded(entry)
    val active = !downloaded && work != null && !work.state.isFinished
    val handler = LocalUriHandler.current
    val archive = parseArchiveUrl(entry.source)?.host.orEmpty()

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(entry.title, style = MaterialTheme.typography.titleMedium)
            Text(
                "${entry.type.label} · ${entry.format.label} · ${imageSize(entry.size)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                (listOf(entry.models.joinToString { it.label }) + entry.tags).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (active) {
                val bytes = work.progress.getLong(PROGRESS_BYTES, 0)
                val progress = (bytes.toFloat() / entry.size).coerceIn(0f, 1f)
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                Text(
                    when (work.state) {
                        WorkInfo.State.RUNNING -> "다운로드 ${(100 * progress).toInt()}%"
                        else -> "다운로드 대기 중"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            } else if (!downloaded && work?.state == WorkInfo.State.FAILED) {
                Text(
                    work.outputData.getString(DOWNLOAD_ERROR) ?: "다운로드에 실패했습니다.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    downloaded -> Button(onClick = use, enabled = !model.busy) { Text("사용") }
                    active -> TextButton(onClick = { model.catalog.cancel(entry) }) { Text("취소") }
                    entry.available -> Button(onClick = { model.downloadCatalogImage(entry) }, enabled = !model.busy) {
                        Text(if (work?.state == WorkInfo.State.FAILED) "다시 시도" else "다운로드")
                    }
                    else -> Text("URL 또는 SHA-256 확인 중", style = MaterialTheme.typography.bodySmall)
                }
                if (downloaded) Text(
                    "다운로드됨",
                    Modifier.padding(start = 12.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Box(Modifier.weight(1f))
                TextButton(onClick = {
                    try {
                        handler.openUri(entry.source)
                    } catch (error: IllegalArgumentException) {
                        model.showError("원본 페이지를 열 수 없습니다.", error)
                    }
                }) { Text(archive) }
            }
        }
    }
}

private fun imageSize(bytes: Long): String =
    if (bytes < 1024 * 1024) "${bytes / 1024} KiB"
    else "%.1f MiB".format(java.util.Locale.getDefault(), bytes / (1024.0 * 1024))
