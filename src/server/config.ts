import path from 'node:path';

function num(value: string | undefined, fallback: number): number {
  const n = Number(value);
  return Number.isFinite(n) && n > 0 ? n : fallback;
}

/**
 * All configuration comes from environment variables so the container can be
 * configured from the TrueNAS SCALE app screen / compose YAML.
 *
 * DB_DIR and PHOTOS_DIR are deliberately separate so they can be mapped to
 * two different datasets (small, frequently-snapshotted DB vs. bulky photos),
 * or both to sub-folders of a single dataset.
 */
export const config = {
  port: num(process.env.PORT, 3000),
  dbDir: path.resolve(process.env.DB_DIR ?? 'data/db'),
  photosDir: path.resolve(process.env.PHOTOS_DIR ?? 'data/photos'),
  authUser: process.env.AUTH_USER?.trim() || undefined,
  authPassword: process.env.AUTH_PASSWORD || undefined,
  maxUploadMb: num(process.env.MAX_UPLOAD_MB, 30),
  publicDir: path.resolve(process.env.PUBLIC_DIR ?? 'public'),
};
