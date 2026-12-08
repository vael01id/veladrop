using System;
using System.Collections.Specialized;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.CompilerServices;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows.Forms;
#if WINRT_BLE
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.Advertisement;
using Windows.Storage.Streams;
#endif

namespace VelaWin32
{
    [ComImport]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    [Guid("6D5140C1-7436-11CE-8034-00AA006009FA")]
    internal interface IServiceProvider
    {
        [PreserveSig]
        int QueryService(ref Guid guidService, ref Guid riid, [MarshalAs(UnmanagedType.Interface)] out object ppvObject);
    }

    [ComImport]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    [Guid("00000114-0000-0000-C000-000000000046")]
    internal interface IOleWindow
    {
        [PreserveSig]
        int GetWindow(out IntPtr phwnd);
        [PreserveSig]
        int ContextSensitiveHelp(int fEnterMode);
    }

    internal static class Program
    {
        [StructLayout(LayoutKind.Sequential)]
        private struct POINT
        {
            public int X;
            public int Y;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct RECT
        {
            public int Left;
            public int Top;
            public int Right;
            public int Bottom;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct GUITHREADINFO
        {
            public int cbSize;
            public int flags;
            public IntPtr hwndActive;
            public IntPtr hwndFocus;
            public IntPtr hwndCapture;
            public IntPtr hwndMenuOwner;
            public IntPtr hwndMoveSize;
            public IntPtr hwndCaret;
            public RECT rcCaret;
        }

        [DllImport("user32.dll")]
        private static extern bool GetCursorPos(out POINT lpPoint);

        [DllImport("user32.dll")]
        private static extern short GetAsyncKeyState(int vKey);

        [DllImport("user32.dll")]
        private static extern int GetSystemMetrics(int nIndex);

        [DllImport("user32.dll")]
        private static extern IntPtr GetForegroundWindow();

        [DllImport("user32.dll")]
        private static extern bool GetGUIThreadInfo(uint idThread, ref GUITHREADINFO lpgui);

        [DllImport("user32.dll", CharSet = CharSet.Unicode)]
        private static extern int GetClassName(IntPtr hWnd, StringBuilder lpClassName, int nMaxCount);

        [DllImport("user32.dll", CharSet = CharSet.Unicode)]
        private static extern IntPtr FindWindowEx(IntPtr parentHandle, IntPtr childAfter, string className, string windowTitle);

        [DllImport("user32.dll")]
        private static extern bool SetProcessDPIAware();

        [DllImport("user32.dll")]
        private static extern bool SetProcessDpiAwarenessContext(IntPtr dpiContext);

        [DllImport("user32.dll")]
        private static extern uint GetDpiForSystem();

        [DllImport("user32.dll")]
        private static extern uint GetClipboardSequenceNumber();

        [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
        private static extern void SHChangeNotify(uint wEventId, uint uFlags, string dwItem1, IntPtr dwItem2);

        private const int VK_LBUTTON = 0x01;
        private const int SM_CXSCREEN = 0;
        private const int SM_CYSCREEN = 1;
        private const int GUI_INMOVESIZE = 0x0002;
        private const uint SHCNE_UPDATEDIR = 0x00001000;
        private const uint SHCNF_PATHW = 0x0005;
        private static readonly object StdoutLock = new object();

        private static readonly Guid SID_STopLevelBrowser = new Guid("4C96BE40-915C-11CF-99D3-00AA004AE837");
        private static readonly Guid IID_IOleWindow = new Guid("00000114-0000-0000-C000-000000000046");

        private static void EnableDpiAwareness()
        {
            try
            {
                // DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2 = -4
                SetProcessDpiAwarenessContext(new IntPtr(-4));
            }
            catch
            {
                try { SetProcessDPIAware(); } catch { }
            }
        }

        private static double GetScaleFactor()
        {
            try
            {
                uint dpi = GetDpiForSystem();
                if (dpi >= 96 && dpi <= 480) return dpi / 96.0;
            }
            catch { }
            return 1.0;
        }

        [STAThread]
        public static int Main(string[] args)
        {
            Console.OutputEncoding = Encoding.UTF8;
            EnableDpiAwareness();

            if (args.Length == 0)
            {
                Console.Error.WriteLine("Usage: vela-win32.exe [--watch-drag | --active-folder | --refresh-explorer [path] | --copy-files <path...> | --copy-image-file <path> | --capture-top <heightPx>]");
                return 1;
            }

            switch (args[0].ToLowerInvariant())
            {
                case "--watch-drag":
                    RunWatchDrag();
                    return 0;

                case "--active-folder":
                    string folder = GetActiveExplorerFolder();
                    if (!string.IsNullOrEmpty(folder))
                    {
                        Console.WriteLine(folder);
                    }
                    return 0;

                case "--refresh-explorer":
                    string target = args.Length > 1 ? args[1] : null;
                    RefreshExplorer(target);
                    return 0;

                case "--copy-files":
                    if (args.Length < 2) return 1;
                    return CopyFilesToClipboard(args) ? 0 : 2;

                case "--copy-image-file":
                    if (args.Length < 2) return 1;
                    return CopyImageFileToClipboard(args[1]) ? 0 : 2;

                case "--capture-top":
                    int h = 460;
                    if (args.Length > 1) int.TryParse(args[1], out h);
                    string b64 = CaptureTopBackdropBase64(h, true);
                    if (string.IsNullOrEmpty(b64)) return 2;
                    Console.WriteLine(b64);
                    return 0;

                default:
                    Console.Error.WriteLine("Unknown command: " + args[0]);
                    return 1;
            }
        }

        private static void EmitStdout(string line)
        {
            lock (StdoutLock)
            {
                Console.WriteLine(line);
                Console.Out.Flush();
            }
        }

        private static bool IsWindowMoveOrSize()
        {
            try
            {
                GUITHREADINFO gti = new GUITHREADINFO();
                gti.cbSize = Marshal.SizeOf(typeof(GUITHREADINFO));
                if (GetGUIThreadInfo(0, ref gti))
                {
                    if ((gti.flags & GUI_INMOVESIZE) != 0 || gti.hwndMoveSize != IntPtr.Zero)
                    {
                        return true;
                    }
                }
            }
            catch { }
            return false;
        }

        private static ImageCodecInfo FindJpegEncoder()
        {
            foreach (ImageCodecInfo codec in ImageCodecInfo.GetImageEncoders())
            {
                if (codec.FormatID == ImageFormat.Jpeg.Guid) return codec;
            }
            return null;
        }

        private static string CaptureTopBackdropBase64(int logicalHeightPx, bool logErr = false)
        {
            try
            {
                double scale = GetScaleFactor();
                int screenW = GetSystemMetrics(SM_CXSCREEN);
                int screenH = GetSystemMetrics(SM_CYSCREEN);
                if (screenW <= 0 || screenH <= 0)
                {
                    if (logErr) Console.Error.WriteLine("Bad metrics: " + screenW + "x" + screenH);
                    return null;
                }

                int physH = Math.Min(screenH, Math.Max(120, (int)Math.Round(logicalHeightPx * scale)));
                int dstW = Math.Max(320, screenW / 2);
                int dstH = Math.Max(120, physH / 2);

                using (Bitmap full = new Bitmap(screenW, physH, PixelFormat.Format32bppArgb))
                using (Graphics gFull = Graphics.FromImage(full))
                {
                    gFull.CopyFromScreen(0, 0, 0, 0, new Size(screenW, physH), CopyPixelOperation.SourceCopy);
                    using (Bitmap scaled = new Bitmap(dstW, dstH, PixelFormat.Format24bppRgb))
                    using (Graphics gScaled = Graphics.FromImage(scaled))
                    {
                        gScaled.InterpolationMode = InterpolationMode.Bilinear;
                        gScaled.DrawImage(full, 0, 0, dstW, dstH);

                        // Reject solid-black captures (e.g. locked/virtual/excluded desktops) so overlay stays 100% transparent
                        bool hasVisiblePixel = false;
                        for (int sy = 0; sy < 5 && !hasVisiblePixel; sy++)
                        {
                            int py = Math.Min(dstH - 1, (sy * dstH) / 5 + 4);
                            for (int sx = 0; sx < 5; sx++)
                            {
                                int px = Math.Min(dstW - 1, (sx * dstW) / 5 + 8);
                                Color c = scaled.GetPixel(px, py);
                                if (c.R != 0 || c.G != 0 || c.B != 0)
                                {
                                    hasVisiblePixel = true;
                                    break;
                                }
                            }
                        }
                        if (!hasVisiblePixel)
                        {
                            if (logErr) Console.Error.WriteLine("Rejected all-black screen capture");
                            return null;
                        }

                        using (MemoryStream ms = new MemoryStream(65536))
                        {
                            ImageCodecInfo jpgCodec = FindJpegEncoder();
                            if (jpgCodec != null)
                            {
                                using (EncoderParameters eps = new EncoderParameters(1))
                                {
                                    eps.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, 82L);
                                    scaled.Save(ms, jpgCodec, eps);
                                }
                            }
                            else
                            {
                                scaled.Save(ms, ImageFormat.Jpeg);
                            }
                            return Convert.ToBase64String(ms.ToArray());
                        }
                    }
                }
            }
            catch (Exception ex)
            {
                if (logErr) Console.Error.WriteLine(ex.ToString());
                return null;
            }
        }

        private static void RunWatchDrag()
        {
            Thread cmdThread = new Thread(() =>
            {
                try
                {
                    while (true)
                    {
                        string cmd = Console.In.ReadLine();
                        if (cmd == null) break;
                        cmd = cmd.Trim();
                        if (cmd.StartsWith("CAPTURE_TOP", StringComparison.OrdinalIgnoreCase))
                        {
                            int h = 460;
                            string[] parts = cmd.Split(new[] { ' ' }, StringSplitOptions.RemoveEmptyEntries);
                            if (parts.Length > 1) int.TryParse(parts[1], out h);
                            string b64 = CaptureTopBackdropBase64(h);
                            EmitStdout("BACKDROP:" + (b64 ?? ""));
                        }
                        else if (cmd.StartsWith("BLE_ADVERTISE", StringComparison.OrdinalIgnoreCase))
                        {
                            string[] parts = cmd.Split(new[] { ' ' }, StringSplitOptions.RemoveEmptyEntries);
                            string hex = parts.Length > 1 ? parts[1].Trim() : "";
                            HandleBleAdvertiseSafe(hex);
                        }
                        else if (cmd.Equals("BLE_STOP", StringComparison.OrdinalIgnoreCase))
                        {
                            HandleBleStopSafe();
                        }
                    }
                }
                catch { }
                finally
                {
                    HandleBleStopSilent();
                }
            });
            cmdThread.IsBackground = true;
            cmdThread.Start();

            double scale = GetScaleFactor();
            int topY = Math.Max(18, (int)Math.Round(18.0 * scale));
            int belowY = Math.Max(38, (int)Math.Round(38.0 * scale));
            int leaveY = Math.Max(230, (int)Math.Round(230.0 * scale));

            bool inTopArm = false;
            bool wasDownBelowTop = false;
            uint lastClipSeq = 0;
            try { lastClipSeq = GetClipboardSequenceNumber(); } catch { }
            int clipTick = 0;

            while (true)
            {
                clipTick++;
                if (clipTick >= 10)
                {
                    clipTick = 0;
                    try
                    {
                        uint seq = GetClipboardSequenceNumber();
                        if (seq != lastClipSeq)
                        {
                            lastClipSeq = seq;
                            EmitStdout("CLIP_CHANGED " + seq);
                        }
                    }
                    catch { }
                }

                POINT pt;
                if (GetCursorPos(out pt))
                {
                    int primaryW = GetSystemMetrics(SM_CXSCREEN);
                    int centerMinX = (int)Math.Round(primaryW * 0.15);
                    int centerMaxX = (int)Math.Round(primaryW * 0.85);
                    bool inCenterTopBand = pt.X >= centerMinX && pt.X <= centerMaxX;
                    bool lbuttonDown = (GetAsyncKeyState(VK_LBUTTON) & 0x8000) != 0;
                    bool atTop = inCenterTopBand && pt.Y >= -4 && pt.Y <= topY;

                    if (!inTopArm)
                    {
                        if (lbuttonDown)
                        {
                            bool moveSize = IsWindowMoveOrSize();
                            if (!moveSize && pt.Y > belowY)
                            {
                                wasDownBelowTop = true;
                            }
                            else if (atTop && wasDownBelowTop && !moveSize)
                            {
                                inTopArm = true;
                                EmitStdout("DRAG_TOP_ARM");
                            }
                        }
                        else
                        {
                            wasDownBelowTop = false;
                        }
                    }
                    else
                    {
                        if (!lbuttonDown || pt.Y > leaveY)
                        {
                            inTopArm = false;
                            wasDownBelowTop = false;
                            EmitStdout("DRAG_TOP_LEAVE");
                        }
                    }
                }

                Thread.Sleep(16);
            }
        }

        private static string GetWindowClass(IntPtr hwnd)
        {
            if (hwnd == IntPtr.Zero) return "";
            StringBuilder sb = new StringBuilder(128);
            GetClassName(hwnd, sb, sb.Capacity);
            return sb.ToString();
        }

        private static IntPtr GetTabHwndForShellWindow(object win)
        {
            try
            {
                IServiceProvider sp = win as IServiceProvider;
                if (sp == null) return IntPtr.Zero;
                Guid sid = SID_STopLevelBrowser;
                Guid iid = IID_IOleWindow;
                object oleObj;
                if (sp.QueryService(ref sid, ref iid, out oleObj) == 0 && oleObj != null)
                {
                    IOleWindow oleWin = oleObj as IOleWindow;
                    if (oleWin != null)
                    {
                        IntPtr tabHwnd;
                        if (oleWin.GetWindow(out tabHwnd) == 0) return tabHwnd;
                    }
                }
            }
            catch { }
            return IntPtr.Zero;
        }

        private static string TryExtractFolderPath(dynamic win)
        {
            try
            {
                dynamic doc = win.Document;
                if (doc == null) return null;
                dynamic folder = doc.Folder;
                if (folder == null) return null;
                dynamic self = folder.Self;
                if (self == null) return null;
                string p = self.Path as string;
                if (!string.IsNullOrEmpty(p) && Directory.Exists(p))
                {
                    return p;
                }
            }
            catch { }
            return null;
        }

        private static string GetActiveExplorerFolder()
        {
            IntPtr fg = GetForegroundWindow();
            if (fg == IntPtr.Zero) return null;

            string cls = GetWindowClass(fg);
            if (!string.Equals(cls, "CabinetWClass", StringComparison.OrdinalIgnoreCase) &&
                !string.Equals(cls, "ExploreWClass", StringComparison.OrdinalIgnoreCase))
            {
                return null;
            }

            // Windows 11 Explorer active tab child handle (if tabbed)
            IntPtr activeTabHwnd = FindWindowEx(fg, IntPtr.Zero, "ShellTabWindowClass", null);
            long fgVal = fg.ToInt64();
            string fallbackPath = null;

            try
            {
                Type shellType = Type.GetTypeFromProgID("Shell.Application");
                if (shellType == null) return null;
                dynamic shell = Activator.CreateInstance(shellType);
                dynamic windows = shell.Windows();
                int count = (int)windows.Count;

                for (int i = 0; i < count; i++)
                {
                    dynamic win = windows.Item(i);
                    if (win == null) continue;
                    long winHwnd = 0;
                    try { winHwnd = Convert.ToInt64(win.HWND); } catch { continue; }
                    if (winHwnd != fgVal) continue;

                    string p = TryExtractFolderPath(win);
                    if (string.IsNullOrEmpty(p)) continue;

                    if (fallbackPath == null) fallbackPath = p;

                    if (activeTabHwnd != IntPtr.Zero)
                    {
                        IntPtr tabHwnd = GetTabHwndForShellWindow((object)win);
                        if (tabHwnd == activeTabHwnd)
                        {
                            return p;
                        }
                    }
                    else
                    {
                        return p;
                    }
                }
            }
            catch { }

            return fallbackPath;
        }

        private static void RefreshExplorer(string targetFolder)
        {
            if (!string.IsNullOrEmpty(targetFolder) && Directory.Exists(targetFolder))
            {
                try
                {
                    SHChangeNotify(SHCNE_UPDATEDIR, SHCNF_PATHW, targetFolder, IntPtr.Zero);
                }
                catch { }
            }

            try
            {
                string normTarget = string.IsNullOrEmpty(targetFolder)
                    ? null
                    : Path.GetFullPath(targetFolder).TrimEnd('\\');
                long fgVal = GetForegroundWindow().ToInt64();

                Type shellType = Type.GetTypeFromProgID("Shell.Application");
                if (shellType == null) return;
                dynamic shell = Activator.CreateInstance(shellType);
                dynamic windows = shell.Windows();
                int count = (int)windows.Count;

                for (int i = 0; i < count; i++)
                {
                    dynamic win = windows.Item(i);
                    if (win == null) continue;
                    string p = TryExtractFolderPath(win);
                    if (string.IsNullOrEmpty(p)) continue;

                    bool match = false;
                    if (normTarget != null)
                    {
                        string normP = Path.GetFullPath(p).TrimEnd('\\');
                        match = string.Equals(normP, normTarget, StringComparison.OrdinalIgnoreCase);
                    }
                    else
                    {
                        try { match = Convert.ToInt64(win.HWND) == fgVal; } catch { }
                    }

                    if (match)
                    {
                        try { win.Refresh(); } catch { }
                    }
                }
            }
            catch { }
        }

        private static bool IsImageExt(string path)
        {
            string ext = (Path.GetExtension(path) ?? "").ToLowerInvariant();
            return ext == ".png" || ext == ".jpg" || ext == ".jpeg" || ext == ".bmp" || ext == ".gif" || ext == ".webp";
        }

        private static bool CopyImageFileToClipboard(string filePath)
        {
            if (string.IsNullOrEmpty(filePath) || !File.Exists(filePath)) return false;
            string full = Path.GetFullPath(filePath);
            StringCollection sc = new StringCollection();
            sc.Add(full);

            for (int attempt = 0; attempt < 5; attempt++)
            {
                try
                {
                    DataObject data = new DataObject();
                    data.SetFileDropList(sc);
                    try
                    {
                        using (Image src = Image.FromFile(full))
                        using (Bitmap bmp = new Bitmap(src))
                        {
                            data.SetImage(bmp);
                            Clipboard.SetDataObject(data, true);
                            return true;
                        }
                    }
                    catch
                    {
                        Clipboard.SetFileDropList(sc);
                        return true;
                    }
                }
                catch
                {
                    Thread.Sleep(40);
                }
            }
            return false;
        }

        private static bool CopyFilesToClipboard(string[] args)
        {
            StringCollection sc = new StringCollection();
            string firstImage = null;
            for (int i = 1; i < args.Length; i++)
            {
                string p = args[i];
                if (!string.IsNullOrEmpty(p) && (File.Exists(p) || Directory.Exists(p)))
                {
                    string full = Path.GetFullPath(p);
                    sc.Add(full);
                    if (firstImage == null && File.Exists(full) && IsImageExt(full))
                    {
                        firstImage = full;
                    }
                }
            }
            if (sc.Count == 0) return false;
            if (sc.Count == 1 && firstImage != null)
            {
                return CopyImageFileToClipboard(firstImage);
            }

            for (int attempt = 0; attempt < 5; attempt++)
            {
                try
                {
                    Clipboard.SetFileDropList(sc);
                    return true;
                }
                catch
                {
                    Thread.Sleep(40);
                }
            }
            return false;
        }

        private static string SanitizeBleToken(string raw)
        {
            if (string.IsNullOrEmpty(raw)) return "error";
            string cleaned = raw.Replace('\r', ' ').Replace('\n', ' ').Trim();
            if (cleaned.Length > 96) cleaned = cleaned.Substring(0, 96);
            return cleaned;
        }

        [MethodImpl(MethodImplOptions.NoInlining)]
        private static void HandleBleAdvertiseSafe(string hex36)
        {
            try
            {
#if WINRT_BLE
                WinRtBleBridge.Start(hex36, EmitStdout);
#else
                EmitStdout("BLE_STATUS unavailable winrt_not_compiled");
#endif
            }
            catch (Exception ex)
            {
                EmitStdout("BLE_STATUS unavailable " + SanitizeBleToken(ex.Message));
            }
        }

        [MethodImpl(MethodImplOptions.NoInlining)]
        private static void HandleBleStopSafe()
        {
            try
            {
#if WINRT_BLE
                WinRtBleBridge.Stop(EmitStdout, true);
#else
                EmitStdout("BLE_STATUS disabled stopped");
#endif
            }
            catch (Exception ex)
            {
                EmitStdout("BLE_STATUS unavailable " + SanitizeBleToken(ex.Message));
            }
        }

        [MethodImpl(MethodImplOptions.NoInlining)]
        private static void HandleBleStopSilent()
        {
            try
            {
#if WINRT_BLE
                WinRtBleBridge.Stop(EmitStdout, false);
#endif
            }
            catch { }
        }
    }

#if WINRT_BLE
    internal static class WinRtBleBridge
    {
        private const ushort BleCompanyId = 0xFB01;
        private const int BlePayloadLen = 18;
        private static readonly object BleLock = new object();
        private static BluetoothLEAdvertisementPublisher _publisher;
        private static BluetoothLEAdvertisementWatcher _watcher;
        private static Action<string> _emit;

