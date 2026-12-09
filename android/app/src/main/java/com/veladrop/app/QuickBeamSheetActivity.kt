package com.veladrop.app

import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.veladrop.app.data.MediaAlbumBucket
import com.veladrop.app.data.MediaFilterKind
import com.veladrop.app.data.QuickBeamItem
import com.veladrop.app.data.VelaRepository
import com.veladrop.app.net.NfcProximityManager
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.service.VelaService
import com.veladrop.app.ui.components.ThumbMemoryCache
import com.veladrop.app.ui.screens.QuickBeamSheetOverlayScreen
import com.veladrop.app.ui.theme.VelaTheme
import kotlinx.coroutines.launch

/**
 * Transparent Floating Quick-Beam Mini-Gallery Overlay launched by Edge-Beam Handle,
 * Quick Settings Tile (VelaTileService), or Home screen Quick Sheet shortcut.
 */
class QuickBeamSheetActivity : ComponentActivity() {
    private val app: VelaApp get() = application as VelaApp
    private var nfcTriggeredTarget by mutableStateOf<DeviceRecord?>(null)
    private var pendingFilesTarget: DeviceRecord? = null
    private var pendingFolderTarget: DeviceRecord? = null

    private val filesPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris: List<Uri> ->
        val target = pendingFilesTarget ?: app.repository.resolveActiveTarget()
        pendingFilesTarget = null
        if (uris.isNotEmpty() && target != null) {
            app.haptics.suctionThud()
            app.beamUris(uris, target)
            val label = if (uris.size == 1) "Sending to ${target.name}…" else "Sending ${uris.size} files to ${target.name}…"
            app.showToast(label)
            finish()
        }
    }

    private val folderPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri: Uri? ->
        val target = pendingFolderTarget ?: app.repository.resolveActiveTarget()
        pendingFolderTarget = null
        if (treeUri != null && target != null) {
            app.haptics.suctionThud()
            app.beamFolderTree(treeUri, target)
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        runCatching {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.setBackgroundBlurRadius(24)
            window.attributes = window.attributes.apply { blurBehindRadius = 24 }
        }
        VelaService.start(this)

        setContent {
            VelaTheme {
                val scope = rememberCoroutineScope()
                val allDevices by app.repository.devices.collectAsState()
                val activeTargetId by app.repository.activeTargetId.collectAsState()
                val peers = remember(allDevices, activeTargetId) {
                    val paired = VelaRepository.sortPairedTargetDevices(allDevices, app.config.deviceId)
                    VelaRepository.sortQuickTargetDevices(paired, activeTargetId)
                }

                var albums by remember { mutableStateOf<List<MediaAlbumBucket>>(emptyList()) }
                var activeFilter by remember { mutableStateOf(MediaFilterKind.ALL) }
                var activeBucket by remember { mutableStateOf<String?>(null) }
                var items by remember { mutableStateOf<List<QuickBeamItem>>(emptyList()) }
                var nextOffset by remember { mutableIntStateOf(0) }
                var hasMore by remember { mutableStateOf(false) }
                var isLoadingPage by remember { mutableStateOf(true) }
                var cachedClip by remember { mutableStateOf<String?>(null) }

                LaunchedEffect(Unit) {
                    cachedClip = app.readClipboardText()
                    albums = app.repository.loadMediaAlbums()
                }

                LaunchedEffect(activeFilter, activeBucket) {
                    isLoadingPage = true
                    val page = app.repository.loadQuickGalleryPage(
                        filterKind = activeFilter,
                        bucketName = activeBucket,
                        offset = 0,
                        pageSize = VelaRepository.GALLERY_PAGE_SIZE,
                    )
                    items = page.items
                    nextOffset = page.nextOffset
                    hasMore = page.hasMore
                    isLoadingPage = false
                }

                QuickBeamSheetOverlayScreen(
                    devices = peers,
                    items = items,
                    albums = albums,
                    clipboardText = cachedClip,
                    activeFilter = activeFilter,
                    activeBucket = activeBucket,
                    hasMore = hasMore,
                    isLoadingMore = isLoadingPage,
                    haptics = app.haptics,
                    onSelectFilter = { kind, bucket ->
                        activeFilter = kind
                        activeBucket = bucket
                    },
                    onLoadMore = {
                        if (!isLoadingPage && hasMore) {
                            isLoadingPage = true
                            val f = activeFilter
                            val b = activeBucket
                            val off = nextOffset
                            scope.launch {
                                val page = app.repository.loadQuickGalleryPage(
                                    filterKind = f,
                                    bucketName = b,
                                    offset = off,
                                    pageSize = VelaRepository.GALLERY_PAGE_SIZE,
                                )
                                if (activeFilter == f && activeBucket == b) {
                                    val seenIds = items.asSequence().map { it.id }.toHashSet()
                                    val fresh = page.items.filter { seenIds.add(it.id) }
                                    items = items + fresh
                                    nextOffset = page.nextOffset
                                    hasMore = page.hasMore && fresh.isNotEmpty()
                                }
                                isLoadingPage = false
                            }
                        }
                    },
                    onPickAllFiles = { target ->
                        pendingFilesTarget = target
                        filesPickerLauncher.launch(arrayOf("*/*"))
                    },
                    onPickFolder = { target ->
                        pendingFolderTarget = target
                        folderPickerLauncher.launch(null)
                    },
                    onSendClipboard = { text, target ->
                        app.haptics.suctionThud()
                        app.beamClipboard(text, target)
                        app.showToast("Sending clipboard to ${target.name}…")
                    },
                    onBeamItem = { item, target ->
                        app.beamQuickItem(item, target)
                    },
                    onBeamItems = { selectedItems, target ->
                        if (selectedItems.size == 1) {
                            app.beamQuickItem(selectedItems.first(), target)
                        } else if (selectedItems.size > 1) {
                            val uris = selectedItems.mapNotNull { it.uri }
                            if (uris.isNotEmpty()) {
                                app.beamUris(uris, target)
                            } else {
                                val files = selectedItems.mapNotNull { it.file?.takeIf(java.io.File::exists) }
                                if (files.isNotEmpty()) {
                                    app.beamFiles(files, target)
                                } else {
                                    selectedItems.firstOrNull()?.let { app.beamQuickItem(it, target) }
                                }
                            }
                        }
                    },
                    onDismiss = { finish() },
                    nfcTriggeredTarget = nfcTriggeredTarget,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        NfcProximityManager.enableReaderMode(
            activity = this,
            onPeerDiscovered = { peer, viaHce ->
                app.handleNfcPeerDiscovered(peer, viaHce) { readyTarget ->
                    nfcTriggeredTarget = readyTarget
                }
            },
        )
    }

    override fun onPause() {
        NfcProximityManager.disableReaderMode(this)
        super.onPause()
    }

    override fun onStop() {
        ThumbMemoryCache.clear()
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            app.clipboardSync.syncFromFocusedClipboard(forceManual = false)
        }
    }
}
