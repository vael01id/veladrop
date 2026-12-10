package com.veladrop.app.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import com.veladrop.app.net.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal class QuickMediaStoreLoader(
    private val context: Context,
) {
    internal suspend fun loadQuickBeamItems(clipboardText: String?, dropDirPath: String): List<QuickBeamItem> =
        withContext(Dispatchers.IO) {
            val result = mutableListOf<QuickBeamItem>()
            if (!clipboardText.isNullOrBlank()) {
                result += QuickBeamItem(
                    id = "clip_${clipboardText.hashCode()}",
                    label = "Clipboard",
                    subtitle = clipboardText.trim().replace('\n', ' ').take(44),
                    kind = "clipboard",
                    text = clipboardText,
                    mime = "text/plain",
                    sizeBytes = clipboardText.toByteArray().size.toLong(),
                )
            }

            runCatching {
                val nowSec = System.currentTimeMillis() / 1000L
                val pathColName = VelaRepository.mediaStorePathColumn()
                val projection = arrayOf(
                    MediaStore.Images.Media._ID,
                    MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.SIZE,
                    MediaStore.Images.Media.MIME_TYPE,
                    MediaStore.Images.Media.DATE_ADDED,
                    pathColName,
                )
                val selection = VelaRepository.buildVisibleSelection(extraClauses = listOf("${MediaStore.MediaColumns.DATE_ADDED} <= ?"))
                val selectionArgs = arrayOf((nowSec + VelaRepository.FUTURE_SKEW_GRACE_SEC).toString())
                val sort = VelaRepository.buildMediaStoreSortOrder()
                val imgItems = mutableListOf<QuickBeamItem>()
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    sort,
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                    val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                    val addedCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
                    val relCol = cursor.getColumnIndex(pathColName)
                    while (cursor.moveToNext() && imgItems.size < 12) {
                        val id = cursor.getLong(idCol)
                        val name = cursor.getString(nameCol) ?: "IMG_$id.jpg"
                        val size = cursor.getLong(sizeCol)
                        val relPath = if (relCol >= 0) cursor.getString(relCol).orEmpty() else ""
                        if (!VelaRepository.isVisibleQuickBeamMedia(name, relPath, size, isTrashed = 0, isPending = 0)) continue
                        val mime = cursor.getString(mimeCol) ?: "image/jpeg"
                        val addedSec = VelaRepository.normalizeMediaTimestampSec(
                            raw = if (addedCol >= 0) cursor.getLong(addedCol) else 0L,
                            nowSec = nowSec,
                        )
                        val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
                        imgItems += QuickBeamItem(
                            id = "img_$id",
                            label = name,
                            subtitle = NetworkUtils.formatBytes(size),
                            kind = "image",
                            uri = uri,
                            mime = mime,
                            sizeBytes = size,
                            mediaId = id,
                            dateAddedSec = addedSec,
                        )
                    }
                }
                result += VelaRepository.sortQuickBeamMedia(imgItems)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching {
                    val dlProj = arrayOf(
                        MediaStore.Downloads._ID,
                        MediaStore.Downloads.DISPLAY_NAME,
                        MediaStore.Downloads.SIZE,
                        MediaStore.Downloads.MIME_TYPE,
                    )
                    context.contentResolver.query(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        dlProj,
                        null,
                        null,
                        "${MediaStore.Downloads.DATE_MODIFIED} DESC",
                    )?.use { cursor ->
                        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                        val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                        val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                        val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.MIME_TYPE)
                        var count = 0
                        while (cursor.moveToNext() && count < 8) {
                            val id = cursor.getLong(idCol)
                            val name = cursor.getString(nameCol) ?: continue
                            val size = cursor.getLong(sizeCol)
                            val mime = cursor.getString(mimeCol) ?: NetworkUtils.guessMimeFromName(name)
                            val uri = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id.toString())
                            result += QuickBeamItem(
                                id = "dl_$id",
                                label = name,
                                subtitle = NetworkUtils.formatBytes(size),
                                kind = if (mime.startsWith("image/")) "image" else "file",
                                uri = uri,
                                mime = mime,
                                sizeBytes = size,
                            )
                            count++
                        }
                    }
                }
            }

            val dirs = listOf(File(dropDirPath), File("/storage/emulated/0/Download"))
            val files = dirs.flatMap { dir ->
                runCatching { dir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") } ?: emptyList() }
                    .getOrDefault(emptyList())
            }.sortedByDescending { it.lastModified() }.take(8)

            for (f in files) {
                val mime = NetworkUtils.guessMimeFromName(f.name)
                result += QuickBeamItem(
                    id = "file_${f.absolutePath.hashCode()}",
                    label = f.name,
                    subtitle = NetworkUtils.formatBytes(f.length()),
                    kind = if (mime.startsWith("image/")) "image" else "file",
                    file = f,
                    uri = Uri.fromFile(f),
                    mime = mime,
                    sizeBytes = f.length(),
                )
            }
            result
        }

    internal suspend fun loadMediaAlbums(): List<MediaAlbumBucket> = withContext(Dispatchers.IO) {
        val nowSec = System.currentTimeMillis() / 1000L
        val rawEntries = ArrayList<Pair<String, Long>>(128)
        val uris = listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
        )
        val pathColName = VelaRepository.mediaStorePathColumn()
        val projection = arrayOf(
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DISPLAY_NAME,
            pathColName,
            MediaStore.MediaColumns.SIZE,
        )
        val baseSelection = VelaRepository.buildVisibleSelection()
        val sortOrder = VelaRepository.buildMediaStoreSortOrder()
        for (uri in uris) {
            runCatching {
                context.contentResolver.query(
                    uri,
                    projection,
                    baseSelection,
                    null,
                    sortOrder,
                )?.use { cursor ->
                    val bucketCol = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                    val dateCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                    val nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    val relCol = cursor.getColumnIndex(pathColName)
                    val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    if (bucketCol < 0) return@use
                    while (cursor.moveToNext()) {
                        val b = cursor.getString(bucketCol)?.trim().orEmpty()
                        if (b.isEmpty() || b.startsWith(".")) continue
                        val name = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else ""
                        val relPath = if (relCol >= 0) cursor.getString(relCol).orEmpty() else ""
                        val size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 1L
                        if (!VelaRepository.isVisibleQuickBeamMedia(name, relPath, size, isTrashed = 0, isPending = 0)) continue
                        val addedSec = VelaRepository.normalizeMediaTimestampSec(
                            raw = if (dateCol >= 0) cursor.getLong(dateCol) else 0L,
                            nowSec = nowSec,
                        )
                        rawEntries += b to addedSec
                    }
                }
            }
        }
        VelaRepository.aggregateAndSortAlbums(rawEntries)
    }

    internal suspend fun loadQuickGalleryPage(
        clipboardText: String? = null,
        filterKind: MediaFilterKind,
        bucketName: String? = null,
        offset: Int = 0,
        pageSize: Int = VelaRepository.GALLERY_PAGE_SIZE,
    ): QuickGalleryPage = withContext(Dispatchers.IO) {
        val safeOffset = offset.coerceAtLeast(0)
        val safePage = pageSize.coerceIn(1, 200)
        val bucketFilter = if (filterKind == MediaFilterKind.ALBUM) bucketName?.trim()?.takeIf { it.isNotEmpty() } else null

        val pageMedia: List<QuickBeamItem>
        val hasMore: Boolean

        when (filterKind) {
            MediaFilterKind.PHOTOS -> {
                val rows = VelaRepository.sortQuickBeamMedia(
                    queryMediaStoreSlice(
                        uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        isVideo = false,
                        bucketName = null,
                        offset = safeOffset,
                        limit = safePage + 1,
                    ),
                )
                hasMore = rows.size > safePage
                pageMedia = if (hasMore) rows.take(safePage) else rows
            }
            MediaFilterKind.VIDEOS -> {
                val rows = VelaRepository.sortQuickBeamMedia(
                    queryMediaStoreSlice(
                        uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        isVideo = true,
                        bucketName = null,
                        offset = safeOffset,
                        limit = safePage + 1,
                    ),
                )
                hasMore = rows.size > safePage
                pageMedia = if (hasMore) rows.take(safePage) else rows
            }
            MediaFilterKind.ALL,
            MediaFilterKind.ALBUM,
            -> {
                val fetchLimit = safeOffset + safePage + 1
                val imgs = queryMediaStoreSlice(
                    uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    isVideo = false,
                    bucketName = bucketFilter,
                    offset = 0,
                    limit = fetchLimit,
                )
                val vids = queryMediaStoreSlice(
                    uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    isVideo = true,
                    bucketName = bucketFilter,
                    offset = 0,
                    limit = fetchLimit,
                )
                val merged = VelaRepository.sortQuickBeamMedia(imgs + vids)
                val (slice, _, more) = VelaRepository.paginateSlice(merged, safeOffset, safePage)
                pageMedia = slice
                hasMore = more
            }
        }

        if (safeOffset == 0) {
            val top3 = pageMedia.take(3).joinToString(" | ") { "${it.label}(${it.dateAddedSec})" }
            Log.i("VelaGallery", "page0 filter=$filterKind bucket=${bucketFilter ?: "-"} count=${pageMedia.size} hasMore=$hasMore top3=[$top3]")
        }

        // Media gallery pages are strictly pure media (Clipboard renders as its own sleek 1-line strip above the grid)
        QuickGalleryPage(
            items = pageMedia,
            nextOffset = safeOffset + pageMedia.size,
            hasMore = hasMore,
        )
    }

    private fun queryMediaStoreSlice(
        uri: Uri,
        isVideo: Boolean,
        bucketName: String?,
        offset: Int,
        limit: Int,
    ): List<QuickBeamItem> {
        val nowSec = System.currentTimeMillis() / 1000L
        val pathColName = VelaRepository.mediaStorePathColumn()
        val projection = if (isVideo) {
            arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.MIME_TYPE,
                MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.DATE_MODIFIED,
                pathColName,
                MediaStore.Video.Media.DURATION,
            )
        } else {
            arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.DATE_MODIFIED,
                pathColName,
            )
        }
        val minimalBaseClauses = VelaRepository.buildVisibleClauses().toMutableList()
        val baseClauses = minimalBaseClauses.toMutableList().apply {
            add("${MediaStore.MediaColumns.DISPLAY_NAME} NOT LIKE '.%'")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add("(${MediaStore.MediaColumns.RELATIVE_PATH} IS NULL OR (${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE '%.thumbnails%' AND ${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE '%/.%' AND ${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE '.%'))")
            }
        }
        val baseArgs = mutableListOf<String>()
        if (!bucketName.isNullOrBlank()) {
            baseClauses += "${MediaStore.MediaColumns.BUCKET_DISPLAY_NAME} = ?"
            minimalBaseClauses += "${MediaStore.MediaColumns.BUCKET_DISPLAY_NAME} = ?"
            baseArgs += bucketName
        }

        fun runSliceQuery(
            extraClause: String,
            extraArg: String,
            queryOffset: Int,
            queryLimit: Int,
        ): List<QuickBeamItem> {
            val selArgs = (baseArgs + extraArg).toTypedArray()
            val useBundleQuery = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            val cursorResult = if (useBundleQuery) {
                fun buildArgs(clauses: List<String>): Bundle = Bundle().apply {
                    // MUST use QUERY_ARG_SQL_SORT_ORDER (NEVER multi-column QUERY_ARG_SORT_COLUMNS):
                    // AOSP createSqlSortClause() emits "date_added, _id DESC" -> SQLite reads date_added ASC!
                    putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, VelaRepository.buildMediaStoreSortOrder())
                    putInt(ContentResolver.QUERY_ARG_LIMIT, queryLimit)
                    putInt(ContentResolver.QUERY_ARG_OFFSET, queryOffset)
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, (clauses + extraClause).joinToString(" AND "))
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selArgs)
                }
                runCatching {
                    context.contentResolver.query(uri, projection, buildArgs(baseClauses), null)
                }.getOrElse {
                    runCatching {
                        context.contentResolver.query(uri, projection, buildArgs(minimalBaseClauses), null)
                    }.getOrNull()
                }
            } else {
                // API 26..29 fallback: classic 5-arg query with explicit DATE_ADDED DESC, _ID DESC + Kotlin offset/limit slicing
                val fullSel = (baseClauses + extraClause).joinToString(" AND ")
                val minSel = (minimalBaseClauses + extraClause).joinToString(" AND ")
                val sort = VelaRepository.buildMediaStoreSortOrder()
                runCatching {
                    context.contentResolver.query(uri, projection, fullSel, selArgs, sort)
                }.getOrElse {
                    runCatching {
                        context.contentResolver.query(uri, projection, minSel, selArgs, sort)
                    }.getOrNull()
                }
            }

            val out = ArrayList<QuickBeamItem>(queryLimit.coerceAtMost(128))
            cursorResult?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val mimeCol = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                val bucketCol = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                val addedCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                val modCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val relCol = cursor.getColumnIndex(pathColName)
                val durCol = if (isVideo) cursor.getColumnIndex(MediaStore.Video.Media.DURATION) else -1
                var skipped = 0
                val skipTarget = if (useBundleQuery) 0 else queryOffset
                while (cursor.moveToNext() && out.size < queryLimit) {
                    val id = cursor.getLong(idCol)
                    val defaultName = if (isVideo) "VID_$id.mp4" else "IMG_$id.jpg"
                    val name = (if (nameCol >= 0) cursor.getString(nameCol) else null)?.takeIf { it.isNotBlank() } ?: defaultName
                    val size = if (sizeCol >= 0) cursor.getLong(sizeCol).coerceAtLeast(0L) else 0L
                    val relPath = if (relCol >= 0) cursor.getString(relCol).orEmpty() else ""
                    if (!VelaRepository.isVisibleQuickBeamMedia(name, relPath, size, isTrashed = 0, isPending = 0)) continue
                    if (skipped < skipTarget) {
                        skipped++
                        continue
                    }
                    val defaultMime = if (isVideo) "video/mp4" else "image/jpeg"
                    val mime = (if (mimeCol >= 0) cursor.getString(mimeCol) else null)?.takeIf { it.isNotBlank() } ?: defaultMime
                    val bucket = if (bucketCol >= 0) cursor.getString(bucketCol)?.trim().orEmpty() else ""
                    val rawAdded = if (addedCol >= 0) cursor.getLong(addedCol) else 0L
                    val rawMod = if (modCol >= 0) cursor.getLong(modCol) else 0L
                    val dateAdded = VelaRepository.normalizeMediaTimestampSec(rawAdded, nowSec)
                    val dateMod = VelaRepository.normalizeMediaTimestampSec(rawMod, nowSec)
                    val durMs = if (durCol >= 0) cursor.getLong(durCol).coerceAtLeast(0L) else 0L
                    val itemUri = Uri.withAppendedPath(uri, id.toString())
                    out += QuickBeamItem(
                        id = if (isVideo) "vid_$id" else "img_$id",
                        label = name,
                        subtitle = NetworkUtils.formatBytes(size),
                        kind = if (isVideo) "video" else "image",
                        uri = itemUri,
                        mime = mime,
                        sizeBytes = size,
                        bucketName = bucket,
                        mediaId = id,
                        dateAddedSec = dateAdded,
                        dateModifiedSec = dateMod,
                        durationMs = durMs,
                    )
                }
            }
            return out
        }

        // Primary query: genuine 10-digit POSIX second rows (never crowded out by 13-digit ms apps)
        val primary = runSliceQuery(
            extraClause = "${MediaStore.MediaColumns.DATE_ADDED} <= ?",
            extraArg = (nowSec + VelaRepository.FUTURE_SKEW_GRACE_SEC).toString(),
            queryOffset = offset,
            queryLimit = limit,
        )
        if (offset != 0) return primary

        // Companion query: capture 13-digit ms date_added rows (e.g. MotionCam), normalize ms -> sec, and interleave cleanly
        val msRows = runSliceQuery(
            extraClause = "${MediaStore.MediaColumns.DATE_ADDED} > ?",
            extraArg = VelaRepository.MILLIS_THRESHOLD.toString(),
            queryOffset = 0,
            queryLimit = VelaRepository.MILLIS_COMPANION_LIMIT,
        )
        if (msRows.isEmpty()) return primary
        return VelaRepository.mergeMillisSplitMedia(primary, msRows, limit)
    }
}