        private static byte[] ParseHex18(string hex)
        {
            if (string.IsNullOrEmpty(hex) || hex.Length != BlePayloadLen * 2) return null;
            byte[] buf = new byte[BlePayloadLen];
            for (int i = 0; i < BlePayloadLen; i++)
            {
                byte b;
                if (!byte.TryParse(hex.Substring(i * 2, 2), System.Globalization.NumberStyles.HexNumber, null, out b))
                {
                    return null;
                }
                buf[i] = b;
            }
            if (buf[0] != 0x56 || buf[1] != 0x4C) return null; // "VL" magic
            return buf;
        }

        private static string BytesToHex(byte[] bytes)
        {
            char[] c = new char[bytes.Length * 2];
            const string alphabet = "0123456789ABCDEF";
            for (int i = 0; i < bytes.Length; i++)
            {
                c[i * 2] = alphabet[(bytes[i] >> 4) & 0x0F];
                c[i * 2 + 1] = alphabet[bytes[i] & 0x0F];
            }
            return new string(c);
        }

        private static string ClassifyBluetoothError(BluetoothError err)
        {
            if (err == BluetoothError.RadioNotAvailable ||
                err == BluetoothError.DisabledByUser ||
                err == BluetoothError.DisabledByPolicy)
            {
                return "disabled";
            }
            return "unavailable";
        }

