import path from 'node:path';
import { nativeImage } from 'electron';

const MIME_MAP: Record<string, string> = {
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.webp': 'image/webp',
  '.gif': 'image/gif',
  '.bmp': 'image/bmp',
  '.svg': 'image/svg+xml',
  '.heic': 'image/heic',
  '.mp4': 'video/mp4',
  '.mov': 'video/quicktime',
  '.webm': 'video/webm',
  '.mkv': 'video/x-matroska',
  '.mp3': 'audio/mpeg',
  '.wav': 'audio/wav',
  '.flac': 'audio/flac',
  '.pdf': 'application/pdf',
  '.zip': 'application/zip',
  '.7z': 'application/x-7z-compressed',
  '.rar': 'application/vnd.rar',
  '.apk': 'application/vnd.android.package-archive',
  '.txt': 'text/plain',
  '.md': 'text/markdown',
  '.json': 'application/json',
  '.csv': 'text/csv',
  '.doc': 'application/msword',
  '.docx': 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  '.xls': 'application/vnd.ms-excel',
  '.xlsx': 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  '.ppt': 'application/vnd.ms-powerpoint',
  '.pptx': 'application/vnd.openxmlformats-officedocument.presentationml.presentation',
};

export function guessMime(filename: string): string {
  const ext = path.extname(filename).toLowerCase();
  return MIME_MAP[ext] || 'application/octet-stream';
}

export function isImageMime(mime: string, filename = ''): boolean {
  if (mime.toLowerCase().startsWith('image/')) return true;
  const ext = path.extname(filename).toLowerCase();
  return ['.png', '.jpg', '.jpeg', '.webp', '.gif', '.bmp'].includes(ext);
}

export function isVideoMime(mime: string, filename = ''): boolean {
  if (mime.toLowerCase().startsWith('video/')) return true;
  const ext = path.extname(filename).toLowerCase();
  return ['.mp4', '.mov', '.webm', '.mkv', '.avi', '.m4v'].includes(ext);
}

export async function createMicroThumbnailBase64(
  filePath: string,
  timeoutMs = 20
): Promise<string | undefined> {
  try {
    const thumbFn = (
      nativeImage as typeof nativeImage & {
        createThumbnailFromPath?: (
          p: string,
          size: { width: number; height: number }
        ) => Promise<Electron.NativeImage>;
      }
    ).createThumbnailFromPath;

    if (typeof thumbFn === 'function') {
      const img = await Promise.race<Electron.NativeImage | null>([
        thumbFn(filePath, { width: 96, height: 96 }).catch(() => null),
        new Promise<null>((resolve) => setTimeout(() => resolve(null), timeoutMs)),
      ]);
      if (img && !img.isEmpty()) {
        const jpeg = img.resize({ width: 96, quality: 'good' }).toJPEG(62);
        if (jpeg.length > 0 && jpeg.length <= 5120) return jpeg.toString('base64');
      }
    }
  } catch {
    // Fall through to sync image decode
  }

  try {
    const img = nativeImage.createFromPath(filePath);
    if (img.isEmpty()) return undefined;
    const size = img.getSize();
    const resized =
      size.width > 96 || size.height > 96
        ? size.width >= size.height
          ? img.resize({ width: 96, quality: 'good' })
          : img.resize({ height: 96, quality: 'good' })
        : img;
    const jpeg = resized.toJPEG(62);
    if (jpeg.length > 0 && jpeg.length <= 5120) return jpeg.toString('base64');
  } catch {
    return undefined;
  }
  return undefined;
}

export function createThumbnailBase64(filePath: string): string | undefined {
  try {
    const img = nativeImage.createFromPath(filePath);
    if (img.isEmpty()) return undefined;
    const size = img.getSize();
    const maxDim = 220;
    const resized =
      size.width > maxDim || size.height > maxDim
        ? size.width >= size.height
          ? img.resize({ width: maxDim, quality: 'good' })
          : img.resize({ height: maxDim, quality: 'good' })
        : img;
    const jpeg = resized.toJPEG(68);
    if (!jpeg.length) return undefined;
    return jpeg.toString('base64');
  } catch {
    return undefined;
  }
}

export function createDragIcon(filePath: string): Electron.NativeImage {
  try {
    const img = nativeImage.createFromPath(filePath);
    if (!img.isEmpty()) {
      return img.resize({ width: 64, height: 64, quality: 'good' });
    }
  } catch {
    // Fallback to generated drag badge icon
  }
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="48" height="48" viewBox="0 0 48 48">
    <rect x="4" y="4" width="40" height="40" rx="12" fill="#FFFFFF" stroke="#0A59F7" stroke-width="2"/>
    <path d="M17 15h10l6 6v12a2 2 0 0 1-2 2H17a2 2 0 0 1-2-2V17a2 2 0 0 1 2-2z" fill="#0A59F7" fill-opacity="0.88"/>
  </svg>`;
  return nativeImage.createFromDataURL(
    `data:image/svg+xml;base64,${Buffer.from(svg).toString('base64')}`
  );
}
