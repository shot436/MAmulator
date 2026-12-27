package org.classicmac.app.emulator

import android.content.Context
import org.classicmac.app.data.AppLog
import org.classicmac.app.data.DiskRef
import org.classicmac.app.data.MachineProfile
import org.classicmac.app.data.MediaFiles
import org.classicmac.core.FrameFormat
import org.classicmac.core.MachineCore
import java.io.File

internal data class BootResult(
    val slots: List<DiskRef?>,
    val format: FrameFormat,
    val stateRejected: Boolean,
)

internal class MacSession(context: Context, private val media: MediaFiles, private val log: AppLog) {
    private val checkpoints = CheckpointFiles(context)
    private val qemu = QemuRuntime(context)

    fun hasCheckpoint(profile: MachineProfile): Boolean = profile.model.supportsSnapshots && checkpoints.exists(profile)

    /** Why a machine stopped on its own, when the core left an explanation (QEMU log). */
    fun stopReason(profile: MachineProfile): String? =
        if (profile.model == org.classicmac.app.data.MacModel.POWERMAC_QEMU)
            qemu.logTail()?.let { "QEMU가 중지되었습니다:\n$it" }
        else null

    fun discardCheckpoint(profile: MachineProfile) = checkpoints.clear(profile)

    fun start(profile: MachineProfile, restore: Boolean, sound: Boolean): BootResult {
        require(!profile.model.requiresArm64 || org.classicmac.app.data.deviceSupportsArm64()) {
            "${profile.model.label}: 64비트 기기(arm64-v8a)가 필요합니다."
        }
        val rom = if (profile.model.needsRom) {
            requireNotNull(profile.rom) { "${profile.model.label}용 ROM을 가져오세요." }
        } else null
        require(rom == null || profile.model in rom.models) {
            "이 ROM은 ${rom?.models?.joinToString { it.label }}에 적합합니다."
        }
        require(profile.ram in profile.model.memory && profile.disks.size <= profile.model.drives) {
            "프로필의 메모리 용량과 디스크 개수를 확인하세요."
        }
        require(profile.disks.all { it.format.supports(profile.model) }) { "프로필에 다른 모델용 이미지가 있습니다." }
        // QEMU takes a directory with its firmware instead of a ROM file.
        val romFile = if (rom != null) media.verifyRom(rom) else qemu.prepare()
        if (rom == null) qemu.writeOptions(profile.qemuThreads.arg, profile.qemuCacheMib)
        var rejected = false
        if (restore && hasCheckpoint(profile)) {
            try {
                val checkpoint = checkpoints.read(profile)
                val mediaByName = profile.disks.associateBy { it.file }
                startCore(profile, romFile, sound)
                checkpoint.slots.forEachIndexed { slot, file ->
                    if (file != null) mount(mediaByName.getValue(file), slot)
                }
                check(MachineCore.restoreState(checkpoint.state)) { "스냅샷이 현재 이미지나 빌드와 호환되지 않습니다." }
                return BootResult(mounted(profile), MachineCore.frameFormat(), false)
            } catch (error: Exception) {
                MachineCore.stop()
                checkpoints.clear(profile)
                rejected = true
                log.write("머신 스냅샷 거부됨", error)
            }
        }
        startCore(profile, romFile, sound)
        try {
            profile.disks.forEachIndexed { slot, disk -> mount(disk, slot) }
            checkStart(MachineCore.finishBoot())
        } catch (error: Exception) {
            MachineCore.stop()
            throw error
        }
        return BootResult(mounted(profile), MachineCore.frameFormat(), rejected)
    }

    fun mount(disk: DiskRef, slot: Int = -1): Int {
        val result = MachineCore.insertDisk(media.diskFile(disk).absolutePath, slot)
        check(result >= 0) { diskError(result) }
        return result
    }

    fun mounted(profile: MachineProfile): List<DiskRef?> {
        val known = profile.disks.associateBy { it.file }
        return MachineCore.mountedDisks().take(profile.model.drives).map { path ->
            path?.let { known[File(it).name] }
        }
    }

    fun checkpoint(profile: MachineProfile) {
        val state = checkNotNull(MachineCore.saveState()) { "머신 스냅샷을 만들지 못했습니다." }
        checkpoints.save(profile, MachineCore.mountedDisks(), state)
    }

    private fun startCore(profile: MachineProfile, rom: File, sound: Boolean) {
        val result = MachineCore.start(rom.absolutePath, profile.model.nativeId, profile.ram, paused = true)
        checkStart(result)
        MachineCore.setSpeed(profile.speed.nativeValue)
        MachineCore.setSound(sound)
    }

    private fun checkStart(result: Int) {
        check(result == MachineCore.OK) {
            when (result) {
                MachineCore.ROM_MISSING -> "ROM을 찾을 수 없습니다. 프로필에서 가져오세요."
                MachineCore.ROM_INVALID -> "커널이 선택한 모델용 ROM을 거부했습니다."
                MachineCore.UNSUPPORTED -> "이 모델과 메모리 용량은 지원되지 않습니다."
                MachineCore.BUSY -> "다른 머신이 아직 실행 중입니다."
                else -> "에뮬레이터 커널을 시작하지 못했습니다."
            }
        }
    }
}

internal fun diskError(error: Int): String = when (error) {
    MachineCore.DISK_FULL -> "모든 드라이브가 사용 중입니다."
    MachineCore.DISK_INVALID -> "에뮬레이터 커널이 이미지를 인식하지 못했습니다."
    MachineCore.DISK_SHUTDOWN_REQUIRED -> "머신을 종료하고 프로필에 이미지를 추가하세요."
    MachineCore.DISK_IN_USE -> "이미 넣은 이미지입니다."
    else -> "디스크 이미지를 열지 못했습니다."
}
