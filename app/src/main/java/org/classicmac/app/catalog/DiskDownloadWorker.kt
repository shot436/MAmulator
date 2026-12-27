package org.classicmac.app.catalog

import android.content.Context
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response
import org.classicmac.app.data.AppLog
import org.classicmac.app.data.MAX_POWERMAC_IMAGE_SIZE
import org.classicmac.app.data.replace
import org.classicmac.app.data.sha256
import org.classicmac.app.data.sha256Pattern
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

internal class DiskDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val url = parseArchiveUrl(inputData.getString("url").orEmpty())
        val hash = inputData.getString("sha256").orEmpty()
        val expected = inputData.getLong("size", 0L)
        if (url == null || !sha256Pattern.matches(hash) || expected !in 1536..MAX_POWERMAC_IMAGE_SIZE) {
            return@withContext failure("다운로드 데이터가 올바르지 않습니다.")
        }

        try {
            CatalogFiles.withDownload(hash) { download(url, hash, expected) }
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (error: CatalogDownloadException) {
            failure(error.message ?: "이미지가 거부되었습니다.", error)
        } catch (error: IOException) {
            if (runAttemptCount < 5) Result.retry()
            else failure(error.message ?: "이미지를 다운로드하지 못했습니다.", error)
        }
    }

    private suspend fun download(url: HttpUrl, hash: String, expected: Long) {
        val epoch = CatalogFiles.epoch()
        val target = CatalogFiles.image(applicationContext, hash)
        val partial = File(target.parentFile, "${target.name}.part")
        val validator = File(target.parentFile, "${target.name}.validator")
        var existing = 0L
        val cached = CatalogFiles.current(epoch) {
            if (target.isFile && target.length() == expected && target.sha256() == hash) {
                true
            } else {
                target.delete()
                target.parentFile?.mkdirs()
                if (partial.length() > expected) removePartial(partial, validator)
                existing = partial.length()
                false
            }
        }
        if (cached) return

        setProgress(workDataOf(PROGRESS_BYTES to existing))
        if (existing < expected) {
            transfer(url, expected, existing, epoch, partial, validator)
        }
        currentCoroutineContext().ensureActive()
        if (partial.length() != expected) throw IOException("아카이브가 이미지의 일부만 전송했습니다.")
        if (partial.sha256() != hash) {
            CatalogFiles.current(epoch) { removePartial(partial, validator) }
            throw CatalogDownloadException("다운로드한 이미지의 SHA-256이 매니페스트와 다릅니다.")
        }
        currentCoroutineContext().ensureActive()
        CatalogFiles.current(epoch) {
            partial.replace(target)
            validator.delete()
        }
        AppLog(applicationContext).write("카탈로그 이미지 SHA-256 확인 완료")
    }

    private suspend fun transfer(
        url: HttpUrl,
        expected: Long,
        existing: Long,
        epoch: Long,
        partial: File,
        validator: File,
    ) {
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
        if (existing > 0) {
            request.header("Range", "bytes=$existing-")
            CatalogFiles.current(epoch) {
                if (validator.isFile && validator.length() in 1..256) {
                    val value = validator.readText()
                    if (value.all { it.code in 32..126 }) request.header("If-Range", value)
                }
            }
        }
        CatalogNetwork.open(request.build(), ::isArchiveUrl).use { response ->
            val offset = when (response.code) {
                200 -> 0L
                206 -> {
                    if (!matchesRange(response, existing, expected)) {
                        CatalogFiles.current(epoch) { removePartial(partial, validator) }
                        throw IOException("아카이브가 잘못된 바이트 범위를 반환했습니다.")
                    }
                    existing
                }
                416 -> {
                    CatalogFiles.current(epoch) { removePartial(partial, validator) }
                    throw IOException("범위가 만료되었습니다. 다운로드를 처음부터 다시 시작합니다.")
                }
                408, 425, 429, in 500..599 -> throw IOException("아카이브를 일시적으로 사용할 수 없습니다(HTTP ${response.code}).")
                else -> throw CatalogDownloadException("아카이브가 다운로드를 거부했습니다(HTTP ${response.code}).")
            }
            val body = response.body ?: throw IOException("아카이브가 빈 파일을 반환했습니다.")
            if (body.contentLength() > expected - offset) {
                CatalogFiles.current(epoch) { removePartial(partial, validator) }
                throw CatalogDownloadException("파일 크기가 매니페스트 값보다 큽니다.")
            }

            val file = CatalogFiles.current(epoch) {
                // Truncate before replacing the validator so restart never pairs old bytes with a new one.
                val stream = FileOutputStream(partial, offset > 0)
                try {
                    val etag = response.header("ETag")?.takeIf { it.startsWith('"') }
                    val value = etag ?: response.header("Last-Modified")
                    if (value != null && value.length in 1..256) validator.writeText(value)
                    else if (offset == 0L) validator.delete()
                } catch (error: IOException) {
                    stream.close()
                    throw error
                }
                stream
            }
            var written = offset
            var lastUpdate = SystemClock.elapsedRealtime()
            val buffer = ByteArray(64 * 1024)
            try {
                file.use { output ->
                    val input = body.byteStream()
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        currentCoroutineContext().ensureActive()
                        if (count == -1) break
                        written += count
                        if (written > expected) throw CatalogDownloadException("파일 크기가 매니페스트와 다릅니다.")
                        output.write(buffer, 0, count)
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastUpdate >= 250 || written == expected) {
                            setProgress(workDataOf(PROGRESS_BYTES to written))
                            lastUpdate = now
                        }
                    }
                    output.fd.sync()
                }
            } catch (error: CatalogDownloadException) {
                CatalogFiles.current(epoch) { removePartial(partial, validator) }
                throw error
            }
        }
    }

    private fun matchesRange(response: Response, requested: Long, expected: Long): Boolean {
        val values = CONTENT_RANGE.matchEntire(response.header("Content-Range").orEmpty())?.groupValues ?: return false
        val start = values[1].toLongOrNull() ?: return false
        val end = values[2].toLongOrNull() ?: return false
        val size = values[3].toLongOrNull() ?: return false
        val length = response.body?.contentLength() ?: -1L
        return start == requested && end in start until expected && size == expected &&
            (length < 0 || length == end - start + 1)
    }

    private fun failure(message: String, error: Throwable? = null): Result {
        AppLog(applicationContext).write("이미지 다운로드 오류", error)
        return Result.failure(workDataOf(DOWNLOAD_ERROR to message.take(500)))
    }

    private fun removePartial(partial: File, validator: File) {
        partial.delete()
        validator.delete()
    }

    private companion object {
        val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)")
    }
}
