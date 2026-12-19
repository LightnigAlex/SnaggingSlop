import express, { type Request, type Response, type NextFunction } from 'express';
import multer from 'multer';
import {
  db,
  transaction,
  nowIso,
  getSettings,
  STATUSES,
  PRIORITIES,
  CATEGORIES,
  PHOTO_KINDS,
} from './db.js';
import { config } from './config.js';
import { storePhoto, deletePhotoFiles, deleteSnagPhotoDir, photoUrl, PHOTO_ID_RE } from './photos.js';
import crypto from 'node:crypto';
import { streamPdfReport, streamCsv, type ExportFilter } from './export.js';

export class HttpError extends Error {
  constructor(public status: number, message: string) {
    super(message);
  }
}

type Handler = (req: Request, res: Response) => unknown;
/** Wraps a handler so thrown errors / rejected promises reach the error middleware. */
const wrap = (fn: Handler) => (req: Request, res: Response, next: NextFunction) => {
  Promise.resolve()
    .then(() => fn(req, res))
    .catch(next);
};

// ---------- validation helpers ----------

function str(body: Record<string, unknown>, key: string, max: number, required = false): string | undefined {
  const v = body[key];
  if (v === undefined || v === null) {
    if (required) throw new HttpError(400, `${key} is required`);
    return undefined;
  }
  if (typeof v !== 'string') throw new HttpError(400, `${key} must be a string`);
  const s = v.trim();
  if (required && !s) throw new HttpError(400, `${key} is required`);
  if (s.length > max) throw new HttpError(400, `${key} is too long (max ${max})`);
  return s;
}

function oneOf<T extends string>(body: Record<string, unknown>, key: string, allowed: readonly T[]): T | undefined {
  const v = body[key];
  if (v === undefined || v === null) return undefined;
  if (typeof v !== 'string' || !allowed.includes(v as T)) {
    throw new HttpError(400, `${key} must be one of: ${allowed.join(', ')}`);
  }
  return v as T;
}

function intParam(v: unknown, name = 'id'): number {
  const n = Number(v);
  if (!Number.isInteger(n) || n <= 0) throw new HttpError(400, `invalid ${name}`);
  return n;
}

function csvList(v: unknown): string[] {
  if (typeof v !== 'string' || !v) return [];
  return v.split(',').map((s) => s.trim()).filter(Boolean);
}

// ---------- queries ----------

interface SnagRow {
  id: number;
  uid: string;
  room_id: number;
  room_name: string;
  title: string;
  description: string;
  location: string;
  category: string;
  priority: string;
  status: string;
  builder_ref: string;
  created_at: string;
  updated_at: string;
  reported_at: string | null;
  fixed_at: string | null;
  closed_at: string | null;
  photo_count: number;
  cover_photo: string | null;
}

const SNAG_SELECT = `
  SELECT s.*, r.name AS room_name,
    (SELECT COUNT(*) FROM photos p WHERE p.snag_id = s.id) AS photo_count,
    (SELECT p.id FROM photos p WHERE p.snag_id = s.id ORDER BY p.kind = 'after', p.created_at LIMIT 1) AS cover_photo
  FROM snags s JOIN rooms r ON r.id = s.room_id`;

function snagDto(row: SnagRow) {
  const { cover_photo, ...rest } = row;
  return { ...rest, thumb_url: cover_photo ? photoUrl(row.id, cover_photo, 'thumb') : null };
}

function getSnag(id: number) {
  const row = db.prepare(`${SNAG_SELECT} WHERE s.id = ?`).get(id) as SnagRow | undefined;
  if (!row) throw new HttpError(404, 'Snag not found');
  const photos = db
    .prepare('SELECT * FROM photos WHERE snag_id = ? ORDER BY kind, created_at')
    .all(id) as unknown as PhotoRow[];
  return { ...snagDto(row), photos: photos.map(photoDto) };
}

interface PhotoRow {
  id: string;
  snag_id: number;
  kind: string;
  caption: string;
  width: number;
  height: number;
  created_at: string;
}

function photoDto(p: PhotoRow) {
  return {
    ...p,
    url: photoUrl(p.snag_id, p.id, 'full'),
    medium_url: photoUrl(p.snag_id, p.id, 'medium'),
    thumb_url: photoUrl(p.snag_id, p.id, 'thumb'),
  };
}

