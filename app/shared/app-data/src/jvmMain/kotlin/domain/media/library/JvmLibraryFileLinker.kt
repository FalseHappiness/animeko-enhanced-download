/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.domain.media.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.exp
import kotlin.random.Random
import me.him188.ani.utils.coroutines.IO_
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import me.him188.ani.utils.logging.logger
import me.him188.ani.utils.logging.warn
import org.openani.mediamp.ffmpeg.FFmpegKit

/**
 * Android 与桌面端共用的 [LibraryFileLinker] 实现.
 *
 * 硬链接优先: 下载库与缓存通常位于同一分区 (桌面端下载库甚至可以就指向缓存目录),
 * 硬链接不复制数据, 秒级完成且不占额外空间; 跨分区或文件系统不支持硬链接 (例如 FAT32、部分 FUSE 挂载) 时自动退回复制.
 */
class JvmLibraryFileLinker : LibraryFileLinker {
    private val ffmpegKit by lazy { FFmpegKit() }

    // ffmpeg 的日志处理器是进程级的, 只能装一个; 由 decodeErrorSink 决定当前是否有人要收集错误行.

    @Volatile
    private var decodeErrorSink: ((String) -> Unit)? = null

    /**
     * 同时最多跑几个解码校验.
     *
     * ffmpeg 的日志处理器是进程级全局的, 太多并发会串台; 但完全串行又会让第二部番剧一直排队,
     * 所以折中为 2 个并行.
     */
    private val decodeSlots = kotlinx.coroutines.sync.Semaphore(MAX_PARALLEL_DECODES)

