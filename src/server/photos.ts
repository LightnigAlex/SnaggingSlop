import fs from 'node:fs/promises';
import path from 'node:path';
import crypto from 'node:crypto';
import sharp from 'sharp';
import { config } from './config.js';

/**
 * Photos live on disk, not in the database:
 *   PHOTOS_DIR/<snagId>/<photoId>.jpg    full size (max 2048px)
 *   PHOTOS_DIR/<snagId>/<photoId>_m.jpg  medium (1024px) - used in PDFs
 *   PHOTOS_DIR/<snagId>/<photoId>_t.jpg  square thumbnail
 */
export type Variant = 'full' | 'medium' | 'thumb';

const SUFFIX: Record<Variant, string> = { full: '', medium: '_m', thumb: '_t' };

export function photoPath(snagId: number, photoId: string, variant: Variant = 'full'): string {
  return path.join(config.photosDir, String(snagId), `${photoId}${SUFFIX[variant]}.jpg`);
}

export function photoUrl(snagId: number, photoId: string, variant: Variant = 'full'): string {
  return `/photos/${snagId}/${photoId}${SUFFIX[variant]}.jpg`;
}

export const PHOTO_ID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export async function storePhoto(
  snagId: number,
  input: Buffer,
  requestedId?: string,
): Promise<{ id: string; width: number; height: number }> {
  const id = requestedId && PHOTO_ID_RE.test(requestedId) ? requestedId.toLowerCase() : crypto.randomUUID();
  await fs.mkdir(path.join(config.photosDir, String(snagId)), { recursive: true });

  // .rotate() with no args applies EXIF orientation so phone photos stand upright.
  const base = sharp(input, { failOn: 'none' }).rotate();
  try {
    const full = await base
      .clone()
      .resize({ width: 2048, height: 2048, fit: 'inside', withoutEnlargement: true })
      .jpeg({ quality: 82, mozjpeg: true })
      .toFile(photoPath(snagId, id, 'full'));
    await base
      .clone()
      .resize({ width: 1024, height: 1024, fit: 'inside', withoutEnlargement: true })
      .jpeg({ quality: 72, mozjpeg: true })
      .toFile(photoPath(snagId, id, 'medium'));
    await base
      .clone()
      .resize({ width: 360, height: 360, fit: 'cover' })
      .jpeg({ quality: 70, mozjpeg: true })
      .toFile(photoPath(snagId, id, 'thumb'));
    return { id, width: full.width, height: full.height };
  } catch (err) {
    await deletePhotoFiles(snagId, id);
    throw err;
  }
}

export async function deletePhotoFiles(snagId: number, photoId: string): Promise<void> {
  await Promise.all(
    (Object.keys(SUFFIX) as Variant[]).map((v) => fs.rm(photoPath(snagId, photoId, v), { force: true })),
  );
}

export async function deleteSnagPhotoDir(snagId: number): Promise<void> {
  await fs.rm(path.join(config.photosDir, String(snagId)), { recursive: true, force: true });
}
