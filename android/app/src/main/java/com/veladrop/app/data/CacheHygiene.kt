package com.veladrop.app.data

import java.io.File

data class CachePruneStats(
    val dropStageDeleted: Int = 0,
    val partialDeleted: Int = 0,
    val clipSyncDeleted: Int = 0,
    val apkInstallDeleted: Int = 0,
)

/**
 * Pure JVM-testable cache hygiene helper preventing unbounded cache growth in:
 * - cacheDir/drop_stage (immediate cleanup post-beam + >5 min startup prune)
 * - cacheDir/vela-partial (>24 h stale chunked partials)
 * - cacheDir/clip_sync (keep at most 10 most recent clipboard sync images)
 */
object CacheHygiene {
    const val DROP_STAGE_DIR = "drop_stage"
    const val PARTIAL_DIR = "vela-partial"
    const val CLIP_SYNC_DIR = "clip_sync"
    const val APK_INSTALL_DIR = "apk_install"

    const val DROP_STAGE_MAX_AGE_MS = 5L * 60L * 1000L
    const val PARTIAL_MAX_AGE_MS = 24L * 60L * 60L * 1000L
    const val APK_INSTALL_MAX_AGE_MS = 60L * 60L * 1000L
    const val CLIP_SYNC_MAX_FILES = 10

    fun cleanupStagedDropFiles(cacheDir: File, files: List<File>): Int {
        if (files.isEmpty()) return 0
        val stageRoot = runCatching { File(cacheDir, DROP_STAGE_DIR).canonicalFile }.getOrNull() ?: return 0
        val rootPrefix = stageRoot.path + File.separator
        var deleted = 0
        val candidateParents = LinkedHashSet<File>()

        for (file in files) {
            val canonical = runCatching { file.canonicalFile }.getOrNull() ?: continue
            if (!canonical.path.startsWith(rootPrefix)) continue
            canonical.parentFile?.let { parent ->
                if (parent != stageRoot && parent.path.startsWith(rootPrefix)) {
                    candidateParents += parent
                }
            }
            if (canonical.exists() && runCatching { canonical.delete() }.getOrDefault(false)) {
                deleted++
            }
        }

        for (parent in candidateParents) {
            if (parent.exists() && parent.isDirectory) {
                val remaining = parent.listFiles()
                if (remaining == null || remaining.isEmpty()) {
                    runCatching { parent.delete() }
                }
            }
        }
        return deleted
    }

    fun pruneStartupCache(cacheDir: File, nowMs: Long = System.currentTimeMillis()): CachePruneStats {
        var dropDeleted = 0
        var partialDeleted = 0
        var clipDeleted = 0

        val stageDir = File(cacheDir, DROP_STAGE_DIR)
        if (stageDir.exists()) {
            val cutoff = nowMs - DROP_STAGE_MAX_AGE_MS
            stageDir.listFiles()?.forEach { child ->
                if (child.lastModified() < cutoff) {
                    if (runCatching { child.deleteRecursively() }.getOrDefault(false)) {
                        dropDeleted++
                    }
                }
            }
        }

        val partialDir = File(cacheDir, PARTIAL_DIR)
        if (partialDir.exists()) {
            val cutoff = nowMs - PARTIAL_MAX_AGE_MS
            partialDir.listFiles()?.forEach { child ->
                if (child.lastModified() < cutoff) {
                    if (runCatching { child.deleteRecursively() }.getOrDefault(false)) {
                        partialDeleted++
                    }
                }
            }
        }

        val clipDir = File(cacheDir, CLIP_SYNC_DIR)
        if (clipDir.exists()) {
            val files = clipDir.listFiles()?.filter { it.isFile }
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()
            if (files.size > CLIP_SYNC_MAX_FILES) {
                for (oldFile in files.drop(CLIP_SYNC_MAX_FILES)) {
                    if (runCatching { oldFile.delete() }.getOrDefault(false)) {
                        clipDeleted++
                    }
                }
            }
        }

        var apkDeleted = 0
        val apkDir = File(cacheDir, APK_INSTALL_DIR)
        if (apkDir.exists()) {
            val cutoff = nowMs - APK_INSTALL_MAX_AGE_MS
            apkDir.listFiles()?.forEach { child ->
                if (child.lastModified() < cutoff) {
                    if (runCatching { child.deleteRecursively() }.getOrDefault(false)) {
                        apkDeleted++
                    }
                }
            }
        }

        return CachePruneStats(
            dropStageDeleted = dropDeleted,
            partialDeleted = partialDeleted,
            clipSyncDeleted = clipDeleted,
            apkInstallDeleted = apkDeleted,
        )
    }
}