        private static BluetoothLEAdvertisementWatcher CreateWatcher()
        {
            BluetoothLEAdvertisementWatcher w = new BluetoothLEAdvertisementWatcher();
            w.ScanningMode = BluetoothLEScanningMode.Active;
            BluetoothLEManufacturerData filterMfg = new BluetoothLEManufacturerData();
            filterMfg.CompanyId = BleCompanyId;
            using (DataWriter fw = new DataWriter())
            {
                filterMfg.Data = fw.DetachBuffer();
            }
            w.AdvertisementFilter.Advertisement.ManufacturerData.Add(filterMfg);
            w.Received += OnWatcherReceived;
            w.Stopped += OnWatcherStopped;
            return w;
        }

        public static void Start(string hex36, Action<string> emit)
        {
            byte[] payload = ParseHex18(hex36);
            if (payload == null)
            {
                emit("BLE_STATUS unavailable invalid_payload");
                return;
            }

            lock (BleLock)
            {
                _emit = emit;

                if (_publisher != null)
                {
                    try { _publisher.StatusChanged -= OnPublisherStatusChanged; } catch { }
                    try { _publisher.Stop(); } catch { }
                    _publisher = null;
                }

                bool watcherOk = false;
                bool publisherOk = false;
                string watcherErr = "";
                string publisherErr = "";

                // 1. Start or keep BLE Watcher filtered strictly to CompanyId 0xFB01
                try
                {
                    if (_watcher == null)
                    {
                        _watcher = CreateWatcher();
                    }
                    else if (_watcher.Status != BluetoothLEAdvertisementWatcherStatus.Started &&
                             _watcher.Status != BluetoothLEAdvertisementWatcherStatus.Created)
                    {
                        try { _watcher.Received -= OnWatcherReceived; _watcher.Stopped -= OnWatcherStopped; } catch { }
                        _watcher = CreateWatcher();
                    }
                    if (_watcher.Status != BluetoothLEAdvertisementWatcherStatus.Started)
                    {
                        _watcher.Start();
                    }
                    watcherOk = true;
                }
                catch (Exception ex)
                {
                    watcherErr = "watcher_" + ex.GetType().Name + "_" + (ex.HResult & 0xFFFF).ToString("X4");
                    _watcher = null;
                }

                // 2. Start BLE Publisher with 18-byte 0xFB01 payload
                try
                {
                    BluetoothLEAdvertisementPublisher pub = new BluetoothLEAdvertisementPublisher();
                    BluetoothLEManufacturerData mfg = new BluetoothLEManufacturerData();
                    mfg.CompanyId = BleCompanyId;
                    using (DataWriter writer = new DataWriter())
                    {
                        writer.WriteBytes(payload);
                        mfg.Data = writer.DetachBuffer();
                    }
                    pub.Advertisement.ManufacturerData.Add(mfg);
                    pub.StatusChanged += OnPublisherStatusChanged;
                    pub.Start();
                    _publisher = pub;
                    publisherOk = true;
                }
                catch (Exception ex)
                {
                    publisherErr = "publisher_" + ex.GetType().Name + "_" + (ex.HResult & 0xFFFF).ToString("X4");
                    _publisher = null;
                }

                if (watcherOk && publisherOk)
                {
                    emit("BLE_STATUS available advertising_and_scanning");
                }
                else if (watcherOk)
                {
                    emit("BLE_STATUS available scanning_only");
                }
                else if (!publisherOk)
                {
                    string detail = string.IsNullOrEmpty(publisherErr) ? watcherErr : publisherErr;
                    emit("BLE_STATUS unavailable " + (string.IsNullOrEmpty(detail) ? "start_failed" : detail));
                }
                // Note: if only publisherOk (watcher threw), wait for OnPublisherStatusChanged to emit Started or Aborted
            }
        }