const UID_RE = /^[0-9a-zA-Z-]{8,64}$/;

/** Accept a client-supplied timestamp (e.g. when a snag was logged offline). */
function clientTime(v: unknown): string | undefined {
  if (typeof v !== 'string') return undefined;
  const t = Date.parse(v);
  if (Number.isNaN(t) || t > Date.now() + 86_400_000 || t < Date.parse('2000-01-01')) return undefined;
  return new Date(t).toISOString();
}

export function querySnags(filter: ExportFilter): SnagRow[] {
  const where: string[] = [];
  const params: Array<string | number> = [];
  if (filter.ids?.length) {
    where.push(`s.id IN (${filter.ids.map(() => '?').join(',')})`);
    params.push(...filter.ids);
  }
  if (filter.rooms?.length) {
    where.push(`s.room_id IN (${filter.rooms.map(() => '?').join(',')})`);
    params.push(...filter.rooms);
  }
  if (filter.statuses?.length) {
    where.push(`s.status IN (${filter.statuses.map(() => '?').join(',')})`);
    params.push(...filter.statuses);
  }
  if (filter.q) {
    where.push(`(s.title LIKE ? OR s.description LIKE ? OR s.location LIKE ? OR s.builder_ref LIKE ? OR s.category LIKE ?)`);
    const like = `%${filter.q}%`;
    params.push(like, like, like, like, like);
  }
  const sql = `${SNAG_SELECT} ${where.length ? 'WHERE ' + where.join(' AND ') : ''}
    ORDER BY r.sort_order, r.name,
      CASE s.status WHEN 'open' THEN 0 WHEN 'reported' THEN 1 WHEN 'fixed' THEN 2 ELSE 3 END,
      CASE s.priority WHEN 'high' THEN 0 WHEN 'medium' THEN 1 ELSE 2 END,
      s.id`;
  return db.prepare(sql).all(...params) as unknown as SnagRow[];
}

function filterFromQuery(q: Request['query']): ExportFilter {
  const statuses = csvList(q.status).filter((s): s is (typeof STATUSES)[number] => (STATUSES as readonly string[]).includes(s));
  return {
    ids: csvList(q.ids).map((v) => intParam(v)),
    rooms: csvList(q.room).map((v) => intParam(v, 'room')),
    statuses,
    q: typeof q.q === 'string' && q.q.trim() ? q.q.trim() : undefined,
  };
}

/** Stamp reported/fixed/closed dates the first time a snag reaches that status. */
function statusStamp(status: string | undefined): string {
  switch (status) {
    case 'reported':
      return ', reported_at = COALESCE(reported_at, :now)';
    case 'fixed':
      return ', fixed_at = COALESCE(fixed_at, :now)';
    case 'closed':
      return ', closed_at = COALESCE(closed_at, :now), fixed_at = COALESCE(fixed_at, :now)';
    default:
      return '';
  }
}

// ---------- router ----------

export const api = express.Router();
api.use(express.json({ limit: '1mb' }));

const upload = multer({
  storage: multer.memoryStorage(),
  limits: { fileSize: config.maxUploadMb * 1024 * 1024, files: 12 },
  fileFilter: (_req, file, cb) => {
    if (file.mimetype.startsWith('image/')) cb(null, true);
    else cb(new HttpError(415, `${file.originalname} is not an image`));
  },
});

api.get('/meta', (_req, res) => {
  res.json({ statuses: STATUSES, priorities: PRIORITIES, categories: CATEGORIES, photoKinds: PHOTO_KINDS });
});

/** Everything the Android app caches, in one request. */
api.get(
  '/sync',
  wrap((_req, res) => {
    const rooms = db.prepare('SELECT id, name, floor, sort_order FROM rooms ORDER BY sort_order, name').all();
    const snags = querySnags({}).map(snagDto);
    const photos = db.prepare('SELECT * FROM photos ORDER BY kind, created_at').all() as unknown as PhotoRow[];
    const bySnag = new Map<number, ReturnType<typeof photoDto>[]>();
    for (const p of photos) {
      if (!bySnag.has(p.snag_id)) bySnag.set(p.snag_id, []);
      bySnag.get(p.snag_id)!.push(photoDto(p));
    }
    res.json({
      server_time: nowIso(),
      meta: { statuses: STATUSES, priorities: PRIORITIES, categories: CATEGORIES, photoKinds: PHOTO_KINDS },
      settings: getSettings(),
      rooms,
      snags: snags.map((s) => ({ ...s, photos: bySnag.get(s.id) ?? [] })),
    });
  }),
);

