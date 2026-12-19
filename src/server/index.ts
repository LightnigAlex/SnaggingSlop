import crypto from 'node:crypto';
import path from 'node:path';
import express, { type Request, type Response, type NextFunction } from 'express';
import { config } from './config.js';
import { db } from './db.js';
import { api } from './api.js';

const app = express();
app.disable('x-powered-by');
app.set('trust proxy', true);

// Health check is unauthenticated so the container healthcheck / TrueNAS can probe it.
app.get('/api/health', (_req, res) => {
  db.prepare('SELECT 1').get();
  res.json({ ok: true });
});

// Optional HTTP basic auth (set AUTH_USER + AUTH_PASSWORD).
function safeEqual(a: string, b: string): boolean {
  const ha = crypto.createHash('sha256').update(a).digest();
  const hb = crypto.createHash('sha256').update(b).digest();
  return crypto.timingSafeEqual(ha, hb);
}
if (config.authUser && config.authPassword) {
  app.use((req: Request, res: Response, next: NextFunction) => {
    const header = req.headers.authorization ?? '';
    if (header.startsWith('Basic ')) {
      const decoded = Buffer.from(header.slice(6), 'base64').toString('utf8');
      const idx = decoded.indexOf(':');
      const user = decoded.slice(0, idx);
      const pass = decoded.slice(idx + 1);
      if (idx > 0 && safeEqual(user, config.authUser!) && safeEqual(pass, config.authPassword!)) return next();
    }
    res.setHeader('WWW-Authenticate', 'Basic realm="Snagging", charset="UTF-8"');
    res.status(401).send('Authentication required');
  });
}

app.use('/api', api);

// Photos are immutable (new uploads get new UUIDs) so cache them hard.
app.use(
  '/photos',
  express.static(config.photosDir, { immutable: true, maxAge: '365d', index: false, dotfiles: 'deny' }),
);

app.use(
  express.static(config.publicDir, {
    index: 'index.html',
    setHeaders: (res, filePath) => {
      if (filePath.endsWith('.html') || filePath.endsWith('.js') || filePath.endsWith('.css')) {
        res.setHeader('Cache-Control', 'no-cache');
      }
    },
  }),
);

// SPA fallback
app.get(/^\/(?!api\/|photos\/).*/, (_req, res) => {
  res.sendFile(path.join(config.publicDir, 'index.html'));
});

const server = app.listen(config.port, () => {
  console.log(`Snagging app listening on :${config.port}`);
  console.log(`  database: ${config.dbDir}`);
  console.log(`  photos:   ${config.photosDir}`);
  console.log(`  auth:     ${config.authUser ? 'basic auth enabled' : 'disabled (set AUTH_USER / AUTH_PASSWORD to enable)'}`);
});

function shutdown() {
  server.close(() => {
    db.close();
    process.exit(0);
  });
  setTimeout(() => process.exit(0), 5000).unref();
}
process.on('SIGTERM', shutdown);
process.on('SIGINT', shutdown);
