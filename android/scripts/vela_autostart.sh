#!/system/bin/sh
# Vela Android 16 (OOS16 / Garnet) Boot Auto-Start & Silent Daemon Script
# Installed to: /data/adb/service.d/vela_autostart.sh (chmod 0755)

PKG="com.veladrop.app"

# Wait for Android boot completion
while [ "$(getprop sys.boot_completed)" != "1" ]; do
    sleep 2
done
sleep 4

# Ensure permissions, Doze whitelist, and hidden persistent FGS notification
appops set "$PKG" SYSTEM_ALERT_WINDOW allow
appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow
appops set "$PKG" RUN_IN_BACKGROUND allow
appops set "$PKG" RUN_ANY_IN_BACKGROUND allow
appops set "$PKG" READ_CLIPBOARD allow
pm grant "$PKG" android.permission.READ_MEDIA_IMAGES 2>/dev/null
pm grant "$PKG" android.permission.READ_MEDIA_VIDEO 2>/dev/null
dumpsys deviceidle whitelist +"$PKG"

# Suppress persistent foreground notification cleanly (FGS keeps full priority on Android 13-16)
pm revoke "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null
appops set "$PKG" POST_NOTIFICATION ignore

# Start lightweight loopback RootClipBridge (127.0.0.1:3104) as shell UID 2000 for 2-way background clipboard sync
APK_PATH=$(pm path "$PKG" | head -n 1 | cut -d: -f2)
if [ -n "$APK_PATH" ]; then
    pkill -f "com.veladrop.app.service.RootClipBridge" 2>/dev/null
    sleep 1
    su 2000 -c "CLASSPATH=$APK_PATH nohup /system/bin/app_process64 / com.veladrop.app.service.RootClipBridge >/dev/null 2>&1 &"
fi

# Start Vela Foreground Service (WS signaling + :3103 HTTP receiver + Top-Edge overlay)
am start-foreground-service -n "$PKG/.service.VelaService"
