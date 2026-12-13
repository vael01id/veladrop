# Kotlinx Serialization (protocol, data, net models)
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.AnnotationsKt

-keep,includedescriptorclasses class com.veladrop.app.protocol.**$$serializer { *; }
-keepclassmembers class com.veladrop.app.protocol.** {
    *** Companion;
}
-keepclasseswithmembers class com.veladrop.app.protocol.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.veladrop.app.protocol.** { *; }

-keep,includedescriptorclasses class com.veladrop.app.data.**$$serializer { *; }
-keepclassmembers class com.veladrop.app.data.** {
    *** Companion;
}
-keepclasseswithmembers class com.veladrop.app.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.veladrop.app.data.TransferHistoryItem { *; }
-keep class com.veladrop.app.data.TransferHistoryItem$** { *; }

-keep,includedescriptorclasses class com.veladrop.app.net.**$$serializer { *; }
-keepclassmembers class com.veladrop.app.net.** {
    *** Companion;
}
-keepclasseswithmembers class com.veladrop.app.net.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.veladrop.app.net.NfcPeerDescriptor { *; }
-keep class com.veladrop.app.net.NfcPeerDescriptor$** { *; }
-keep class com.veladrop.app.net.WebDropFileInfo { *; }
-keep class com.veladrop.app.net.WebDropFileInfo$** { *; }
-keep class com.veladrop.app.net.WebDropAuthRequest { *; }
-keep class com.veladrop.app.net.WebDropAuthRequest$** { *; }
-keep class com.veladrop.app.net.WebDropAuthResponse { *; }
-keep class com.veladrop.app.net.WebDropAuthResponse$** { *; }
-keep class com.veladrop.app.net.WebDropFilesResponse { *; }
-keep class com.veladrop.app.net.WebDropFilesResponse$** { *; }
-keep class com.veladrop.app.net.WirelessAdbHintPayload { *; }
-keep class com.veladrop.app.net.WirelessAdbHintPayload$** { *; }
-keep class com.veladrop.app.net.WirelessAdbDiscoverRequest { *; }
-keep class com.veladrop.app.net.WirelessAdbDiscoverRequest$** { *; }
-keep class com.veladrop.app.net.TabHandoffPayload { *; }
-keep class com.veladrop.app.net.TabHandoffPayload$** { *; }
-keep class com.veladrop.app.net.RemoteTabHandoff { *; }
-keep class com.veladrop.app.net.WebcamStreamConfig { *; }
-keep class com.veladrop.app.net.WebcamStreamStats { *; }
-keep class com.veladrop.app.net.RemoteDesktopStreamConfig { *; }
-keep class com.veladrop.app.net.RemoteDesktopStats { *; }
-keep class com.veladrop.app.net.RemoteDesktopClient { *; }
-keep class com.veladrop.app.net.RemoteDesktopClient$** { *; }
-keep class com.veladrop.app.service.VelaNotificationListenerService { *; }

# Manifest entry points (Activities, Services, Tiles, NFC HCE, BootReceiver)
-keep class com.veladrop.app.VelaApp { *; }
-keep class com.veladrop.app.MainActivity { *; }
-keep class com.veladrop.app.ShareBeamActivity { *; }
-keep class com.veladrop.app.QuickBeamSheetActivity { *; }
-keep class com.veladrop.app.ClipboardTrampolineActivity { *; }
-keep class com.veladrop.app.ProcessTextBeamActivity { *; }
-keep class com.veladrop.app.ContinuityCaptureActivity { *; }
-keep class com.veladrop.app.ContinuityWebcamActivity { *; }
-keep class com.veladrop.app.RemoteDesktopActivity { *; }
-keep class com.veladrop.app.service.VelaService { *; }
-keep class com.veladrop.app.service.VelaTileService { *; }
-keep class com.veladrop.app.service.VelaClipboardTileService { *; }
-keep class com.veladrop.app.service.VelaNfcHceService { *; }
-keep class com.veladrop.app.service.BootReceiver { *; }
-keep class com.veladrop.app.mirror.VelaAdbAgent { *; }
-keep class com.veladrop.app.mirror.VelaAdbAgent$** { *; }

# Android Direct Share Shortcuts (ShortcutManagerCompat / Person)
-keep class com.veladrop.app.data.DirectShareShortcutManager { *; }
-keep class androidx.core.content.pm.ShortcutManagerCompat { *; }
-keep class androidx.core.content.pm.ShortcutInfoCompat { *; }
-keep class androidx.core.content.pm.ShortcutInfoCompat$** { *; }
-keep class androidx.core.app.Person { *; }
-keep class androidx.core.app.Person$** { *; }

# Platform Wi-Fi Direct & NFC HCE callbacks
-keep class android.net.wifi.p2p.** { *; }
-dontwarn android.net.wifi.p2p.**

# OkHttp / Okio optional platform classes
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn kotlin.Unit
-dontwarn kotlinx.coroutines.debug.**