// Settings (property name etc. used on the PDF cover)
const SETTING_KEYS = ['propertyName', 'address', 'builder', 'preparedBy'] as const;
api.get('/settings', (_req, res) => {
  res.json(getSettings());
});
api.put(
  '/settings',
  wrap((req, res) => {
    const upsert = db.prepare('INSERT INTO settings (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value');
    transaction(() => {
      for (const key of SETTING_KEYS) {
        const v = str(req.body ?? {}, key, 500);
        if (v !== undefined) upsert.run(key, v);
      }
    });
    res.json(getSettings());
  }),
);

// Rooms
api.get('/rooms', (_req, res) => {
  const rows = db
    .prepare(
      `SELECT r.id, r.name, r.floor, r.sort_order,
        COUNT(s.id) AS total,
        SUM(s.status = 'open') AS open,
        SUM(s.status = 'reported') AS reported,
        SUM(s.status = 'fixed') AS fixed,
        SUM(s.status = 'closed') AS closed
      FROM rooms r LEFT JOIN snags s ON s.room_id = r.id
      GROUP BY r.id ORDER BY r.sort_order, r.name`,
    )
    .all() as Array<Record<string, number | string | null>>;
  res.json(
    rows.map((r) => ({
      ...r,
      open: Number(r.open ?? 0),
      reported: Number(r.reported ?? 0),
      fixed: Number(r.fixed ?? 0),
      closed: Number(r.closed ?? 0),
    })),
  );
});

api.post(
  '/rooms',
  wrap((req, res) => {
    const name = str(req.body ?? {}, 'name', 80, true)!;
    const floor = str(req.body ?? {}, 'floor', 80) ?? '';
    const { m } = db.prepare('SELECT COALESCE(MAX(sort_order), 0) AS m FROM rooms').get() as { m: number };
    try {
      const r = db.prepare('INSERT INTO rooms (name, floor, sort_order) VALUES (?, ?, ?)').run(name, floor, m + 10);
      res.status(201).json({ id: Number(r.lastInsertRowid), name, floor });
    } catch (err) {
      if (String(err).includes('UNIQUE')) throw new HttpError(409, `A room called "${name}" already exists`);
      throw err;
    }
  }),
);

api.patch(
  '/rooms/:id',
  wrap((req, res) => {
    const id = intParam(req.params.id);
    const name = str(req.body ?? {}, 'name', 80);
    const floor = str(req.body ?? {}, 'floor', 80);
    const sortOrder = req.body?.sort_order;
    if (name === '') throw new HttpError(400, 'name is required');
    try {
      const r = db
        .prepare(
          `UPDATE rooms SET name = COALESCE(?, name), floor = COALESCE(?, floor),
           sort_order = COALESCE(?, sort_order) WHERE id = ?`,
        )
        .run(name ?? null, floor ?? null, Number.isInteger(sortOrder) ? sortOrder : null, id);
      if (r.changes === 0) throw new HttpError(404, 'Room not found');
    } catch (err) {
      if (String(err).includes('UNIQUE')) throw new HttpError(409, `A room called "${name}" already exists`);
      throw err;
    }
    res.json(db.prepare('SELECT * FROM rooms WHERE id = ?').get(id));
  }),
);

api.delete(
  '/rooms/:id',
  wrap((req, res) => {
    const id = intParam(req.params.id);
    const { n } = db.prepare('SELECT COUNT(*) AS n FROM snags WHERE room_id = ?').get(id) as { n: number };
    if (n > 0) throw new HttpError(409, `This room still has ${n} snag(s). Move or delete them first.`);
    db.prepare('DELETE FROM rooms WHERE id = ?').run(id);
    res.status(204).end();
  }),
);

// Snags
api.get(
  '/snags',
  wrap((req, res) => {
    res.json(querySnags(filterFromQuery(req.query)).map(snagDto));
  }),
);

