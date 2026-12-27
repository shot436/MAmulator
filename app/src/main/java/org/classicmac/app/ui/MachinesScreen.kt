package org.classicmac.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.classicmac.app.ClassicMacViewModel
import org.classicmac.app.data.DiskFormat
import org.classicmac.app.data.MacModel
import org.classicmac.app.data.MachineProfile
import org.classicmac.app.data.QEMU_CACHE_CHOICES_MIB
import org.classicmac.app.data.QemuThreads
import org.classicmac.app.data.Speed
import org.classicmac.app.data.qemuCacheLabel

@Composable
internal fun MachinesScreen(profiles: List<MachineProfile>, model: ClassicMacViewModel) {
    var deleting by remember { mutableStateOf<MachineProfile?>(null) }
    Column(Modifier.fillMaxSize()) {
        if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (profiles.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text("프로필을 만들고 ROM과 부팅 디스크를 추가하세요.", style = MaterialTheme.typography.bodyLarge)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(profiles, key = { it.id }) { profile ->
                    val active = model.running?.profile?.id == profile.id
                    val resume = active || profile.id in model.checkpoints
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(profile.name, style = MaterialTheme.typography.titleLarge)
                            Text("${profile.model.label} · ${memoryLabel(profile.ram)} · ${profile.speed.label}")
                            Text(
                                if (!profile.model.needsRom || (profile.rom != null && profile.model in profile.rom.models)) {
                                    profile.disks.joinToString { it.label }.ifEmpty { "디스크 없음" }
                                } else "ROM 필요",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(onClick = { model.runProfile(profile) }, enabled = !model.busy) {
                                    Text(if (resume) "이어하기" else "시작")
                                }
                                TextButton(onClick = { model.edit(profile) }, enabled = !model.busy && !active) { Text("편집") }
                                TextButton(onClick = { deleting = profile }, enabled = !model.busy && !active) { Text("삭제") }
                            }
                        }
                    }
                }
            }
        }
    }

    deleting?.let { profile ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("‘${profile.name}’ 삭제할까요?") },
            text = { Text("프로필과 작업용 디스크 사본이 삭제됩니다.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    model.deleteProfile(profile)
                }) { Text("삭제") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("취소") } },
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
internal fun MachineEditor(profile: MachineProfile, model: ClassicMacViewModel) {
    var sha by rememberSaveable(profile.id) { mutableStateOf("") }
    var showSha by rememberSaveable(profile.id) { mutableStateOf(false) }
    val romPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.importRom(uri, sha)
    }
    val diskPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.importDraftDisk(uri)
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())

        OutlinedTextField(
            value = profile.name,
            onValueChange = { name -> model.changeDraft { it.copy(name = name.take(80)) } },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("이름") },
            singleLine = true,
            enabled = !model.busy,
        )

        Section("구성") {
            ChoiceField("모델", profile.model, MacModel.entries, { it.label }, !model.busy) { selected ->
                model.changeDraft { it.copy(model = selected, ram = selected.defaultRam) }
            }
            ChoiceField("메모리", profile.ram, profile.model.memory, ::memoryLabel, !model.busy) { ram ->
                model.changeDraft { it.copy(ram = ram) }
            }
            ChoiceField("속도", profile.speed, Speed.entries, { it.label }, !model.busy) { speed ->
                model.changeDraft { it.copy(speed = speed) }
            }
        }

        if (profile.model == MacModel.POWERMAC_QEMU) Section("QEMU") {
            ChoiceField("TCG 스레드", profile.qemuThreads, QemuThreads.entries, { it.label }, !model.busy) { threads ->
                model.changeDraft { it.copy(qemuThreads = threads) }
            }
            ChoiceField("TCG 버퍼", profile.qemuCacheMib, QEMU_CACHE_CHOICES_MIB, ::qemuCacheLabel, !model.busy) { mib ->
                model.changeDraft { it.copy(qemuCacheMib = mib) }
            }
        }

        if (profile.model.needsRom) Section("ROM") {
            val rom = profile.rom
            if (rom == null) {
                Text(
                    "ROM이 선택되지 않음",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(rom.label, style = MaterialTheme.typography.bodyLarge)
                Text(
                    rom.sha256,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (profile.model !in rom.models) {
                    Text("이 ROM은 선택한 모델에 맞지 않습니다. 호환 모델:", color = MaterialTheme.colorScheme.error)
                    rom.models.forEach { suggested ->
                        OutlinedButton(
                            onClick = { model.changeDraft { it.copy(model = suggested, ram = suggested.defaultRam) } },
                            enabled = !model.busy,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(suggested.label) }
                    }
                }
            }
            FilledTonalButton(
                onClick = { romPicker.launch(arrayOf("*/*")) },
                enabled = !model.busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (rom == null) "ROM 가져오기" else "ROM 교체") }
            TextButton(onClick = { showSha = !showSha }) {
                Text(if (showSha) "SHA-256 확인 숨기기" else "SHA-256 확인")
            }
            if (showSha) {
                OutlinedTextField(
                    value = sha,
                    onValueChange = { sha = it.take(64) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("예상 SHA-256 (선택)") },
                    singleLine = true,
                )
            }
        }

        Section("디스크 · ${profile.disks.size}/${profile.model.drives}") {
            if (profile.disks.isEmpty()) {
                Text(
                    "아직 이미지가 없습니다",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            profile.disks.forEachIndexed { index, disk ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            disk.label,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            disk.format.label,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (index > 0) IconButton(
                        onClick = {
                            model.changeDraft { draft ->
                                val ordered = draft.disks.toMutableList()
                                ordered.add(index - 1, ordered.removeAt(index))
                                draft.copy(disks = ordered)
                            }
                        },
                        enabled = !model.busy,
                    ) { Icon(Icons.Filled.ArrowUpward, contentDescription = "위로") }
                    IconButton(onClick = { model.removeDraftDisk(disk) }, enabled = !model.busy) {
                        Icon(Icons.Filled.Delete, contentDescription = "제거")
                    }
                }
            }
            if (profile.disks.size > profile.model.drives) {
                Text("이 모델은 디스크를 최대 ${profile.model.drives}개까지 지원합니다.", color = MaterialTheme.colorScheme.error)
            }
            FilledTonalButton(
                onClick = { diskPicker.launch(arrayOf("*/*")) },
                enabled = !model.busy && profile.disks.size < profile.model.drives,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("이미지 가져오기") }
            if (profile.model == MacModel.POWERMAC) {
                Text(
                    "SheepShaver: PPC ROM(‘Mac OS ROM’, 보통 4 MiB 또는 CHRP-BOOT)과 64비트 기기가 필요합니다. " +
                        "Mac OS 9.0–9.0.4를 지원하며 9.1+는 실행되지 않습니다. 설치하려면 .iso CD 이미지를 목록 맨 위에 넣으세요.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (profile.model == MacModel.POWERMAC_QEMU) {
                Text(
                    "QEMU(mac99, G4): ROM이 필요 없으며 Mac OS 9.1–9.2.2와 9.0.x에 사용할 수 있습니다. 64비트 기기가 필요합니다. " +
                        "디스크 최대 4개, CD 이미지(.iso)는 시작 전에 넣고 설치 후에는 빼세요. " +
                        ".dc42 이미지는 지원하지 않습니다. 마우스는 상대 모드(‘트랙패드’)만 지원하며 소리는 없습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (profile.model.hasHardDrives) {
                OutlinedButton(
                    onClick = model::createDraftHardDisk,
                    enabled = !model.busy && profile.disks.size < profile.model.drives,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (profile.model.isPowerPc) "하드 디스크 만들기 · 2 GiB" else "하드 디스크 만들기 · 256 MiB") }
                if (profile.disks.any { it.format == DiskFormat.CD }) {
                    Text(
                        "설치하려면 CD를 맨 위로 옮기세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

internal fun memoryLabel(kib: Int): String = if (kib < 1024) "$kib KiB" else "${kib / 1024} MiB"

@Composable
internal fun <T> ChoiceField(
    title: String,
    selected: T,
    choices: List<T>,
    label: (T) -> String,
    enabled: Boolean = true,
    onChoose: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val active = enabled && choices.size > 1
    Box(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = label(selected),
            onValueChange = {},
            readOnly = true,
            enabled = active,
            label = { Text(title) },
            trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null) },
            modifier = Modifier.fillMaxWidth(),
        )
        if (active) Box(Modifier.matchParentSize().clickable { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { choice ->
                DropdownMenuItem(
                    text = { Text(label(choice)) },
                    onClick = {
                        open = false
                        onChoose(choice)
                    },
                    enabled = selected != choice,
                )
            }
        }
    }
}

@Composable
internal fun <T> ChoiceButton(
    title: String,
    selected: T,
    choices: List<T>,
    label: (T) -> String,
    enabled: Boolean = true,
    onChoose: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = enabled && choices.size > 1) {
            Text("$title · ${label(selected)}")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { choice ->
                DropdownMenuItem(
                    text = { Text(label(choice)) },
                    onClick = {
                        open = false
                        onChoose(choice)
                    },
                    enabled = selected != choice,
                )
            }
        }
    }
}
