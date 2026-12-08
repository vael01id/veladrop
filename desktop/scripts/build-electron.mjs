import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, statSync } from 'node:fs';
import { build } from 'esbuild';

mkdirSync('dist-electron', { recursive: true });
mkdirSync('bin', { recursive: true });

await Promise.all([
  build({
    entryPoints: ['src/main/index.ts'],
    bundle: true,
    platform: 'node',
    target: 'node20',
    format: 'cjs',
    outfile: 'dist-electron/main.cjs',
    external: ['electron', 'ws', 'bufferutil', 'utf-8-validate'],
    sourcemap: false,
  }),
  build({
    entryPoints: ['src/preload/index.ts'],
    bundle: true,
    platform: 'node',
    target: 'node20',
    format: 'cjs',
    outfile: 'dist-electron/preload.cjs',
    external: ['electron'],
    sourcemap: false,
  }),
]);

const cscPath = 'C:\\Windows\\Microsoft.NET\\Framework64\\v4.0.30319\\csc.exe';
const win32Src = 'native/VelaWin32.cs';
const win32Out = 'bin/vela-win32.exe';
if (existsSync(cscPath) && existsSync(win32Src)) {
  const needsCompile =
    !existsSync(win32Out) || statSync(win32Src).mtimeMs > statSync(win32Out).mtimeMs;
  if (needsCompile) {
    const netDir = 'C:\\Windows\\Microsoft.NET\\Framework64\\v4.0.30319';
    const winMdDir = 'C:\\Windows\\System32\\WinMetadata';
    const optionalRefs = [
      `${netDir}\\System.Runtime.dll`,
      `${netDir}\\System.Collections.dll`,
      `${netDir}\\System.Runtime.WindowsRuntime.dll`,
      `${netDir}\\System.Runtime.InteropServices.WindowsRuntime.dll`,
      `${winMdDir}\\Windows.Foundation.winmd`,
      `${winMdDir}\\Windows.Storage.winmd`,
      `${winMdDir}\\Windows.Devices.winmd`,
    ].filter((p) => existsSync(p));
    const hasWinRtBle =
      existsSync(`${winMdDir}\\Windows.Devices.winmd`) &&
      existsSync(`${winMdDir}\\Windows.Storage.winmd`) &&
      existsSync(`${winMdDir}\\Windows.Foundation.winmd`);
    execFileSync(
      cscPath,
      [
        '/nologo',
        '/optimize+',
        '/target:exe',
        '/out:bin\\vela-win32.exe',
        ...(hasWinRtBle ? ['/define:WINRT_BLE'] : []),
        '/r:Microsoft.CSharp.dll',
        '/r:System.Drawing.dll',
        '/r:System.Windows.Forms.dll',
        '/r:System.Core.dll',
        ...optionalRefs.map((p) => `/r:${p}`),
        'native\\VelaWin32.cs',
      ],
      { stdio: 'inherit' }
    );
    console.log('Built Win32 helper -> bin/vela-win32.exe');
  } else {
    console.log('Win32 helper up to date -> bin/vela-win32.exe');
  }
}

console.log('Built Electron main & preload -> dist-electron/');