api.get(
  '/snags/:id',
  wrap((req, res) => {
    res.json(getSnag(intParam(req.params.id)));
  }),
);

api.post(
  '/snags',
  wrap((req, res) => {
    const b = req.body ?? {};
    let uid: string = crypto.randomUUID();
    if (b.uid !== undefined) {
      if (typeof b.uid !== 'string' || !UID_RE.test(b.uid)) throw new HttpError(400, 'invalid uid');
      uid = b.uid;
      // Retried upload of a snag we already have: return it rather than duplicating.
      const existing = db.prepare('SELECT id FROM snags WHERE uid = ?').get(uid) as { id: number } | undefined;
      if (existing) {
        res.status(200).json(getSnag(existing.id));
        return;
      }
    }
    const roomId = intParam(b.room_id, 'room_id');
    if (!db.prepare('SELECT 1 FROM rooms WHERE id = ?').get(roomId)) throw new HttpError(400, 'Unknown room');
    const status = oneOf(b, 'status', STATUSES) ?? 'open';
    const now = clientTime(b.created_at) ?? nowIso();
    const r = db
      .prepare(
        `INSERT INTO snags (uid, room_id, title, description, location, category, priority, status, builder_ref,
          created_at, updated_at, reported_at, fixed_at, closed_at)
         VALUES (:uid, :room_id, :title, :description, :location, :category, :priority, :status, :builder_ref,
          :now, :now, :reported_at, :fixed_at, :closed_at)`,
      )
      .run({
        uid,
        room_id: roomId,
        title: str(b, 'title', 200, true)!,
        description: str(b, 'description', 5000) ?? '',
        location: str(b, 'location', 200) ?? '',
        category: oneOf(b, 'category', CATEGORIES) ?? 'other',
        priority: oneOf(b, 'priority', PRIORITIES) ?? 'medium',
        status,
        builder_ref: str(b, 'builder_ref', 100) ?? '',
        now,
        reported_at: status === 'reported' ? now : null,
        fixed_at: status === 'fixed' || status === 'closed' ? now : null,
        closed_at: status === 'closed' ? now : null,
      });
    res.status(201).json(getSnag(Number(r.lastInsertRowid)));
  }),
);

api.patch(
  '/snags/:id',
  wrap((req, res) => {
    const id = intParam(req.params.id);
    const b = req.body ?? {};
    const roomId = b.room_id === undefined ? undefined : intParam(b.room_id, 'room_id');
    if (roomId && !db.prepare('SELECT 1 FROM rooms WHERE id = ?').get(roomId)) throw new HttpError(400, 'Unknown room');
    const title = str(b, 'title', 200);
    if (title === '') throw new HttpError(400, 'title is required');
    const status = oneOf(b, 'status', STATUSES);
    const r = db
      .prepare(
        `UPDATE snags SET
          room_id = COALESCE(:room_id, room_id),
          title = COALESCE(:title, title),
          description = COALESCE(:description, description),
          location = COALESCE(:location, location),
          category = COALESCE(:category, category),
          priority = COALESCE(:priority, priority),
          status = COALESCE(:status, status),
          builder_ref = COALESCE(:builder_ref, builder_ref),
          updated_at = :now ${statusStamp(status)}
        WHERE id = :id`,
      )
      .run({
        id,
        room_id: roomId ?? null,
        title: title ?? null,
        description: str(b, 'description', 5000) ?? null,
        location: str(b, 'location', 200) ?? null,
        category: oneOf(b, 'category', CATEGORIES) ?? null,
        priority: oneOf(b, 'priority', PRIORITIES) ?? null,
        status: status ?? null,
        builder_ref: str(b, 'builder_ref', 100) ?? null,
        now: nowIso(),
      });
    if (r.changes === 0) throw new HttpError(404, 'Snag not found');
    res.json(getSnag(id));
  }),
);

api.delete(
  '/snags/:id',
  wrap(async (req, res) => {
    const id = intParam(req.params.id);
    const r = db.prepare('DELETE FROM snags WHERE id = ?').run(id);
    if (r.changes === 0) throw new HttpError(404, 'Snag not found');
    await deleteSnagPhotoDir(id);
    res.status(204).end();
  }),
);

