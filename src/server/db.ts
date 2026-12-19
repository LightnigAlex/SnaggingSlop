import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { config } from './config.js';

export const STATUSES = ['open', 'reported', 'fixed', 'closed'] as const;
export const PRIORITIES = ['low', 'medium', 'high'] as const;
export const CATEGORIES = [
  'paint',
  'plaster',
  'joinery',
  'doors & windows',
  'flooring',
  'tiling',
  'plumbing',
  'electrical',
  'heating',
  'kitchen',
  'sealant',
  'brickwork',
  'roofing',
  'cleaning',
  'other',
] as const;
export const PHOTO_KINDS = ['before', 'after'] as const;

export type Status = (typeof STATUSES)[number];
export type Priority = (typeof PRIORITIES)[number];

/** Seed rooms. Floors are a best guess and can be edited in Settings. */
const DEFAULT_ROOMS: Array<[name: string, floor: string]> = [
  ['Living Room', 'Ground floor'],
  ['Family Room', 'Ground floor'],
  ['Dining Room', 'Ground floor'],
  ['Kitchen', 'Ground floor'],
  ['Utility', 'Ground floor'],
  ['Downstairs WC', 'Ground floor'],
  ['Under Stairs Cupboard', 'Ground floor'],
  ['Garage', 'Ground floor'],
  ['Bedroom 1', 'First floor'],
  ['Dressing Room', 'First floor'],
  ['En-suite 1', 'First floor'],
  ['Bedroom 2', 'First floor'],
  ['En-suite 2', 'First floor'],
  ['Bedroom 3', 'First floor'],
  ['Bedroom 4', 'First floor'],
  ['Bedroom 5', 'First floor'],
  ['Bathroom', 'First floor'],
  ['Landing', 'First floor'],
  ['Landing Cupboard', 'First floor'],
  ['External', 'Outside'],
];

fs.mkdirSync(config.dbDir, { recursive: true });
fs.mkdirSync(config.photosDir, { recursive: true });

export const db = new DatabaseSync(path.join(config.dbDir, 'snags.db'));
db.exec('PRAGMA journal_mode = WAL; PRAGMA foreign_keys = ON; PRAGMA busy_timeout = 5000;');

const migrations: string[] = [
  `
  CREATE TABLE rooms (
    id INTEGER PRIMARY KEY,
    name TEXT NOT NULL UNIQUE COLLATE NOCASE,
    floor TEXT NOT NULL DEFAULT '',
    sort_order INTEGER NOT NULL DEFAULT 0
  );
  CREATE TABLE snags (
    id INTEGER PRIMARY KEY,
    room_id INTEGER NOT NULL REFERENCES rooms(id),
    title TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    location TEXT NOT NULL DEFAULT '',
    category TEXT NOT NULL DEFAULT 'other',
    priority TEXT NOT NULL DEFAULT 'medium',
    status TEXT NOT NULL DEFAULT 'open',
    builder_ref TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    reported_at TEXT,
    fixed_at TEXT,
    closed_at TEXT
  );
  CREATE INDEX snags_room ON snags(room_id);
  CREATE INDEX snags_status ON snags(status);
  CREATE TABLE photos (
    id TEXT PRIMARY KEY,
    snag_id INTEGER NOT NULL REFERENCES snags(id) ON DELETE CASCADE,
    kind TEXT NOT NULL DEFAULT 'before',
    caption TEXT NOT NULL DEFAULT '',
    width INTEGER NOT NULL DEFAULT 0,
    height INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL
  );
  CREATE INDEX photos_snag ON photos(snag_id);
  CREATE TABLE settings (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL
  );
  `,
  // v2: stable client-side ids so the Android app can create snags/photos offline
  // and retry uploads without creating duplicates.
  `
  ALTER TABLE snags ADD COLUMN uid TEXT;
  UPDATE snags SET uid = lower(hex(randomblob(16))) WHERE uid IS NULL;
  CREATE UNIQUE INDEX snags_uid ON snags(uid);
  `,
];

function migrate(): void {
  const { user_version: current } = db.prepare('PRAGMA user_version').get() as { user_version: number };
  for (let v = current; v < migrations.length; v++) {
    db.exec('BEGIN');
    try {
      db.exec(migrations[v]);
      db.exec(`PRAGMA user_version = ${v + 1}`);
      db.exec('COMMIT');
    } catch (err) {
      db.exec('ROLLBACK');
      throw err;
    }
  }

  const { n } = db.prepare('SELECT COUNT(*) AS n FROM rooms').get() as { n: number };
  if (n === 0) {
    const insert = db.prepare('INSERT INTO rooms (name, floor, sort_order) VALUES (?, ?, ?)');
    DEFAULT_ROOMS.forEach(([name, floor], i) => insert.run(name, floor, (i + 1) * 10));
  }
}

migrate();

export function transaction<T>(fn: () => T): T {
  db.exec('BEGIN');
  try {
    const result = fn();
    db.exec('COMMIT');
    return result;
  } catch (err) {
    db.exec('ROLLBACK');
    throw err;
  }
}

export function nowIso(): string {
  return new Date().toISOString();
}

export function getSettings(): Record<string, string> {
  const rows = db.prepare('SELECT key, value FROM settings').all() as Array<{ key: string; value: string }>;
  const out: Record<string, string> = { propertyName: 'My New Build', address: '', builder: '', preparedBy: '' };
  for (const r of rows) out[r.key] = r.value;
  return out;
}