        private static void OnPublisherStatusChanged(
            BluetoothLEAdvertisementPublisher sender,
            BluetoothLEAdvertisementPublisherStatusChangedEventArgs args)
        {
            Action<string> emit = _emit;
            if (emit == null) return;
            try
            {
                if (args.Status == BluetoothLEAdvertisementPublisherStatus.Started)
                {
                    emit("BLE_STATUS available publisher_started");
                }
                else if (args.Status == BluetoothLEAdvertisementPublisherStatus.Aborted)
                {
                    string st = ClassifyBluetoothError(args.Error);
                    emit("BLE_STATUS " + st + " publisher_" + args.Error.ToString());
                }
            }
            catch { }
        }

        private static void OnWatcherStopped(
            BluetoothLEAdvertisementWatcher sender,
            BluetoothLEAdvertisementWatcherStoppedEventArgs args)
        {
            Action<string> emit = _emit;
            if (emit == null) return;
            try
            {
                if (args.Error != BluetoothError.Success)
                {
                    string st = ClassifyBluetoothError(args.Error);
                    emit("BLE_STATUS " + st + " watcher_" + args.Error.ToString());
                }
            }
            catch { }
        }

        private static void OnWatcherReceived(
            BluetoothLEAdvertisementWatcher sender,
            BluetoothLEAdvertisementReceivedEventArgs args)
        {
            Action<string> emit = _emit;
            if (emit == null) return;
            try
            {
                short rssi = args.RawSignalStrengthInDBm;
                var mfgList = args.Advertisement.ManufacturerData;
                if (mfgList == null) return;
                for (int i = 0; i < mfgList.Count; i++)
                {
                    BluetoothLEManufacturerData md = mfgList[i];
                    if (md == null || md.CompanyId != BleCompanyId || md.Data == null || md.Data.Length != BlePayloadLen)
                    {
                        continue;
                    }
                    byte[] bytes = new byte[BlePayloadLen];
                    using (DataReader reader = DataReader.FromBuffer(md.Data))
                    {
                        reader.ReadBytes(bytes);
                    }
                    if (bytes[0] != 0x56 || bytes[1] != 0x4C) continue; // "VL" magic
                    emit("BLE_SEEN " + rssi + " " + BytesToHex(bytes));
                }
            }
            catch { }
        }

        public static void Stop(Action<string> emit, bool announce)
        {
            lock (BleLock)
            {
                if (_publisher != null)
                {
                    try { _publisher.StatusChanged -= OnPublisherStatusChanged; } catch { }
                    try { _publisher.Stop(); } catch { }
                    _publisher = null;
                }
                if (_watcher != null)
                {
                    try { _watcher.Received -= OnWatcherReceived; } catch { }
                    try { _watcher.Stopped -= OnWatcherStopped; } catch { }
                    try { _watcher.Stop(); } catch { }
                    _watcher = null;
                }
                if (announce && emit != null)
                {
                    emit("BLE_STATUS disabled stopped");
                }
            }
        }
    }
#endif
}