// Photos
api.post(
  '/snags/:id/photos',
  upload.array('photos', 12),
  wrap(async (req, res) => {
    const snagId = intParam(req.params.id);
    if (!db.prepare('SELECT 1 FROM snags WHERE id = ?').get(snagId)) throw new HttpError(404, 'Snag not found');
    const kind = oneOf(req.body ?? {}, 'kind', PHOTO_KINDS) ?? 'before';
    const files = (req.files as Express.Multer.File[] | undefined) ?? [];
    if (!files.length) throw new HttpError(400, 'No photos uploaded');
    // Optional client-chosen photo id (single-file uploads only) makes retries idempotent.
    const requestedId = typeof req.body?.id === 'string' && PHOTO_ID_RE.test(req.body.id) && files.length === 1
      ? req.body.id.toLowerCase()
      : undefined;
    if (requestedId && db.prepare('SELECT 1 FROM photos WHERE id = ?').get(requestedId)) {
      res.status(200).json(getSnag(snagId));
      return;
    }
    const takenAt = clientTime(req.body?.created_at);

    const insert = db.prepare(
      'INSERT INTO photos (id, snag_id, kind, caption, width, height, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)',
    );
    for (const file of files) {
      let stored;
      try {
        stored = await storePhoto(snagId, file.buffer, requestedId);
      } catch {
        throw new HttpError(
          415,
          `Couldn't read ${file.originalname || 'image'}. If it's a HEIC photo, try uploading from your phone's browser, or set the camera to "Most Compatible".`,
        );
      }
      insert.run(stored.id, snagId, kind, '', stored.width, stored.height, takenAt ?? nowIso());
    }
    db.prepare('UPDATE snags SET updated_at = ? WHERE id = ?').run(nowIso(), snagId);
    res.status(201).json(getSnag(snagId));
  }),
);

api.patch(
  '/photos/:id',
  wrap((req, res) => {
    const id = String(req.params.id);
    const row = db.prepare('SELECT snag_id FROM photos WHERE id = ?').get(id) as { snag_id: number } | undefined;
    if (!row) throw new HttpError(404, 'Photo not found');
    const kind = oneOf(req.body ?? {}, 'kind', PHOTO_KINDS);
    const caption = str(req.body ?? {}, 'caption', 300);
    db.prepare('UPDATE photos SET kind = COALESCE(?, kind), caption = COALESCE(?, caption) WHERE id = ?').run(
      kind ?? null,
      caption ?? null,
      id,
    );
    res.json(getSnag(row.snag_id));
  }),
);

api.delete(
  '/photos/:id',
  wrap(async (req, res) => {
    const id = String(req.params.id);
    const row = db.prepare('SELECT snag_id FROM photos WHERE id = ?').get(id) as { snag_id: number } | undefined;
    if (!row) throw new HttpError(404, 'Photo not found');
    db.prepare('DELETE FROM photos WHERE id = ?').run(id);
    await deletePhotoFiles(row.snag_id, id);
    res.json(getSnag(row.snag_id));
  }),
);

// Exports
api.get(
  '/export/pdf',
  wrap(async (req, res) => {
    const filter = filterFromQuery(req.query);
    const includePhotos = req.query.photos !== '0';
    await streamPdfReport(res, querySnags(filter), filter, { includePhotos });
  }),
);

api.get(
  '/export/csv',
  wrap((req, res) => {
    streamCsv(res, querySnags(filterFromQuery(req.query)));
  }),
);

api.use((_req, _res, next) => next(new HttpError(404, 'Not found')));

// JSON error handler for the API
api.use((err: unknown, _req: Request, res: Response, _next: NextFunction) => {
  let status = 500;
  let message = 'Something went wrong';
  if (err instanceof HttpError) {
    status = err.status;
    message = err.message;
  } else if (err instanceof multer.MulterError) {
    status = err.code === 'LIMIT_FILE_SIZE' ? 413 : 400;
    message = err.code === 'LIMIT_FILE_SIZE' ? `Photo is larger than ${config.maxUploadMb} MB` : err.message;
  } else if (err && typeof err === 'object' && 'type' in err && (err as { type: string }).type === 'entity.parse.failed') {
    status = 400;
    message = 'Invalid JSON';
  } else {
    console.error(err);
  }
  if (res.headersSent) {
    res.end();
    return;
  }
  res.status(status).json({ error: message });
});