    /**
     * 解码调用跑在这个独立作用域里.
     *
     * `ffmpegKit.execute` 是 JNI 阻塞调用, 用户点"取消"时没法真的中断它,
     * 所以把它放到独立作用域, 调用方只 `await` 它: 取消/超时就放弃等待, 阻塞线程自己在后台跑完.
     */
    private val decodeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO_)
    override suspend fun linkOrCopy(
        sourcePath: String,
        targetPath: String,
        preferHardLink: Boolean,
    ): LibraryLinkResult = withContext(Dispatchers.IO_) {
        try {
            val source: Path = Paths.get(sourcePath)
            val target: Path = Paths.get(targetPath)
            if (!Files.exists(source)) {
                return@withContext LibraryLinkResult.Failed("源文件不存在: $sourcePath")
            }

            target.parent?.let { Files.createDirectories(it) }

            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                val sameSize = runCatching { Files.size(target) == Files.size(source) }.getOrDefault(false)
                if (sameSize) return@withContext LibraryLinkResult.AlreadyPresent
                return@withContext LibraryLinkResult.Conflict
            }

            if (preferHardLink) {
                val linked = runCatching {
                    Files.createLink(target, source.toRealPath())
                }.isSuccess
                if (linked) return@withContext LibraryLinkResult.Linked
            }

            Files.copy(source, target, StandardCopyOption.COPY_ATTRIBUTES)
            LibraryLinkResult.Copied
        } catch (e: Exception) {
            LibraryLinkResult.Failed(e.message ?: e::class.simpleName)
        }
    }

    override suspend fun moveFile(sourcePath: String, targetPath: String): LibraryLinkResult =
        withContext(Dispatchers.IO_) {
            try {
                val source: Path = Paths.get(sourcePath)
                val target: Path = Paths.get(targetPath)
                if (!Files.exists(source)) return@withContext LibraryLinkResult.Failed("源文件不存在: $sourcePath")
                // 源和目标就是同一个文件时不能"移动", 否则会把自己删掉
                if (runCatching { Files.isSameFile(source, target) }.getOrDefault(false)) {
                    return@withContext LibraryLinkResult.AlreadyPresent
                }
                target.parent?.let { Files.createDirectories(it) }

                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                    val sameSize = runCatching { Files.size(target) == Files.size(source) }.getOrDefault(false)
                    if (sameSize) {
                        // 目标已就绪, 源文件是多余的一份, 直接删掉
                        runCatching { Files.delete(source) }
                        return@withContext LibraryLinkResult.AlreadyPresent
                    }
                    return@withContext LibraryLinkResult.Conflict
                }

                val moved = runCatching {
                    Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
                }.isSuccess
                if (moved) return@withContext LibraryLinkResult.Moved

                // 跨分区: 复制后删除源
                val retried = runCatching {
                    Files.move(source, target)
                }.isSuccess
                if (retried) return@withContext LibraryLinkResult.Moved

                Files.copy(source, target, StandardCopyOption.COPY_ATTRIBUTES)
                runCatching { Files.delete(source) }
                LibraryLinkResult.Copied
            } catch (e: Exception) {
                LibraryLinkResult.Failed(e.message ?: e::class.simpleName)
            }
        }

    override suspend fun writeText(targetPath: String, content: String): Boolean = withContext(Dispatchers.IO_) {
        try {
            val target: Path = Paths.get(targetPath)
            target.parent?.let { Files.createDirectories(it) }
            Files.write(
                target,
                content.toByteArray(Charsets.UTF_8),
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING,
            )
            true
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun ensureDirectory(path: String): Boolean = withContext(Dispatchers.IO_) {
        try {
            val dir: Path = Paths.get(path)
            Files.createDirectories(dir)
            Files.isDirectory(dir) && Files.isWritable(dir)
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun deleteFile(path: String): Boolean = withContext(Dispatchers.IO_) {
        try {
            val file: Path = Paths.get(path)
            Files.exists(file) && Files.deleteIfExists(file)
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun listFiles(directoryPath: String): List<String> = withContext(Dispatchers.IO_) {
        runCatching {
            val dir = Paths.get(directoryPath)
            if (!Files.isDirectory(dir)) emptyList()
            else Files.newDirectoryStream(dir).use { stream ->
                stream.mapNotNull { it.fileName?.toString() }
            }
        }.getOrDefault(emptyList())
    }

    private fun installFfmpegLogHandler() {
        // 下载模块自己也会装日志处理器, 装完就把这个覆盖掉了, 所以每次校验前都重新装一次,
        // 保证解码期间收到的 error 日志一定能进到 decodeErrorSink.
        runCatching {
            FFmpegKit.setLogHandler { msg ->
                val line = msg.line.trim()
                if (msg.isError && line.isNotEmpty()) {
                    logger.warn { "[FFmpeg] $line" }
                    decodeErrorSink?.invoke(line)
                }
            }
        }.onFailure { logger.warn(it) { "Cannot install ffmpeg log handler" } }
    }

    override suspend fun probeVideo(
        path: String,
        expectedExtension: String,
        expectedBytes: Long,
        deep: Boolean,
    ): VideoProbeResult = probeVideoSampled(path, expectedExtension, expectedBytes, deep, DEFAULT_VERIFY_SAMPLES)

    override suspend fun probeVideoSampled(
        path: String,
        expectedExtension: String,
        expectedBytes: Long,
        deep: Boolean,
        sampleCount: Int,
        onProgress: ((Float) -> Unit)?,
    ): VideoProbeResult = probeImpl(
        path, expectedExtension, expectedBytes,
        mode = if (deep) VerifyMode.FULL_DECODE else VerifyMode.SAMPLED,
        sampleCount = sampleCount,
        onProgress = onProgress,
    )

    override suspend fun probeVideoChecked(
        path: String,
        expectedExtension: String,
        expectedBytes: Long,
        mode: VerifyMode,
        sampleCount: Int,
        onProgress: ((Float) -> Unit)?,
        onLabel: ((String) -> Unit)?,
    ): VideoProbeResult =
        probeImpl(path, expectedExtension, expectedBytes, mode, sampleCount, onProgress, onLabel)

    private suspend fun probeImpl(
        path: String,
        expectedExtension: String,
        expectedBytes: Long,
        mode: VerifyMode,
        sampleCount: Int,
        onProgress: ((Float) -> Unit)?,
        onLabel: ((String) -> Unit)? = null,
    ): VideoProbeResult = withContext(Dispatchers.IO_) {
        try {
            val file: Path = Paths.get(path)
            if (!Files.exists(file)) {
                return@withContext VideoProbeResult(false, 0L, "文件不存在")
            }
            val size = Files.size(file)
            if (size < MIN_VIDEO_BYTES) {
                return@withContext VideoProbeResult(false, size, "文件过小 (${size / 1024} KB), 下载未完成")
            }
            // 与下载记录的总字节比对: ffmpeg 重封装只会略微改变体积, 明显偏小基本就是丢分片/被截断.
            if (expectedBytes > 0 && size < (expectedBytes * 9 / 10) - 64 * 1024) {
                val missing = (expectedBytes - size) / 1024 / 1024
                return@withContext VideoProbeResult(
                    false, size,
                    "文件只有 ${size / 1024 / 1024} MB, 比应有大小少约 $missing MB, 下载被截断",
                )
            }
            val head = readHead(file, 32)
            val ext = expectedExtension.lowercase()

            val containerFailure = when {
                head.size >= 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() &&
                        head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte() -> probeMatroska(file, size)

                // 之前这里取的是 4..12 共 8 个字节 ("ftypisom"), 和 4 个字符的类型名永远对不上,
                // 结果是所有 MP4 都没走 ISO BMFF 检查, 被截断的 MP4 直接被判成"校验通过".
                head.size >= 8 && String(head, 4, 4, Charsets.ISO_8859_1) in MP4_BOX_HEAD_TYPES ->
                    probeIsoBmff(file, size)

                head.size >= 4 && head[0] == 0x46.toByte() && head[1] == 0x4C.toByte() &&
                        head[2] == 0x56.toByte() -> probeFlv(file, size)

                head.isNotEmpty() && head[0] == 0x47.toByte() -> probeMpegTs(file, size)

                // 扩展名是 mp4/mov 的仍然按 ISO BMFF 检查: 有的文件首个 box 是别的类型,
                // 只要 box 结构能解析, 就能查出"声明的长度超过文件实际长度"这种截断.
                ext in MP4_EXTENSIONS -> probeIsoBmff(file, size)

                else -> probeUnknown(file, size, head, ext)
            }

            if (containerFailure != null) {
                return@withContext VideoProbeResult(false, size, containerFailure)
            }

            // 尾部整段为 0 是"预分配后被中断"的典型特征, 播放器会卡在读不到数据的那一段.
            if (isTailBlank(file, size)) {
                return@withContext VideoProbeResult(false, size, "文件尾部为空数据, 后段没有真正写入")
            }
            // 注意: 这里不要"顺便"先跑一遍结构扫描. 结构扫描要把整个文件读一遍,
            // 大文件上耗时几十秒, 用户选了"关键帧/整片解码"却只看到"结构扫描"在跑,
            // 会以为所有模式都变成了结构校验. 每种模式只做自己该做的事.
            decodeFailure(path, mode, sampleCount, onProgress, onLabel)?.let { reason ->
                return@withContext VideoProbeResult(false, size, reason)
            }
            VideoProbeResult(true, size)
        } catch (e: Exception) {
            VideoProbeResult(false, 0L, e.message ?: e::class.simpleName)
        }
    }

    /**
     * 用 ffmpeg 解码一遍, 只关心是否真的解码失败.
     *
     * 判定只看 **退出码**: 裁剪版 ffmpeg 的日志里有大量无害告警 (例如 mpeg4 编码器的
     * "too many threads/slices (3), reducing to 2"), 之前按日志级别判定会把好文件全判成坏的.
     * 真正的数据损坏在 `-err_detect explode` 下一定让 ffmpeg 以非 0 退出.
     *
     * 默认只解码"片尾一段": 常见的下载损坏是"前面能播, 后面卡住", 尾部 40 秒足够暴露问题,
     * 一集通常 1~2 秒出结果; 打开"深度校验"才整片解码.
     */
    private suspend fun decodeFailure(
        path: String,
        mode: VerifyMode,
        sampleCount: Int,
        onProgress: ((Float) -> Unit)?,
        onLabel: ((String) -> Unit)? = null,
    ): String? = decodeSlots.withPermit {
        val deep = mode == VerifyMode.FULL_DECODE
        val keyframe = mode == VerifyMode.KEYFRAME
        val copyOnly = mode == VerifyMode.FAST_SCAN
        installFfmpegLogHandler()
        val errors = java.util.Collections.synchronizedList(mutableListOf<String>())
        decodeErrorSink = { line ->
            if (BENIGN_DECODE_ERRORS.none { line.contains(it, ignoreCase = true) }) {
                if (errors.size < MAX_DECODE_ERRORS) errors.add(line)
            }
        }
        val count = sampleCount.coerceIn(1, MAX_VERIFY_SAMPLES)
        val duration = readDurationSeconds(path)
        val passes = buildDecodePasses(duration, count, deep = deep, copyOnly = copyOnly, keyframe = keyframe)
        val totalPasses = passes.size.coerceAtLeast(1)
        val modeName = when {
            copyOnly -> "结构扫描"
            keyframe -> "关键帧扫描"
            deep -> "整片解码"
            else -> "抽样解码"
        }
        var passNo = 0
        var temp: java.nio.file.Path? = null
        var seekUnsupported = false
        try {
            temp = try {
                java.nio.file.Files.createTempFile("animeko-verify-", ".ts")
            } catch (e: Exception) {
                logger.warn(e) { "Cannot create temp file for decode check" }
                null
            }
            val target = temp?.toString() ?: "-"
            onProgress?.invoke(0f)
            var failure: String? = null
            // 无法判定 (超时/当前 ffmpeg 不支持某参数/没有视频轨) 时按"通过"处理, 不能误判好文件
            var giveUp = false
            var completed = 0
            var passStartedAt = System.nanoTime()
            var passEstimateNanos = 1_500_000_000L
            coroutineScope {
                // 一段 ffmpeg 可能要跑十几秒到几分钟, 期间引擎不会给我们任何回调,
                // 于是进度条会一动不动. 这里按"上一段的实测耗时"估算当前段走了多少, 持续上报,
                // 这样进度条始终在动, 也能让用户看见"确实在干活".
                val ticker = launch {
                    while (true) {
                        delay(PROGRESS_TICK_MILLIS)
                        val elapsed = System.nanoTime() - passStartedAt
                        val expect = passEstimateNanos.coerceAtLeast(400_000_000L)
                        // 指数逼近: 开头涨得快, 之后越来越慢但一直在涨, 不会定格在某个数字上
                        val within = (1.0 - exp(-elapsed.toDouble() / (expect * 1.5))).coerceIn(0.0, 0.97)
                        val overall = ((completed + within) / totalPasses).toFloat()
                        onProgress?.invoke(overall.coerceIn(0f, 0.99f))
                    }
                }
                try {
                    outer@ for (pass in passes) {
                        // 整片解码可能跑很久, 每段之前检查一次取消, 用户点了"取消"能及时停下
                        currentCoroutineContext().ensureActive()
                        errors.clear()
                        passStartedAt = System.nanoTime()
                        // 让界面显示"关键帧扫描 4/32 · 第 12:00 处", 一眼能看出当前是哪种校验
                        passNo++
                        onLabel?.invoke("$modeName $passNo/$totalPasses · ${pass.label}")
                        val inputArgs =
                            if (pass.inputArgs.isEmpty() || seekUnsupported) emptyList() else pass.inputArgs
                        // 损坏文件可能让解码卡住, 给一个上限; 超时视为无法判定, 不误判成坏文件
                        val timeout = when {
                            copyOnly -> COPY_TIMEOUT_MILLIS
                            deep || seekUnsupported -> DECODE_TIMEOUT_MILLIS
                            keyframe -> KEYFRAME_TIMEOUT_MILLIS
                            else -> SAMPLE_TIMEOUT_MILLIS
                        }
                        // 不解码的全片扫描: remux 到 /dev/null, 只把每个包读一遍, 速度接近磁盘读取.
                        // mpegts 装不下的编码 (例如 AV1) 会报错, 这时换 matroska 再试一次.
                        val containers = if (copyOnly) listOf("mpegts", "matroska") else listOf("mpegts")
                        var ok = false
                        var exitCode = 0
                        for (container in containers) {
                            val tail = if (copyOnly) {
                                listOf("-c", "copy", "-an", "-sn", "-dn", "-f", container, "-y", "/dev/null")
                            } else {
                                listOf(
                                    "-frames:v", if (deep || keyframe || seekUnsupported) "100000000" else "900",
                                    "-vf", "scale=32:32",
                                    "-c:v", "mpeg4",
                                    // 多线程解码: 判定只看退出码/错误行, 不会再被 "too many threads/slices" 告警误伤
                                    "-threads", "0",
                                    "-qscale:v", "31",
                                    "-an", "-sn", "-dn",
                                    "-f", container,
                                    "-y", target,
                                )
                            }
                            val extraInput = if (keyframe) listOf("-skip_frame", "nokey") else emptyList()
                            val outcome = runFfmpegBounded(
                                listOf(
                                    "-hide_banner",
                                    "-nostdin",
                                    "-v", "error",
                                    // -xerror: 一出现解码错误就以非 0 退出. 没有它, 坏数据只会打印
                                    // "Invalid NAL unit size" 之类的日志而退出码仍是 0, 于是"坏文件被判成好的".
                                    "-xerror",
                                    "-err_detect", "explode",
                                    // 限制探测规模: 坏索引的长片否则会在开头分析很久, 表现为进度条卡住不动
                                    "-probesize", "8M",
                                    "-analyzeduration", "8M",
                                ) + extraInput + inputArgs + listOf("-i", path, "-map", "0:v:0") + tail,
                                timeout,
                            )
                            if (outcome.timedOut) {
                                logger.warn { "Decode check timed out for $path" }
                                giveUp = true
                                break@outer
                            }
                            ok = outcome.ok
                            exitCode = outcome.exitCode
                            if (!ok && !copyOnly) ok = isProbablyPlayable(errors)
                            if (ok && errors.isNotEmpty()) {
                                // 退出码 0 但日志里已有明确损坏特征时同样判坏.
                                // 典型例子: 文件被截断时只打印 "partial file"/"corrupt input packet", 退出码却是 0.
                                val patterns = if (copyOnly) STRUCTURE_CORRUPTION_PATTERNS else CORRUPTION_ERROR_PATTERNS
                                val corrupted = errors.any { line ->
                                    patterns.any { pattern -> line.contains(pattern, ignoreCase = true) }
                                }
                                if (corrupted) ok = false
                            }
                            if (ok) break
                            val text = errors.joinToString(" | ")
                            val muxUnsupported = text.contains("not supported", ignoreCase = true) ||
                                    text.contains("Could not write header", ignoreCase = true) ||
                                    text.contains("Could not find tag", ignoreCase = true) ||
                                    text.contains("Unsupported codec", ignoreCase = true)
                            if (!copyOnly || !muxUnsupported || container == containers.last()) break
                            errors.clear()
                        }
                        val first = errors.firstOrNull()?.take(160)
                        val joined = errors.joinToString(" | ")
                        // 环境/参数不支持导致的失败不能算文件损坏
                        val unavailable = joined.contains("Requested output format", ignoreCase = true) ||
                                joined.contains("Unknown encoder", ignoreCase = true) ||
                                joined.contains("Encoder not found", ignoreCase = true) ||
                                joined.contains("matches no streams", ignoreCase = true) ||
                                joined.contains("does not contain any stream", ignoreCase = true) ||
                                joined.contains("Option sseof not found", ignoreCase = true) ||
                                joined.contains("Option ss not found", ignoreCase = true) ||
                                joined.contains("Unrecognized option", ignoreCase = true)
                        if (unavailable) {
                            logger.warn { "Decode check unavailable for $path: ${first ?: "no video stream"}" }
                            giveUp = true
                            break@outer
                        }
                        if (!ok) {
                            // -sseof 在个别裁剪版里不可用: 记下来, 退化成整片解码, 别把好文件判坏
                            if (inputArgs.any { it.startsWith("-sseof") } &&
                                (joined.contains("sseof", ignoreCase = true) || joined.contains("Invalid", ignoreCase = true))
                            ) {
                                seekUnsupported = true
                                continue@outer
                            }
                            val reason = first ?: "这一段数据无法解码"
                            val where = if (deep) "整片" else pass.label
                            failure = "$where 解码失败 (ffmpeg 退出码 $exitCode): $reason"
                            break@outer
                        }
                        completed++
                        passEstimateNanos = (System.nanoTime() - passStartedAt).coerceAtLeast(150_000_000L)
                        onProgress?.invoke((completed.toFloat() / totalPasses).coerceIn(0f, 0.99f))
                    }
                } finally {
                    ticker.cancel()
                }
            }
            onProgress?.invoke(1f)
            if (giveUp) null else failure
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // 运行环境没有可用的 ffmpeg 时不要让校验把正常文件判坏
            logger.warn(e) { "Decode check is unavailable for $path" }
            null
        } finally {
            decodeErrorSink = null
            temp?.let { runCatching { java.nio.file.Files.deleteIfExists(it) } }
        }
    }

    /**
     * 在独立作用域里跑一次 ffmpeg, 只等 [timeoutMillis]; 调用方被取消时立即放弃等待.
     *
     * 返回 `timedOut = true` 表示"这一趟没结论", 由调用方按"无法判定"处理, 不能判文件坏.
     */
    private suspend fun runFfmpegBounded(args: List<String>, timeoutMillis: Long): FfmpegOutcome {
        val deferred = decodeScope.async {
            ffmpegKit.execute(args)
        }
        val result = try {
            kotlinx.coroutines.withTimeoutOrNull(timeoutMillis) { deferred.await() }
        } catch (e: CancellationException) {
            // 用户点了取消: 不再等这个 JNI 调用
            deferred.cancel()
            throw e
        }
        if (result == null) {
            deferred.cancel()
            return FfmpegOutcome(timedOut = true)
        }
        return FfmpegOutcome(ok = result.isSuccess, exitCode = result.exitCode)
    }

    /**
     * 退出码非 0 时再判一次: 只有"确实坏"才判坏.
     *
     * 裁剪版 ffmpeg 对某些合法流也会报无害告警 (切片数、PPS、时间戳), 这类不该算损坏;
     * 反过来, 真正损坏时日志里一定有 Invalid NAL / Error splitting the input / 解码错误 之类的明确信号.
     */
    private fun isProbablyPlayable(errors: List<String>): Boolean {
        if (errors.isEmpty()) return false
        val corrupted = errors.any { line ->
            CORRUPTION_ERROR_PATTERNS.any { pattern -> line.contains(pattern, ignoreCase = true) }
        }
        if (corrupted) return false
        return errors.all { line ->
            BENIGN_DECODE_ERRORS.any { pattern -> line.contains(pattern, ignoreCase = true) }
        }
    }

    private class FfmpegOutcome(
        val ok: Boolean = false,
        val exitCode: Int = -1,
        val timedOut: Boolean = false,
    )

    /**
     * 把一次校验拆成若干"段": 每段一次 ffmpeg, 段与段之间能报进度、能取消.
     *
     * - 全片扫描/整片解码: 沿时间轴每 [CHUNK_SECONDS] 秒一段
     * - 抽样: 沿时间轴均匀取 [count] 个点, 每点解码 3 秒
     * - 读不到时长 (少数老容器): 抽样退化为"开头 + 距片尾 N 秒", 整片退化为一段
     */
    private fun buildDecodePasses(
        duration: Double?,
        count: Int,
        deep: Boolean,
        copyOnly: Boolean,
        keyframe: Boolean = false,
    ): List<DecodePass> {
        if (copyOnly || deep || keyframe) {
            // 关键帧扫描只解 I 帧, 每段可以切得长一些, 段数少启动开销就小
            val chunk = if (keyframe) KEYFRAME_CHUNK_SECONDS else CHUNK_SECONDS
            if (duration != null && duration > chunk * 1.5) {
                return buildList {
                    var start = 0.0
                    while (start < duration - 1.0) {
                        val text = formatTimestamp(start)
                        add(
                            DecodePass(
                                label = when {
                                    copyOnly -> "第 $text 处"
                                    keyframe -> "关键帧扫到 $text"
                                    else -> "解码到第 $text 处"
                                },
                                inputArgs = listOf(
                                    "-ss", formatSeconds(start),
                                    "-t", formatSeconds(minOf(chunk + 2.0, duration - start)),
                                ),
                            ),
                        )
                        start += chunk
                        if (size >= MAX_PASSES) return@buildList
                    }
                }
            }
            return listOf(
                DecodePass(
                    when {
                        copyOnly -> "整片"
                        keyframe -> "整片关键帧"
                        else -> "整片解码"
                    },
                    emptyList(),
                ),
            )
        }
        return buildList {
            if (duration != null && duration > 10.0) {
                for (index in 0 until count) {
                    val slot = duration / count
                    val jitter = 0.15 + Random.nextDouble() * 0.7
                    val position = (slot * index + slot * jitter).coerceIn(0.0, duration - 3.0)
                    val text = formatTimestamp(position)
                    add(
                        DecodePass(
                            label = "第 $text 处 (${index + 1}/$count)",
                            inputArgs = listOf("-ss", formatSeconds(position), "-t", "3"),
                        ),
                    )
                }
            } else {
                add(DecodePass("开头", listOf("-ss", "2", "-t", "3")))
                val picked = SAMPLE_OFFSETS_SECONDS
                    .shuffled(Random)
                    .take((count - 1).coerceAtLeast(1))
                    .sorted()
                for (seconds in picked) {
                    add(
                        DecodePass(
                            label = "距片尾约 $seconds 秒",
                            inputArgs = listOf("-sseof", "-$seconds", "-t", "3"),
                        ),
                    )
                }
            }
        }
    }

    /**
     * 读取视频时长 (秒). 只处理 MP4/MOV (moov/mvhd), 读不到返回 `null`, 由调用方退化处理.
     *
     * 有了时长才能沿整条时间轴均匀抽样; 抽样点落在"某处数据坏"的位置才抓得到.
     */
    private fun readDurationSeconds(path: String): Double? =
        readIsoBmffDurationSeconds(path) ?: readMatroskaDurationSeconds(path)

    /**
     * MKV/WebM: 在文件头附近找 `Segment > Info`, 读 `TimecodeScale` 与 `Duration`.
     *
     * 有了时长, 抽样点才能沿整条时间轴铺开 (否则只能抽片尾几处), 整片校验才能按段切分.
     */
    private fun readMatroskaDurationSeconds(path: String): Double? {
        return try {
        java.io.RandomAccessFile(path, "r").use { raf ->
            val readSize = minOf(raf.length(), 8L * 1024 * 1024).toInt()
            if (readSize <= 16) return null
            val buffer = ByteArray(readSize)
            raf.seek(0)
            raf.readFully(buffer)
            var position = 0
            var timecodeScale = 1_000_000L
            var duration: Double? = null
            // 顺序扫描顶层 EBML 元素, 遇到 Info 就解出 TimecodeScale / Duration
            while (position + 4 < buffer.size) {
                val idLength = vintLength(buffer, position) ?: break
                val id = readRawId(buffer, position, idLength)
                val sizeLength = vintLength(buffer, position + idLength) ?: break
                val size = readVintValue(buffer, position + idLength, sizeLength)
                val bodyStart = position + idLength + sizeLength
                val idText = id.toInt()
                if (idText == EBML_ID_SEGMENT) {
                    position = bodyStart
                    continue
                }
                if (idText == EBML_ID_INFO) {
                    var inner = bodyStart
                    val innerEnd = if (size > 0) minOf(bodyStart + size.toInt(), buffer.size) else buffer.size
                    while (inner + 4 < innerEnd) {
                        val innerIdLength = vintLength(buffer, inner) ?: break
                        val innerId = readRawId(buffer, inner, innerIdLength).toInt()
                        val innerSizeLength = vintLength(buffer, inner + innerIdLength) ?: break
                        val innerSize = readVintValue(buffer, inner + innerIdLength, innerSizeLength)
                        val innerBody = inner + innerIdLength + innerSizeLength
                        when (innerId) {
                            EBML_ID_TIMECODE_SCALE -> {
                                var value = 0L
                                for (i in 0 until innerSize.toInt().coerceAtMost(8)) {
                                    value = (value shl 8) or (buffer[innerBody + i].toLong() and 0xFF)
                                }
                                if (value > 0) timecodeScale = value
                            }

                            EBML_ID_DURATION -> {
                                duration = when (innerSize.toInt()) {
                                    4 -> java.lang.Float.intBitsToFloat(readIntBigEndian(buffer, innerBody)).toDouble()
                                    8 -> java.lang.Double.longBitsToDouble(readLongBigEndian(buffer, innerBody))
                                    else -> null
                                }
                            }
                        }
                        if (innerId == EBML_ID_DURATION) break
                        if (innerSize <= 0) break
                        inner = innerBody + innerSize.toInt()
                    }
                    if (duration != null) break
                }
                if (size <= 0) break
                position = bodyStart + size.toInt()
                if (position <= bodyStart) break
            }
            duration?.let { it * timecodeScale / 1_000_000_000.0 }?.takeIf { it > 1.0 }
        }
        } catch (e: Exception) {
            null
        }
    }

    /** EBML 变长整数的长度 (含标志位), 非法返回 `null`. */
    private fun vintLength(buffer: ByteArray, offset: Int): Int? {
        if (offset >= buffer.size) return null
        val first = buffer[offset].toInt() and 0xFF
        if (first == 0) return null
        for (bit in 7 downTo 1) {
            if (first and (1 shl bit) != 0) return 9 - bit
        }
        return 1
    }

    /** EBML 元素 ID 是原样字节, 不能剥掉标志位 (例如 Segment 就是 0x18538067). */
    private fun readRawId(buffer: ByteArray, offset: Int, length: Int): Long {
        if (length <= 0 || offset + length > buffer.size) return 0L
        var value = 0L
        for (i in 0 until length) {
            value = (value shl 8) or (buffer[offset + i].toLong() and 0xFF)
        }
        return value
    }

    private fun readVintValue(buffer: ByteArray, offset: Int, length: Int): Long {
        if (length <= 0 || offset + length > buffer.size) return 0L
        var value = (buffer[offset].toLong() and 0xFF) and ((1L shl (8 - length)) - 1)
        for (i in 1 until length) {
            value = (value shl 8) or (buffer[offset + i].toLong() and 0xFF)
        }
        return value
    }

    private fun readIntBigEndian(buffer: ByteArray, offset: Int): Int =
        ((buffer[offset].toInt() and 0xFF) shl 24) or
                ((buffer[offset + 1].toInt() and 0xFF) shl 16) or
                ((buffer[offset + 2].toInt() and 0xFF) shl 8) or
                (buffer[offset + 3].toInt() and 0xFF)

    private fun readLongBigEndian(buffer: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 8) {
            value = (value shl 8) or (buffer[offset + i].toLong() and 0xFF)
        }
        return value
    }

    private fun readIsoBmffDurationSeconds(path: String): Double? = try {
        java.io.RandomAccessFile(path, "r").use { raf ->
            val fileLength = raf.length()
            var position = 0L
            while (position + 8 <= fileLength) {
                raf.seek(position)
                val size = raf.readInt().toLong() and 0xFFFFFFFFL
                val type = ByteArray(4).also { raf.readFully(it) }.toString(Charsets.ISO_8859_1)
                val boxSize = when {
                    size == 1L -> {
                        raf.readLong()
                    }

                    size == 0L -> fileLength - position
                    else -> size
                }
                if (boxSize < 8) return null
                if (type == "moov") {
                    return readMvhdDuration(raf, position + 8, position + boxSize)
                }
                position += boxSize
            }
            null
        }
    } catch (e: Exception) {
        null
    }

    /** 在 moov 里找 mvhd, 取 timescale 与 duration. */
    private fun readMvhdDuration(raf: java.io.RandomAccessFile, from: Long, to: Long): Double? {
        var position = from
        while (position + 8 <= to) {
            raf.seek(position)
            val size = raf.readInt().toLong() and 0xFFFFFFFFL
            val type = ByteArray(4).also { raf.readFully(it) }.toString(Charsets.ISO_8859_1)
            if (size < 8) return null
            if (type == "mvhd") {
                raf.seek(position + 8)
                val version = raf.readUnsignedByte()
                raf.skipBytes(3)
                if (version == 1) {
                    raf.skipBytes(16)
                    val timescale = raf.readInt().toLong() and 0xFFFFFFFFL
                    val duration = raf.readLong()
                    if (timescale <= 0) return null
                    return duration.toDouble() / timescale
                } else {
                    raf.skipBytes(8)
                    val timescale = raf.readInt().toLong() and 0xFFFFFFFFL
                    val duration = raf.readInt().toLong() and 0xFFFFFFFFL
                    if (timescale <= 0) return null
                    return duration.toDouble() / timescale
                }
            }
            position += size
        }
        return null
    }

    /**
     * ISO BMFF (mp4 / mov / m4v): 逐个读顶层 box, 声明的长度必须与实际文件长度吻合.
     *
     * 下载被截断的文件几乎一定会在这里露馅: 最后一个 box 声明的大小远超剩余字节, 或者尾部残留无法解析的碎片.
     */
    private fun probeIsoBmff(file: Path, size: Long): String? =
        java.io.RandomAccessFile(file.toFile(), "r").use { raf ->
            var pos = 0L
            var hasMoov = false
            var hasMdat = false
            var moovOffset = -1L
            var moovSize = 0L
            var boxes = 0
            val header = ByteArray(16)
            while (pos + 8 <= size) {
                raf.seek(pos)
                val read = raf.read(header)
                if (read < 8) return "MP4 在偏移 $pos 处被截断"
                var boxSize = readUInt32(header, 0)
                val type = String(header, 4, 4, Charsets.ISO_8859_1)
                var headerSize = 8L
                if (boxSize == 1L) {
                    if (read < 16) return "MP4 的 `$type` box 头被截断"
                    boxSize = readUInt64(header, 8)
                    headerSize = 16L
                } else if (boxSize == 0L) {
                    boxSize = size - pos
                }
                if (boxSize < headerSize) return "MP4 的 `$type` box 尺寸非法 ($boxSize)"
                if (type == "moov") {
                    hasMoov = true
                    moovOffset = pos + headerSize
                    moovSize = boxSize - headerSize
                }
                if (type == "mdat") hasMdat = true
                val next = pos + boxSize
                if (next > size) {
                    return "MP4 的 `$type` box 声明 $boxSize 字节, 但文件只剩 ${size - pos} 字节, 文件被截断"
                }
                boxes++
                if (boxes > 200_000) return null
                pos = next
            }
            if (size - pos > 8) return "MP4 尾部有 ${size - pos} 字节无法解析的数据, 文件不完整"
            if (!hasMoov) return "MP4 缺少 moov 索引, 无法定位音视频数据"
            if (!hasMdat) return "MP4 缺少 mdat 媒体数据段"
            probeMoov(raf, moovOffset, moovSize)
        }

    /**
     * 读 moov 里的轨道数与时长. 没有轨道、或时长为 0 的 mp4 播放器会直接报错.
     */
    private fun probeMoov(raf: java.io.RandomAccessFile, offset: Long, boxSize: Long): String? {
        if (offset < 0 || boxSize <= 0 || boxSize > 64L * 1024 * 1024) return null
        val content = ByteArray(boxSize.toInt())
        raf.seek(offset)
        val read = raf.read(content)
        if (read <= 0) return "MP4 的 moov 索引读取失败"
        val data = if (read == content.size) content else content.copyOf(read)

        val trackCount = countOccurrences(data, "trak")
        if (trackCount == 0) return "MP4 里没有任何轨道 (trak), 播放器无内容可放"

        val mvhd = indexOf(data, "mvhd".toByteArray(Charsets.ISO_8859_1))
            ?: return null // 少数容器用 mdhd 描述时长, 不阻断
        val versionOffset = mvhd + 4
        if (versionOffset + 1 > data.size) return null
        val version = data[versionOffset].toInt()
        val duration: Long = if (version == 1) {
            if (versionOffset + 32 > data.size) return null
            readUInt64(data, versionOffset + 24)
        } else {
            if (versionOffset + 16 > data.size) return null
            readUInt32(data, versionOffset + 12)
        }
        if (duration <= 0L) return "MP4 的时长为 0, 说明音视频数据没有真正写入"
        return null
    }

    private fun countOccurrences(haystack: ByteArray, needle: String): Int {
        val bytes = needle.toByteArray(Charsets.ISO_8859_1)
        var count = 0
        var i = 0
        while (i <= haystack.size - bytes.size) {
            var match = true
            for (j in bytes.indices) {
                if (haystack[i + j] != bytes[j]) {
                    match = false
                    break
                }
            }
            if (match) {
                count++
                i += bytes.size
            } else {
                i++
            }
        }
        return count
    }

    /**
     * Matroska / WebM: 校验 EBML 头与 `Segment` 元素声明的大小.
     */
    private fun probeMatroska(file: Path, size: Long): String? =
        java.io.RandomAccessFile(file.toFile(), "r").use { raf ->
            val bufferSize = minOf(size, 64L * 1024).toInt()
            val buffer = ByteArray(bufferSize)
            raf.seek(0)
            raf.readFully(buffer)
            // Segment 元素 ID: 18 53 80 67
            val segmentIndex = indexOf(buffer, byteArrayOf(0x18, 0x53, 0x80.toByte(), 0x67))
                ?: return "MKV 缺少 Segment 元素, 文件头即不完整"
            var offset = segmentIndex + 4
            if (offset >= buffer.size) return null
            val first = buffer[offset].toInt() and 0xFF
            if (first == 0) return "MKV 的 Segment 长度字段非法"
            var length = 0L
            var lengthBytes = 0
            for (bit in 7 downTo 0) {
                if (first and (1 shl bit) != 0) {
                    lengthBytes = 8 - bit
                    length = (first and ((1 shl bit) - 1)).toLong()
                    break
                }
            }
            if (lengthBytes == 0 || offset + lengthBytes > buffer.size) return null
            for (i in 1 until lengthBytes) {
                length = (length shl 8) or (buffer[offset + i].toLong() and 0xFF)
            }
            // 全 1 表示未知长度 (直播流常见), 无法据此判断
            if (lengthBytes < 8 && length > 0) {
                val declaredEnd = segmentIndex.toLong() + 4 + lengthBytes + length
                if (declaredEnd > size + 1) {
                    return "MKV 的 Segment 声明到 $declaredEnd 字节, 但文件只有 $size 字节, 文件被截断"
                }
            }
            null
        }

    /**
     * MPEG-TS: 188 字节定长包, 逐包检查同步字节; 长度必须是包长整数倍.
     */
    private fun probeMpegTs(file: Path, size: Long): String? {
        val packetSizes = longArrayOf(188L, 192L)
        var lastReason = "TS 文件不是以 188 字节包对齐, 结尾可能不完整"
        for (packetSize in packetSizes) {
            if (size % packetSize != 0L) continue
            val headerOffset = if (packetSize == 192L) 4L else 0L
            val broken = java.io.RandomAccessFile(file.toFile(), "r").use { raf ->
                val packetsPerSample = 16
                val sampleBytes = (packetSize * packetsPerSample).toInt()
                val starts = longArrayOf(
                    0L,
                    size / 4 / packetSize * packetSize,
                    size / 2 / packetSize * packetSize,
                    size * 3 / 4 / packetSize * packetSize,
                    (size - packetSize * packetsPerSample).coerceAtLeast(0L) / packetSize * packetSize,
                )
                val buffer = ByteArray(sampleBytes)
                for (start in starts) {
                    raf.seek(start + headerOffset)
                    val read = raf.read(buffer)
                    var index = 0L
                    while (index + packetSize <= read.toLong()) {
                        if (buffer[index.toInt()] != 0x47.toByte()) {
                            return@use "TS 在偏移 ${start + index} 处丢失同步字节, 数据损坏"
                        }
                        index += packetSize
                    }
                }
                null
            }
            if (broken == null) return null
            lastReason = broken
        }
        return lastReason
    }

    private fun probeFlv(file: Path, size: Long): String? {
        if (size < 13) return "FLV 文件过短"
        val head = readHead(file, 13)
        if (head[0] != 0x46.toByte() || head[1] != 0x4C.toByte() || head[2] != 0x56.toByte()) return "FLV 头非法"
        // FLV 头部之后是 PreviousTagSize0, 正常应能读到末尾的 PreviousTagSize
        val tail = readTail(file, 4)
        if (tail.size < 4) return "FLV 尾部被截断"
        return null
    }

    private fun probeUnknown(file: Path, size: Long, head: ByteArray, ext: String): String? {
        // 无法识别容器时, 用"是否大段为 0"和体积做最后判断, 不轻易否定用户的文件
        val zeroRatio = zeroRatioOfHead(head)
        if (zeroRatio > 0.98) return "文件开头就是空数据, 不是有效的视频"
        if (size < 8L * 1024 * 1024) {
            return "无法识别的视频容器 (扩展名 .$ext), 且体积偏小"
        }
        return null
    }

    private fun zeroRatioOfHead(head: ByteArray): Double {
        if (head.isEmpty()) return 0.0
        return head.count { it == 0.toByte() }.toDouble() / head.size
    }

    /** 尾部 512 KB 全为 0 时, 认为是预分配未写入. */
    private fun isTailBlank(file: Path, size: Long): Boolean {
        if (size < 4L * 1024 * 1024) return false
        val tailLength = minOf(512L * 1024, size / 4).toInt()
        val tail = readTail(file, tailLength.toLong())
        if (tail.size < 64) return false
        return tail.count { it == 0.toByte() } == tail.size
    }

    private fun readUInt32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFF) shl 24) or
                ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
                ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
                (bytes[offset + 3].toLong() and 0xFF)

    private fun readUInt64(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 8) {
            value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        }
        return value
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int? {
        if (needle.size > haystack.size) return null
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return null
    }

    private fun readHead(file: Path, length: Int): ByteArray =
        Files.newInputStream(file).use { input ->
            val buffer = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = input.read(buffer, read, length - read)
                if (n <= 0) break
                read += n
            }
            buffer.copyOf(read)
        }

    private fun readTail(file: Path, length: Long): ByteArray =
        java.io.RandomAccessFile(file.toFile(), "r").use { raf ->
            val size = raf.length()
            val start = (size - length).coerceAtLeast(0L)
            val buffer = ByteArray((size - start).toInt())
            raf.seek(start)
            raf.readFully(buffer)
            buffer
        }
}

actual fun createLibraryFileLinker(): LibraryFileLinker = JvmLibraryFileLinker()

/** 单次解码校验里最多保留几条错误, 用于提示. */
private const val MAX_DECODE_ERRORS = 20
private const val DEFAULT_VERIFY_SAMPLES = 5
private const val MAX_VERIFY_SAMPLES = 24

private fun formatSeconds(value: Double): String = ((value * 10).toLong() / 10.0).toString()

private fun formatTimestamp(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** 抽样点: 距片尾的秒数. 覆盖后段与中段, 坏点通常在下载的后半部分. */
private val SAMPLE_OFFSETS_SECONDS = listOf(4, 12, 25, 45, 80, 120, 200, 300, 420, 600)

private class DecodePass(val label: String, val inputArgs: List<String>)

/** 单次解码校验的最长耗时. 超时当作"无法判定", 不判坏. */
private const val DECODE_TIMEOUT_MILLIS = 20L * 60 * 1000

/**
 * 解码级日志里常见但无害的条目: 它们是流本身的信息缺失, 播放器能自行处理, 不算文件损坏.
 */
private val BENIGN_DECODE_ERRORS = listOf(
    "too many threads/slices",
    "reducing to",
    "threads/slices",
    "non-existing PPS",
    "no frame!",
    "non monotonically increasing dts",
    "Last message repeated",
    "co located POCs unavailable",
    "Application provided invalid",
)

private const val MIN_VIDEO_BYTES = 1024L * 1024L
private const val FAST_DECODE_TIMEOUT_MILLIS = 3L * 60 * 1000

/** 不解码的全片扫描: 只读包, 10 分钟足够扫完几 GB. */
private const val COPY_TIMEOUT_MILLIS = 10L * 60 * 1000

/** 整片解码/扫描时每段覆盖的秒数: 越小进度越细, 但每段 ffmpeg 启动开销越多. */
private const val CHUNK_SECONDS = 45.0

/**
 * 明确的"数据坏了"日志特征. 这些一律判坏, 哪怕退出码是 0.
 *
 * 实测: 把 mp4 中段挖空/写入随机数据后, 解码器会输出 "Invalid NAL unit size"、
 * "Error splitting the input into NAL units"、"Invalid level prefix" 等, 而播放器正是在这些位置卡住/花屏.
 */
private val CORRUPTION_ERROR_PATTERNS = listOf(
    "Invalid NAL unit size",
    "Error splitting the input into NAL units",
    "Invalid level prefix",
    "out of range",
    "error while decoding",
    "Error while decoding",
    "Invalid data found",
    "moov atom not found",
    "Decode error",
    "Invalid frame size",
    "concealing",  // 报"concealing errors"说明已经丢帧了
    "corrupt",
    "Truncating packet",
    "Invalid packet",
    // 实测: 文件被截断时 ffmpeg 只报这两句, 退出码仍是 0
    "partial file",
    "corrupt input packet",
    "Truncated",
)

/** 只读包的结构扫描里, 能确定"文件不完整/数据坏了"的日志特征. */
private val STRUCTURE_CORRUPTION_PATTERNS = listOf(
    "partial file",
    "corrupt input packet",
    "Truncated",
    "Invalid data found",
    "moov atom not found",
)

/** 关键帧扫描每段覆盖的秒数. 只解 I 帧, 段切长一点能少几次进程启动. */
private const val KEYFRAME_CHUNK_SECONDS = 180.0

/** 关键帧扫描单段的超时. 只解 I 帧, 一段几分钟的片段通常十几秒内完成. */
private const val KEYFRAME_TIMEOUT_MILLIS = 6L * 60 * 1000

/** 同时进行的解码校验数上限. */
private const val MAX_PARALLEL_DECODES = 2

/** 单段抽样解码的超时. 一段只有 3 秒画面, 90 秒还没跑完基本就是引擎卡住了. */
private const val SAMPLE_TIMEOUT_MILLIS = 90L * 1000

/** 进度心跳间隔: 段内没有真实进度时, 靠它让进度条持续前进. */
private const val PROGRESS_TICK_MILLIS = 350L

/** 分段校验最多切多少段, 防止超长片切出几千段. */
private const val MAX_PASSES = 400

private val logger = logger<JvmLibraryFileLinker>()

/** mp4 / mov 等 ISO BMFF 容器的常见首个 box 类型. */
private const val EBML_ID_SEGMENT = 0x18538067
private const val EBML_ID_INFO = 0x1549A966
private const val EBML_ID_TIMECODE_SCALE = 0x2AD7B1
private const val EBML_ID_DURATION = 0x4489

private val MP4_BOX_HEAD_TYPES = setOf("ftyp", "moov", "mdat", "free", "skip", "wide", "pdin")

/** 这些扩展名按 ISO BMFF (mp4/mov) 结构检查. */
private val MP4_EXTENSIONS = setOf("mp4", "mov", "m4v", "m4a", "3gp", "3g2")
