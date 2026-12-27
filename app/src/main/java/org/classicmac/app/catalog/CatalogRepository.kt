package org.classicmac.app.catalog

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.decodeFromString
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.classicmac.app.data.appJson
import org.classicmac.app.data.copyLimited
import org.classicmac.app.data.hex
import org.classicmac.app.data.replace
import org.classicmac.app.data.sha256
import org.classicmac.app.data.sha256Pattern
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal const val DOWNLOADS_TAG = "classicmac.catalog.download"
internal const val PROGRESS_BYTES = "written"
internal const val DOWNLOAD_ERROR = "error"
private const val MAX_MANIFEST = 2L * 1024 * 1024

internal class CatalogRepository(private val context: Context) {
    private val work get() = WorkManager.getInstance(context)

    fun cached(url: String): CatalogManifest {
        if (url.isNotEmpty()) {
            val file = manifestFile(url)
            if (file.isFile) {
                val manifest = runCatching { file.inputStream().use(::parseManifest) }.getOrNull()
                if (manifest != null) return manifest
            }
        }
        return context.assets.open("manifest.example.json").use(::parseManifest)
    }

    suspend fun fetch(url: String): CatalogManifest {
        val requestUrl = requireNotNull(url.toHttpUrlOrNull()?.takeIf(::isHttps)) { "HTTPS 매니페스트 주소를 입력하세요." }
        val generation = CatalogFiles.epoch()
        val request = Request.Builder().url(requestUrl).build()
        val data = CatalogNetwork.open(request, ::isHttps).use { response ->
            if (!response.isSuccessful) throw IOException("매니페스트를 사용할 수 없습니다(HTTP ${response.code}).")
            val body = response.body ?: throw IOException("매니페스트 응답이 비어 있습니다.")
            val buffer = ByteArrayOutputStream()
            body.byteStream().copyLimited(buffer, MAX_MANIFEST)
            buffer.toByteArray()
        }
        val manifest = data.inputStream().use(::parseManifest)
        CatalogFiles.current(generation) {
            val target = manifestFile(url)
            target.parentFile?.mkdirs()
            val temp = File.createTempFile("manifest-", ".tmp", target.parentFile)
            try {
                temp.writeBytes(data)
                temp.replace(target)
            } finally {
                temp.delete()
            }
        }
        return manifest
    }

    fun enqueue(entry: CatalogEntry) {
        check(entry.available) { "이미지에는 URL과 SHA-256이 필요합니다." }
        val request = OneTimeWorkRequestBuilder<DiskDownloadWorker>()
            .setInputData(workDataOf(
                "url" to entry.url,
                "sha256" to entry.sha256.lowercase(),
                "size" to entry.size,
            ))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .addTag(DOWNLOADS_TAG)
            .build()
        work.enqueueUniqueWork(CatalogFiles.workName(entry), ExistingWorkPolicy.KEEP, request)
    }

    fun observe(entry: CatalogEntry) = work.getWorkInfosForUniqueWorkFlow(CatalogFiles.workName(entry))

    fun cancel(entry: CatalogEntry) {
        work.cancelUniqueWork(CatalogFiles.workName(entry))
    }

    fun downloaded(entry: CatalogEntry): Boolean =
        entry.available && CatalogFiles.image(context, entry.sha256).let { it.isFile && it.length() == entry.size }

    suspend fun <T> useImage(entry: CatalogEntry, action: (File) -> T): T = CatalogFiles.lock.withLock {
        check(entry.available) { "아직 확인되지 않은 항목입니다." }
        val file = CatalogFiles.image(context, entry.sha256)
        check(file.isFile && file.length() == entry.size) { "이미지를 다시 다운로드하세요." }
        if (!file.sha256().equals(entry.sha256, ignoreCase = true)) {
            file.delete()
            throw IOException("다운로드한 이미지의 SHA-256이 매니페스트와 다릅니다.")
        }
        action(file)
    }

    suspend fun clear() {
        work.cancelAllWorkByTag(DOWNLOADS_TAG).result.get()
        CatalogFiles.clear(context)
    }

    private fun manifestFile(url: String): File {
        val key = MessageDigest.getInstance("SHA-256").digest(url.encodeToByteArray()).hex()
        return File(CatalogFiles.directory(context), "manifest-$key.json")
    }

    private fun parseManifest(input: InputStream): CatalogManifest {
        val data = ByteArrayOutputStream()
        input.copyLimited(data, MAX_MANIFEST)
        return appJson.decodeFromString<CatalogManifest>(data.toString(Charsets.UTF_8.name())).validated()
    }
}

internal object CatalogFiles {
    val lock = Mutex()
    private var generation = 0L
    private val downloadLocks = Array(16) { Mutex() }

    fun directory(context: Context) = File(context.cacheDir, "catalog")
    fun workName(entry: CatalogEntry) = "classicmac.catalog.${entry.sha256.lowercase()}"

    fun image(context: Context, hash: String): File {
        require(sha256Pattern.matches(hash))
        return File(directory(context), "${hash.lowercase()}.image")
    }

    suspend fun epoch(): Long = lock.withLock { generation }

    suspend fun <T> withDownload(hash: String, action: suspend () -> T): T =
        downloadLocks[(hash.hashCode() and Int.MAX_VALUE) % downloadLocks.size].withLock { action() }

    suspend fun <T> current(epoch: Long, action: () -> T): T = lock.withLock {
        if (epoch != generation) throw IOException("카탈로그 캐시가 지워졌습니다.")
        action()
    }

    suspend fun clear(context: Context) = lock.withLock {
        generation++
        check(directory(context).deleteRecursively()) { "카탈로그 캐시를 지우지 못했습니다." }
    }
}

internal object CatalogNetwork {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    fun open(initial: Request, allowed: (HttpUrl) -> Boolean): Response {
        var request = initial
        repeat(8) {
            if (!allowed(request.url)) throw CatalogDownloadException("링크가 허용된 출처를 벗어납니다.")
            val response = client.newCall(request).execute()
            if (!response.isRedirect) return response
            response.use {
                val location = it.header("Location")
                val redirect = location?.let(request.url::resolve)
                    ?: throw CatalogDownloadException("아카이브가 잘못된 파일 주소를 반환했습니다.")
                request = request.newBuilder().url(redirect).build()
            }
        }
        throw CatalogDownloadException("리디렉션이 너무 많습니다.")
    }
}

internal class CatalogDownloadException(message: String) : IOException(message)
