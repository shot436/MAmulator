package org.classicmac.app.catalog

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.classicmac.app.data.DiskFormat
import org.classicmac.app.data.MAX_POWERMAC_IMAGE_SIZE
import org.classicmac.app.data.MAX_IMAGE_SIZE
import org.classicmac.app.data.MacModel
import org.classicmac.app.data.MachineProfile
import org.classicmac.app.data.sha256Pattern

@Serializable
internal data class CatalogManifest(val version: Int, val entries: List<CatalogEntry>) {
    fun validated(): CatalogManifest {
        require(version == 1) { "지원하지 않는 매니페스트 버전입니다." }
        require(entries.size <= 2000 && entries.map { it.id }.toSet().size == entries.size) {
            "매니페스트에 항목이 너무 많거나 중복된 ID가 있습니다."
        }
        entries.forEach { it.validate() }
        return this
    }
}

@Serializable
internal enum class CatalogType(val label: String) {
    @SerialName("system") SYSTEM("시스템"),
    @SerialName("application") APPLICATION("프로그램"),
    @SerialName("tour") TOUR("튜토리얼")
}

@Serializable
internal data class CatalogEntry(
    val id: String,
    val title: String,
    val systemVersion: String,
    val type: CatalogType,
    val format: DiskFormat,
    val models: List<MacModel>,
    val size: Long,
    val url: String,
    val sha256: String,
    val source: String,
    val tags: List<String>,
    val minimumRamKiB: Int = 0,
) {
    val available: Boolean get() = url != "TODO" && sha256 != "TODO"

    fun supports(profile: MachineProfile): Boolean =
        profile.model in models && profile.ram >= minimumRamKiB

    fun validate() {
        val maximum = when (format) {
            DiskFormat.CD, DiskFormat.HARD_DISK -> MAX_POWERMAC_IMAGE_SIZE
            else -> MAX_IMAGE_SIZE
        }
        require(id.matches(Regex("[a-z0-9][a-z0-9_-]{0,79}")) && title.isNotBlank() && title.length <= 160 &&
            systemVersion.isNotBlank() && systemVersion.length <= 32 && models.isNotEmpty() &&
            models.distinct().size == models.size && models.all(format::supports) &&
            models.any { it.memory.last() >= minimumRamKiB } &&
            size in 1536..maximum && minimumRamKiB in 0..65536 &&
            tags.size <= 16 && tags.all { it.isNotBlank() && it.length <= 64 }
        ) { "‘$title’ 항목의 데이터가 올바르지 않습니다." }
        require((url == "TODO" || parseArchiveUrl(url) != null) &&
            (sha256 == "TODO" || sha256Pattern.matches(sha256)) && parseArchiveUrl(source) != null
        ) { "‘$title’ 항목의 주소와 SHA-256을 확인하세요." }
    }
}

internal fun isHttps(url: HttpUrl): Boolean =
    url.isHttps && url.username.isEmpty() && url.password.isEmpty()

internal fun isArchiveUrl(url: HttpUrl): Boolean =
    isHttps(url) && url.port == 443 && listOf("archive.org", "macintoshgarden.org").any { domain ->
        url.host == domain || url.host.endsWith(".$domain")
    }

internal fun parseArchiveUrl(url: String): HttpUrl? =
    url.takeIf { it.length <= 2000 }?.toHttpUrlOrNull()?.takeIf(::isArchiveUrl)
