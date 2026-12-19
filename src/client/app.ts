// Snagging app front end: a tiny hash-routed SPA, no framework.

type Status = 'open' | 'reported' | 'fixed' | 'closed';
type Priority = 'low' | 'medium' | 'high';

interface Room {
  id: number;
  name: string;
  floor: string;
  sort_order: number;
  total: number;
  open: number;
  reported: number;
  fixed: number;
  closed: number;
}
interface Photo {
  id: string;
  snag_id: number;
  kind: 'before' | 'after';
  caption: string;
  url: string;
  thumb_url: string;
}
interface Snag {
  id: number;
  room_id: number;
  room_name: string;
  title: string;
  description: string;
  location: string;
  category: string;
  priority: Priority;
  status: Status;
  builder_ref: string;
  created_at: string;
  updated_at: string;
  reported_at: string | null;
  fixed_at: string | null;
  closed_at: string | null;
  photo_count: number;
  thumb_url: string | null;
  photos?: Photo[];
}
interface Meta {
  statuses: Status[];
  priorities: Priority[];
  categories: string[];
}
type Settings = Record<'propertyName' | 'address' | 'builder' | 'preparedBy', string>;

const STATUS_LABEL: Record<Status, string> = { open: 'Open', reported: 'Reported', fixed: 'Fixed', closed: 'Closed' };
const STATUS_HELP: Record<Status, string> = {
  open: 'Found, not yet reported to the builder',
  reported: 'Reported to the builder, awaiting fix',
  fixed: 'Builder says fixed — needs checking',
  closed: 'Checked and signed off',
};
const PRIORITY_LABEL: Record<Priority, string> = { high: 'High', medium: 'Medium', low: 'Low' };

// ------------------------------------------------------------------ helpers

/** Present when running inside the Android app (see android/…/MainActivity.kt). */
interface AndroidBridge {
  share(title: string, text: string): void;
  openServerSettings(): void;
  serverUrl(): string;
  version(): string;
}
const android = (window as unknown as { SnagsAndroid?: AndroidBridge }).SnagsAndroid;

/** Clipboard API only exists on https/localhost, so fall back for http://NAS-IP. */
async function copyText(text: string): Promise<boolean> {
  try {
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(text);
      return true;
    }
  } catch {
    /* fall through */
  }
  const ta = document.createElement('textarea');
  ta.value = text;
  ta.setAttribute('readonly', '');
  ta.style.cssText = 'position:fixed;top:0;left:0;opacity:0';
  document.body.appendChild(ta);
  ta.select();
  ta.setSelectionRange(0, text.length);
  let ok = false;
  try {
    ok = document.execCommand('copy');
  } catch {
    ok = false;
  }
  ta.remove();
  return ok;
}

const $ = <T extends Element = HTMLElement>(sel: string, root: ParentNode = document) => root.querySelector(sel) as T;
const $$ = <T extends Element = HTMLElement>(sel: string, root: ParentNode = document) =>
  Array.from(root.querySelectorAll(sel)) as T[];

function esc(v: unknown): string {
  return String(v ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]!);
}
const cap = (s: string) => s.charAt(0).toUpperCase() + s.slice(1);
const fmtDate = (iso: string | null) =>
  iso ? new Date(iso).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' }) : '—';

async function api<T = unknown>(path: string, opts: RequestInit & { json?: unknown } = {}): Promise<T> {
  const init: RequestInit = { ...opts, headers: { ...(opts.headers ?? {}) } };
  if (opts.json !== undefined) {
    init.body = JSON.stringify(opts.json);
    (init.headers as Record<string, string>)['Content-Type'] = 'application/json';
  }
  const res = await fetch(`/api${path}`, init);
  if (res.status === 204) return undefined as T;
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error((data as { error?: string }).error || `Request failed (${res.status})`);
  return data as T;
}

let toastTimer = 0;
function toast(msg: string, isError = false) {
  const el = $('#toast');
  el.textContent = msg;
  el.className = isError ? 'error' : '';
  el.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = window.setTimeout(() => (el.hidden = true), isError ? 4500 : 2200);
}
const fail = (err: unknown) => toast(err instanceof Error ? err.message : String(err), true);

const ICON = {
  camera:
    '<svg viewBox="0 0 24 24"><path d="M4 8h3l2-3h6l2 3h3a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1z" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round"/><circle cx="12" cy="13.5" r="3.5" fill="none" stroke="currentColor" stroke-width="1.8"/></svg>',
  gallery:
    '<svg viewBox="0 0 24 24"><rect x="3" y="4" width="18" height="16" rx="2" fill="none" stroke="currentColor" stroke-width="1.8"/><circle cx="9" cy="10" r="2" fill="currentColor"/><path d="M3 17l5-5 4 4 3-3 6 6" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round"/></svg>',
  chev: '<svg class="chev" viewBox="0 0 24 24" width="20" height="20"><path d="M9 6l6 6-6 6" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/></svg>',
  image:
    '<svg viewBox="0 0 24 24" width="24" height="24"><rect x="3" y="4" width="18" height="16" rx="2" fill="none" stroke="currentColor" stroke-width="1.6"/><path d="M3 17l5-5 4 4 3-3 6 6" fill="none" stroke="currentColor" stroke-width="1.6"/></svg>',
};

/**
 * Downscale and re-encode on the phone before upload. Saves mobile data and
 * converts iPhone HEIC to JPEG (the browser can decode it even if the server can't).
 */
async function prepareImage(file: File): Promise<Blob> {
  try {
    const bmp = await createImageBitmap(file, { imageOrientation: 'from-image' } as ImageBitmapOptions);
    const max = 2560;
    const scale = Math.min(1, max / Math.max(bmp.width, bmp.height));
    const canvas = document.createElement('canvas');
    canvas.width = Math.round(bmp.width * scale);
    canvas.height = Math.round(bmp.height * scale);
    canvas.getContext('2d')!.drawImage(bmp, 0, 0, canvas.width, canvas.height);
    bmp.close?.();
    const blob = await new Promise<Blob | null>((r) => canvas.toBlob(r, 'image/jpeg', 0.88));
    return blob ?? file;
  } catch {
    return file; // let the server have a go
  }
}

async function uploadPhotos(snagId: number, files: File[], kind: 'before' | 'after', onProgress?: (i: number) => void) {
  let snag: Snag | undefined;
  for (let i = 0; i < files.length; i++) {
    onProgress?.(i);
    const blob = await prepareImage(files[i]);
    const fd = new FormData();
    fd.append('kind', kind);
    fd.append('photos', blob, (files[i].name || 'photo').replace(/\.\w+$/, '') + '.jpg');
    snag = await api<Snag>(`/snags/${snagId}/photos`, { method: 'POST', body: fd });
  }
  return snag;
}

function photoInputs(id: string) {
  return `
    <input type="file" accept="image/*" capture="environment" id="${id}-camera" hidden>
    <input type="file" accept="image/*" multiple id="${id}-library" hidden>`;
}

// ------------------------------------------------------------------ state

let meta: Meta = { statuses: ['open', 'reported', 'fixed', 'closed'], priorities: ['low', 'medium', 'high'], categories: ['other'] };
let rooms: Room[] = [];
let settings: Settings = { propertyName: 'My New Build', address: '', builder: '', preparedBy: '' };
let navDepth = 0;
let skipDepth = false;
/** Navigate without adding a history entry (e.g. form -> saved snag). */
function replaceRoute(hash: string) {
  if (location.hash === hash) return void route();
  skipDepth = true;
  location.replace(hash);
}

async function loadRooms() {
  rooms = await api<Room[]>('/rooms');
  return rooms;
}

// ------------------------------------------------------------------ layout

interface ViewOpts {
  title: string;
  tab?: 'home' | 'snags' | 'export' | 'settings';
  back?: string; // fallback route if there's no history
  actions?: string;
  fab?: string | null; // href, or null to hide
}
let backFallback = '#/';

function frame(opts: ViewOpts, html: string): HTMLElement {
  document.title = opts.title === 'Snags' ? 'Snags' : `${opts.title} · Snags`;
  $('#page-title').textContent = opts.title;
  const back = $('#back');
  back.hidden = !opts.back;
  backFallback = opts.back ?? '#/';
  $('#top-actions').innerHTML = opts.actions ?? '';
  const fab = $<HTMLAnchorElement>('#fab');
  fab.hidden = opts.fab === null;
  fab.href = opts.fab ?? '#/snag/new';
  $$('.tabbar a').forEach((a) => a.classList.toggle('active', a.dataset.tab === opts.tab));
  const view = $('#view');
  view.innerHTML = html;
  window.scrollTo(0, 0);
  return view;
}

function loading() {
  $('#view').innerHTML = '<div class="spinner"></div>';
}

// ------------------------------------------------------------------ views

function snagRow(s: Snag, showRoom = true): string {
  const thumb = s.thumb_url
    ? `<img class="thumb" src="${esc(s.thumb_url)}" alt="" loading="lazy">`
    : `<div class="thumb placeholder">${ICON.image}</div>`;
  const sub = [showRoom ? s.room_name : '', s.location].filter(Boolean).join(' · ');
  return `
    <a href="#/snag/${s.id}">
      ${thumb}
      <div class="grow">
        <div class="ellipsis"><span class="prio ${s.priority}" title="${PRIORITY_LABEL[s.priority]} priority"></span><b>${esc(s.title)}</b></div>
        <div class="sub ellipsis">#${s.id}${sub ? ' · ' + esc(sub) : ''}${s.photo_count ? ` · ${s.photo_count} 📷` : ''}</div>
      </div>
      <span class="pill ${s.status}">${STATUS_LABEL[s.status]}</span>
    </a>`;
}

async function viewHome() {
  loading();
  await loadRooms();
  const t = rooms.reduce(
    (a, r) => ({ open: a.open + r.open, reported: a.reported + r.reported, fixed: a.fixed + r.fixed, closed: a.closed + r.closed }),
    { open: 0, reported: 0, fixed: 0, closed: 0 },
  );
  const floors = new Map<string, Room[]>();
  for (const r of rooms) {
    const f = r.floor || 'Other';
    if (!floors.has(f)) floors.set(f, []);
    floors.get(f)!.push(r);
  }
  const roomRow = (r: Room) => {
    const outstanding = r.open + r.reported;
    let sub = 'No snags yet';
    if (r.total) {
      const parts = (['open', 'reported', 'fixed', 'closed'] as Status[]).filter((s) => r[s]).map((s) => `${r[s]} ${s}`);
      sub = parts.join(' · ');
    }
    const badges = [
      r.open ? `<span class="count open">${r.open}</span>` : '',
      r.reported ? `<span class="count reported">${r.reported}</span>` : '',
      r.fixed ? `<span class="count fixed">${r.fixed}</span>` : '',
      r.total && !outstanding && !r.fixed ? `<span class="count done">✓</span>` : '',
    ].join('');
    return `
      <a href="#/room/${r.id}">
        <div class="grow"><b>${esc(r.name)}</b><div class="sub">${sub}</div></div>
        <div class="badges">${badges}</div>${ICON.chev}
      </a>`;
  };
  frame(
    { title: settings.propertyName || 'Snags', tab: 'home' },
    `
    <div class="stats">
      ${(['open', 'reported', 'fixed', 'closed'] as Status[])
        .map((s) => `<a class="stat ${s}" href="#/snags?status=${s}"><b>${t[s]}</b><span>${STATUS_LABEL[s]}</span></a>`)
        .join('')}
    </div>
    ${[...floors.entries()]
      .map(([floor, rs]) => `<div class="section-title">${esc(floor)}</div><div class="card list">${rs.map(roomRow).join('')}</div>`)
      .join('')}
    <p class="hint">Rooms can be added, renamed or moved between floors in Settings.</p>`,
  );
}

const FILTERS: Array<{ key: string; label: string; statuses: Status[] }> = [
  { key: 'outstanding', label: 'Outstanding', statuses: ['open', 'reported'] },
  { key: 'open', label: 'Open', statuses: ['open'] },
  { key: 'reported', label: 'Reported', statuses: ['reported'] },
  { key: 'fixed', label: 'To check', statuses: ['fixed'] },
  { key: 'closed', label: 'Closed', statuses: ['closed'] },
  { key: 'all', label: 'All', statuses: [] },
];

async function viewList(query: URLSearchParams, roomId?: number) {
  loading();
  if (!rooms.length) await loadRooms();
  const room = roomId ? rooms.find((r) => r.id === roomId) : undefined;
  if (roomId && !room) return viewNotFound();

  let filterKey = query.get('status') ?? (roomId ? 'all' : 'outstanding');
  if (!FILTERS.some((f) => f.key === filterKey)) filterKey = 'all';
  let q = query.get('q') ?? '';

  const pdfParams = () => {
    const p = new URLSearchParams();
    if (roomId) p.set('room', String(roomId));
    const f = FILTERS.find((x) => x.key === filterKey)!;
    if (f.statuses.length) p.set('status', f.statuses.join(','));
    if (q) p.set('q', q);
    return p.toString();
  };

  const view = frame(
    {
      title: room ? room.name : 'All snags',
      tab: room ? 'home' : 'snags',
      back: room ? '#/' : undefined,
      fab: room ? `#/snag/new?room=${room.id}` : '#/snag/new',
      actions: `<a class="icon-btn" id="list-pdf" target="_blank" rel="noopener">PDF</a>`,
    },
    `
    <input class="search" type="search" placeholder="Search snags…" value="${esc(q)}" enterkeyhint="search">
    <div class="chips">${FILTERS.map((f) => `<button class="chip" data-f="${f.key}">${f.label}</button>`).join('')}</div>
    <div id="results"><div class="spinner"></div></div>`,
  );

  const pdfLink = $<HTMLAnchorElement>('#list-pdf');
  let seq = 0;
  const refresh = async () => {
    const my = ++seq;
    $$('.chip', view).forEach((c) => c.classList.toggle('on', c.dataset.f === filterKey));
    pdfLink.href = `/api/export/pdf?${pdfParams()}`;
    // keep the URL in sync so back/refresh restores the same filter
    const hq = new URLSearchParams();
    if (filterKey !== (roomId ? 'all' : 'outstanding')) hq.set('status', filterKey);
    if (q) hq.set('q', q);
    const base = roomId ? `#/room/${roomId}` : '#/snags';
    history.replaceState(null, '', base + (hq.toString() ? `?${hq}` : ''));

    const p = new URLSearchParams();
    if (roomId) p.set('room', String(roomId));
    const f = FILTERS.find((x) => x.key === filterKey)!;
    if (f.statuses.length) p.set('status', f.statuses.join(','));
    if (q) p.set('q', q);
    try {
      const snags = await api<Snag[]>(`/snags?${p}`);
      if (my !== seq) return;
      $('#results', view).innerHTML = snags.length
        ? `<div class="card list">${snags.map((s) => snagRow(s, !roomId)).join('')}</div>
           <p class="hint">${snags.length} snag${snags.length === 1 ? '' : 's'}</p>`
        : `<div class="empty">${q || filterKey !== 'all' ? 'Nothing matches this filter.' : 'No snags here yet.<br>Tap <b>+</b> to log one.'}</div>`;
    } catch (err) {
      fail(err);
    }
  };

  $$('.chip', view).forEach((c) =>
    c.addEventListener('click', () => {
      filterKey = c.dataset.f!;
      c.scrollIntoView({ inline: 'center', block: 'nearest', behavior: 'smooth' });
      refresh();
    }),
  );
  let debounce = 0;
  $<HTMLInputElement>('.search', view).addEventListener('input', (e) => {
    q = (e.target as HTMLInputElement).value.trim();
    clearTimeout(debounce);
    debounce = window.setTimeout(refresh, 250);
  });
  await refresh();
}

// ---- lightbox
let lbPhotos: Photo[] = [];
let lbIndex = 0;
function openLightbox(photos: Photo[], index: number) {
  lbPhotos = photos;
  lbIndex = index;
  showLightboxPhoto();
  $('#lightbox').hidden = false;
}
function showLightboxPhoto() {
  const p = lbPhotos[lbIndex];
  if (!p) return;
  $<HTMLImageElement>('#lightbox img').src = p.url;
  $('.lb-caption').textContent = `${cap(p.kind)}${p.caption ? ' – ' + p.caption : ''}  (${lbIndex + 1}/${lbPhotos.length})`;
  $('.lb-prev').hidden = $('.lb-next').hidden = lbPhotos.length < 2;
}
function stepLightbox(d: number) {
  lbIndex = (lbIndex + d + lbPhotos.length) % lbPhotos.length;
  showLightboxPhoto();
}
function initLightbox() {
  const lb = $('#lightbox');
  $('.lb-close').addEventListener('click', () => (lb.hidden = true));
  $('.lb-prev').addEventListener('click', () => stepLightbox(-1));
  $('.lb-next').addEventListener('click', () => stepLightbox(1));
  lb.addEventListener('click', (e) => {
    if (e.target === lb) lb.hidden = true;
  });
  let x0 = 0;
  lb.addEventListener('touchstart', (e) => (x0 = e.touches[0].clientX), { passive: true });
  lb.addEventListener('touchend', (e) => {
    const dx = e.changedTouches[0].clientX - x0;
    if (Math.abs(dx) > 50 && lbPhotos.length > 1) stepLightbox(dx < 0 ? 1 : -1);
  });
  document.addEventListener('keydown', (e) => {
    if (lb.hidden) return;
    if (e.key === 'Escape') lb.hidden = true;
    if (e.key === 'ArrowLeft') stepLightbox(-1);
    if (e.key === 'ArrowRight') stepLightbox(1);
  });
}

async function viewSnag(id: number) {
  loading();
  let snag: Snag;
  try {
    snag = await api<Snag>(`/snags/${id}`);
  } catch {
    return viewNotFound();
  }

  const render = () => {
    const photos = snag.photos ?? [];
    const hero = photos[0];
    const defaultKind = snag.status === 'fixed' || snag.status === 'closed' ? 'after' : 'before';
    const view = frame(
      {
        title: `Snag #${snag.id}`,
        back: `#/room/${snag.room_id}`,
        tab: 'snags',
        fab: null,
        actions: `<a class="icon-btn" href="#/snag/${snag.id}/edit">Edit</a>`,
      },
      `
      <div class="card">
        ${hero ? `<img class="hero" src="${esc(hero.url)}" alt="" data-lb="0">` : ''}
        <div class="detail-body">
          <span class="pill ${snag.status}">${STATUS_LABEL[snag.status]}</span>
          <h2>${esc(snag.title)}</h2>
          <div class="sub"><a href="#/room/${snag.room_id}">${esc(snag.room_name)}</a>${snag.location ? ' · ' + esc(snag.location) : ''}</div>
          ${snag.description ? `<p class="desc">${esc(snag.description)}</p>` : ''}
          <dl class="kv">
            <dt>Priority</dt><dd><span class="prio ${snag.priority}"></span>${PRIORITY_LABEL[snag.priority]}</dd>
            <dt>Category</dt><dd>${esc(cap(snag.category))}</dd>
            ${snag.builder_ref ? `<dt>Builder ref</dt><dd>${esc(snag.builder_ref)}</dd>` : ''}
            <dt>Raised</dt><dd>${fmtDate(snag.created_at)}</dd>
            ${snag.reported_at ? `<dt>Reported</dt><dd>${fmtDate(snag.reported_at)}</dd>` : ''}
            ${snag.fixed_at ? `<dt>Fixed</dt><dd>${fmtDate(snag.fixed_at)}</dd>` : ''}
            ${snag.closed_at ? `<dt>Closed</dt><dd>${fmtDate(snag.closed_at)}</dd>` : ''}
          </dl>
        </div>
      </div>

      <div class="section-title">Status</div>
      <div class="seg" id="status-seg">
        ${meta.statuses.map((s) => `<button data-v="${s}" class="${s === snag.status ? 'on' : ''}">${STATUS_LABEL[s]}</button>`).join('')}
      </div>
      <p class="hint">${STATUS_HELP[snag.status]}</p>

      <div class="section-title">Photos (${photos.length})</div>
      <div class="photos">
        ${photos
          .map(
            (p, i) => `
          <div class="photo">
            <img src="${esc(p.thumb_url)}" alt="" loading="lazy" data-lb="${i}">
            <button class="tag ${p.kind}" data-kind="${p.id}" title="Tap to switch before/after">${p.kind}</button>
            <button class="del" data-del="${p.id}" aria-label="Delete photo">&times;</button>
          </div>`,
          )
          .join('')}
        <button class="add-photo" data-pick="camera">${ICON.camera}Take photo</button>
        <button class="add-photo" data-pick="library">${ICON.gallery}Choose photos</button>
      </div>
      ${photoInputs('snag')}
      <div class="field" style="margin-top:10px">
        <label for="photo-kind">New photos are</label>
        <div class="seg" id="kind-seg">
          <button data-v="before" class="${defaultKind === 'before' ? 'on' : ''}">Before (the snag)</button>
          <button data-v="after" class="${defaultKind === 'after' ? 'on' : ''}">After (fixed)</button>
        </div>
      </div>

      <div class="section-title">Share</div>
      <div class="btn-row">
        <a class="btn secondary" href="/api/export/pdf?ids=${snag.id}" target="_blank" rel="noopener">PDF of this snag</a>
        <button class="btn secondary" id="copy-text">${android || 'share' in navigator ? 'Share as text' : 'Copy as text'}</button>
      </div>

      <div style="margin-top:28px"><button class="btn danger" id="delete">Delete snag</button></div>`,
    );

    let kind: 'before' | 'after' = defaultKind;
    $$('#kind-seg button', view).forEach((b) =>
      b.addEventListener('click', () => {
        kind = b.dataset.v as 'before' | 'after';
        $$('#kind-seg button', view).forEach((x) => x.classList.toggle('on', x === b));
      }),
    );

    $$('[data-lb]', view).forEach((img) => img.addEventListener('click', () => openLightbox(photos, Number(img.dataset.lb))));

    $$('#status-seg button', view).forEach((b) =>
      b.addEventListener('click', async () => {
        const status = b.dataset.v as Status;
        if (status === snag.status) return;
        try {
          snag = await api<Snag>(`/snags/${snag.id}`, { method: 'PATCH', json: { status } });
          toast(`Marked as ${STATUS_LABEL[status].toLowerCase()}`);
          render();
        } catch (err) {
          fail(err);
        }
      }),
    );

    $$('[data-kind]', view).forEach((b) =>
      b.addEventListener('click', async () => {
        const p = photos.find((x) => x.id === b.dataset.kind)!;
        try {
          snag = await api<Snag>(`/photos/${p.id}`, { method: 'PATCH', json: { kind: p.kind === 'before' ? 'after' : 'before' } });
          render();
        } catch (err) {
          fail(err);
        }
      }),
    );

    $$('[data-del]', view).forEach((b) =>
      b.addEventListener('click', async () => {
        if (!confirm('Delete this photo?')) return;
        try {
          snag = await api<Snag>(`/photos/${b.dataset.del}`, { method: 'DELETE' });
          render();
        } catch (err) {
          fail(err);
        }
      }),
    );

    const onFiles = async (input: HTMLInputElement) => {
      const files = Array.from(input.files ?? []);
      input.value = '';
      if (!files.length) return;
      try {
        const updated = await uploadPhotos(snag.id, files, kind, (i) => toast(`Uploading photo ${i + 1} of ${files.length}…`));
        if (updated) snag = updated;
        toast(files.length === 1 ? 'Photo added' : `${files.length} photos added`);
        render();
      } catch (err) {
        fail(err);
      }
    };
    $$('[data-pick]', view).forEach((b) =>
      b.addEventListener('click', () => $<HTMLInputElement>(`#snag-${b.dataset.pick}`).click()),
    );
    $$<HTMLInputElement>('input[type=file]', view).forEach((i) => i.addEventListener('change', () => onFiles(i)));

    $('#copy-text', view).addEventListener('click', async () => {
      const text = [
        `Snag #${snag.id}: ${snag.title}`,
        `Room: ${snag.room_name}${snag.location ? ` (${snag.location})` : ''}`,
        `Priority: ${PRIORITY_LABEL[snag.priority]} · Category: ${cap(snag.category)} · Status: ${STATUS_LABEL[snag.status]}`,
        snag.builder_ref ? `Builder ref: ${snag.builder_ref}` : '',
        snag.description,
      ].filter(Boolean).join('\n');
      if (android) return android.share(`Snag #${snag.id}`, text);
      if ('share' in navigator) {
        try {
          await navigator.share({ title: `Snag #${snag.id}`, text });
          return;
        } catch (err) {
          if (err instanceof DOMException && err.name === 'AbortError') return; // user cancelled
        }
      }
      toast((await copyText(text)) ? 'Copied to clipboard' : "Couldn't copy on this device", false);
    });

    $('#delete', view).addEventListener('click', async () => {
      if (!confirm(`Delete snag #${snag.id} and its ${photos.length} photo(s)? This can't be undone.`)) return;
      try {
        await api(`/snags/${snag.id}`, { method: 'DELETE' });
        toast('Snag deleted');
        replaceRoute(`#/room/${snag.room_id}`);
      } catch (err) {
        fail(err);
      }
    });
  };
  render();
}

async function viewForm(id: number | null, query: URLSearchParams) {
  loading();
  if (!rooms.length) await loadRooms();
  let snag: Partial<Snag> = { priority: 'medium', status: 'open', category: 'other' };
  if (id) {
    try {
      snag = await api<Snag>(`/snags/${id}`);
    } catch {
      return viewNotFound();
    }
  } else {
    const r = Number(query.get('room'));
    if (r) snag.room_id = r;
    const last = sessionStorage.getItem('lastRoom');
    if (!snag.room_id && last) snag.room_id = Number(last);
  }

  const pending: File[] = [];
  const floors = [...new Set(rooms.map((r) => r.floor || 'Other'))];
  const roomOptions = floors
    .map(
      (f) =>
        `<optgroup label="${esc(f)}">${rooms
          .filter((r) => (r.floor || 'Other') === f)
          .map((r) => `<option value="${r.id}" ${r.id === snag.room_id ? 'selected' : ''}>${esc(r.name)}</option>`)
          .join('')}</optgroup>`,
    )
    .join('');

  const view = frame(
    {
      title: id ? `Edit snag #${id}` : 'New snag',
      back: id ? `#/snag/${id}` : snag.room_id ? `#/room/${snag.room_id}` : '#/',
      tab: id ? 'snags' : undefined,
      fab: null,
    },
    `
    <form class="form" id="snag-form" novalidate>
      <div class="field">
        <label for="room">Room</label>
        <select id="room" name="room_id" required>${snag.room_id ? '' : '<option value="">Choose a room…</option>'}${roomOptions}</select>
      </div>
      <div class="field">
        <label for="title">What's wrong?</label>
        <input id="title" name="title" required maxlength="200" placeholder="e.g. Scuffed skirting by door" value="${esc(snag.title)}" autocomplete="off" enterkeyhint="next">
      </div>
      <div class="field">
        <label for="location">Where in the room <span class="sub">(optional)</span></label>
        <input id="location" name="location" maxlength="200" placeholder="e.g. Left of window, behind door" value="${esc(snag.location)}" autocomplete="off">
      </div>
      ${
        id
          ? ''
          : `
      <div>
        <span class="label">Photos</span>
        <div class="photos" id="pending"></div>
        ${photoInputs('new')}
      </div>`
      }
      <div class="field">
        <span class="label">Priority</span>
        <div class="seg" id="priority">${(['low', 'medium', 'high'] as Priority[])
          .map((p) => `<button type="button" data-v="${p}" class="${p === snag.priority ? 'on' : ''}">${PRIORITY_LABEL[p]}</button>`)
          .join('')}</div>
      </div>
      <div class="field">
        <label for="category">Category</label>
        <select id="category" name="category">${meta.categories
          .map((c) => `<option value="${esc(c)}" ${c === snag.category ? 'selected' : ''}>${esc(cap(c))}</option>`)
          .join('')}</select>
      </div>
      <div class="field">
        <span class="label">Status</span>
        <div class="seg" id="status">${meta.statuses
          .map((s) => `<button type="button" data-v="${s}" class="${s === snag.status ? 'on' : ''}">${STATUS_LABEL[s]}</button>`)
          .join('')}</div>
      </div>
      <div class="field">
        <label for="description">Details <span class="sub">(optional)</span></label>
        <textarea id="description" name="description" maxlength="5000" placeholder="Anything the builder needs to know">${esc(snag.description)}</textarea>
      </div>
      <div class="field">
        <label for="builder_ref">Builder's reference <span class="sub">(optional)</span></label>
        <input id="builder_ref" name="builder_ref" maxlength="100" placeholder="Ticket / job number" value="${esc(snag.builder_ref)}" autocomplete="off">
      </div>
      <button class="btn" type="submit" id="save">${id ? 'Save changes' : 'Save snag'}</button>
      ${id ? '' : '<button class="btn secondary" type="button" id="save-another">Save &amp; add another</button>'}
    </form>`,
  );

  const segValue: Record<string, string> = { priority: snag.priority!, status: snag.status! };
  for (const name of ['priority', 'status']) {
    $$(`#${name} button`, view).forEach((b) =>
      b.addEventListener('click', () => {
        segValue[name] = b.dataset.v!;
        $$(`#${name} button`, view).forEach((x) => x.classList.toggle('on', x === b));
      }),
    );
  }

  const renderPending = () => {
    const box = $('#pending', view);
    if (!box) return;
    box.innerHTML =
      pending
        .map(
          (f, i) => `
        <div class="photo pending">
          <img src="${URL.createObjectURL(f)}" alt="">
          <button type="button" class="del" data-rm="${i}" aria-label="Remove">&times;</button>
        </div>`,
        )
        .join('') +
      `<button type="button" class="add-photo" data-pick="camera">${ICON.camera}Take photo</button>
       <button type="button" class="add-photo" data-pick="library">${ICON.gallery}Choose photos</button>`;
    $$('[data-rm]', box).forEach((b) =>
      b.addEventListener('click', () => {
        pending.splice(Number(b.dataset.rm), 1);
        renderPending();
      }),
    );
    $$('[data-pick]', box).forEach((b) => b.addEventListener('click', () => $<HTMLInputElement>(`#new-${b.dataset.pick}`).click()));
  };
  if (!id) {
    renderPending();
    $$<HTMLInputElement>('input[type=file]', view).forEach((input) =>
      input.addEventListener('change', () => {
        pending.push(...Array.from(input.files ?? []));
        input.value = '';
        renderPending();
      }),
    );
  }

  const form = $<HTMLFormElement>('#snag-form', view);
  const submit = async (another: boolean) => {
    const data = new FormData(form);
    const body = {
      room_id: Number(data.get('room_id')),
      title: String(data.get('title') ?? '').trim(),
      location: String(data.get('location') ?? ''),
      category: String(data.get('category') ?? 'other'),
      description: String(data.get('description') ?? ''),
      builder_ref: String(data.get('builder_ref') ?? ''),
      priority: segValue.priority,
      status: segValue.status,
    };
    if (!body.room_id) return toast('Please choose a room', true);
    if (!body.title) {
      $<HTMLInputElement>('#title', view).focus();
      return toast('Please describe the snag', true);
    }
    const buttons = $$<HTMLButtonElement>('button[type=submit], #save-another', view);
    buttons.forEach((b) => (b.disabled = true));
    try {
      const saved = id
        ? await api<Snag>(`/snags/${id}`, { method: 'PATCH', json: body })
        : await api<Snag>('/snags', { method: 'POST', json: body });
      sessionStorage.setItem('lastRoom', String(body.room_id));
      if (pending.length) {
        const kind = body.status === 'fixed' || body.status === 'closed' ? 'after' : 'before';
        try {
          await uploadPhotos(saved.id, pending, kind, (i) => toast(`Uploading photo ${i + 1} of ${pending.length}…`));
        } catch (err) {
          fail(err);
          replaceRoute(`#/snag/${saved.id}`);
          return;
        }
      }
      rooms = []; // counts changed
      toast(id ? 'Saved' : `Snag #${saved.id} logged`);
      if (another) {
        // re-render a fresh form for the same room
        replaceRoute(`#/snag/new?room=${body.room_id}`);
      } else {
        replaceRoute(`#/snag/${saved.id}`);
      }
    } catch (err) {
      fail(err);
      buttons.forEach((b) => (b.disabled = false));
    }
  };
  form.addEventListener('submit', (e) => {
    e.preventDefault();
    submit(false);
  });
  $('#save-another', view)?.addEventListener('click', () => submit(true));
  if (!id) setTimeout(() => $<HTMLInputElement>('#title', view).focus({ preventScroll: true }), 50);
}

async function viewExport() {
  loading();
  await loadRooms();
  const view = frame(
    { title: 'Export', tab: 'export', fab: null },
    `
    <div class="section-title">Statuses to include</div>
    <div class="card check-list" id="ex-status">
      ${meta.statuses
        .map(
          (s) =>
            `<label><input type="checkbox" value="${s}" ${s === 'open' || s === 'reported' ? 'checked' : ''}>
             <span class="grow"><b>${STATUS_LABEL[s]}</b><div class="sub">${STATUS_HELP[s]}</div></span></label>`,
        )
        .join('')}
    </div>

    <div class="section-title">Rooms</div>
    <div class="chips"><button class="chip" id="all-rooms">Select all</button><button class="chip" id="no-rooms">Select none</button></div>
    <div class="card check-list" id="ex-rooms">
      ${rooms
        .map(
          (r) =>
            `<label><input type="checkbox" value="${r.id}" checked><span class="grow">${esc(r.name)}</span><span class="sub">${r.total}</span></label>`,
        )
        .join('')}
    </div>

    <div class="section-title">Options</div>
    <div class="card check-list">
      <label><input type="checkbox" id="ex-photos" checked><span class="grow"><b>Include photos</b><div class="sub">Untick for a smaller, text-only PDF</div></span></label>
    </div>

    <div style="display:grid;gap:10px;margin-top:18px">
      <a class="btn" id="ex-pdf" target="_blank" rel="noopener">Download PDF report</a>
      <a class="btn secondary" id="ex-csv">Download spreadsheet (CSV)</a>
    </div>
    <p class="hint" id="ex-hint"></p>`,
  );

  const update = () => {
    const st = $$<HTMLInputElement>('#ex-status input:checked', view).map((i) => i.value);
    const allRooms = $$<HTMLInputElement>('#ex-rooms input', view);
    const rs = allRooms.filter((i) => i.checked).map((i) => i.value);
    const p = new URLSearchParams();
    if (st.length && st.length < meta.statuses.length) p.set('status', st.join(','));
    if (rs.length < allRooms.length) p.set('room', rs.join(','));
    const pdf = new URLSearchParams(p);
    if (!$<HTMLInputElement>('#ex-photos', view).checked) pdf.set('photos', '0');
    $<HTMLAnchorElement>('#ex-pdf', view).href = `/api/export/pdf?${pdf}`;
    $<HTMLAnchorElement>('#ex-csv', view).href = `/api/export/csv?${p}`;
    const nothing = !st.length || !rs.length;
    $('#ex-hint', view).textContent = nothing ? 'Select at least one status and one room.' : '';
    $$<HTMLAnchorElement>('#ex-pdf, #ex-csv', view).forEach((a) => (a.style.pointerEvents = nothing ? 'none' : ''));
    $$<HTMLAnchorElement>('#ex-pdf, #ex-csv', view).forEach((a) => (a.style.opacity = nothing ? '.5' : ''));
  };
  view.addEventListener('change', update);
  $('#all-rooms', view).addEventListener('click', () => {
    $$<HTMLInputElement>('#ex-rooms input', view).forEach((i) => (i.checked = true));
    update();
  });
  $('#no-rooms', view).addEventListener('click', () => {
    $$<HTMLInputElement>('#ex-rooms input', view).forEach((i) => (i.checked = false));
    update();
  });
  update();
}

async function viewSettings() {
  loading();
  await loadRooms();
  settings = await api<Settings>('/settings');
  const view = frame(
    { title: 'Settings', tab: 'settings', fab: null },
    `
    <div class="section-title">Property (shown on PDF reports)</div>
    <form class="form card" id="settings-form" style="padding:14px">
      <div class="field"><label for="s-name">Property name</label><input id="s-name" name="propertyName" value="${esc(settings.propertyName)}" maxlength="500"></div>
      <div class="field"><label for="s-addr">Address</label><input id="s-addr" name="address" value="${esc(settings.address)}" maxlength="500" autocomplete="street-address"></div>
      <div class="field"><label for="s-builder">Builder / developer</label><input id="s-builder" name="builder" value="${esc(settings.builder)}" maxlength="500"></div>
      <div class="field"><label for="s-by">Prepared by</label><input id="s-by" name="preparedBy" value="${esc(settings.preparedBy)}" maxlength="500" autocomplete="name"></div>
      <button class="btn" type="submit">Save</button>
    </form>

    <div class="section-title">Rooms</div>
    <div class="card list" id="room-list">
      ${rooms
        .map(
          (r, i) => `
        <div data-id="${r.id}">
          <div class="grow" style="display:grid;gap:6px">
            <div class="field"><input data-f="name" value="${esc(r.name)}" aria-label="Room name" maxlength="80"></div>
            <div class="field"><input data-f="floor" value="${esc(r.floor)}" aria-label="Floor" placeholder="Floor / area" maxlength="80" list="floors"></div>
          </div>
          <div style="display:grid;gap:4px">
            <button class="icon-btn" data-move="-1" ${i === 0 ? 'disabled' : ''} aria-label="Move up">▲</button>
            <button class="icon-btn" data-move="1" ${i === rooms.length - 1 ? 'disabled' : ''} aria-label="Move down">▼</button>
          </div>
          <button class="icon-btn" data-delete aria-label="Delete room" style="color:var(--danger)">&times;</button>
        </div>`,
        )
        .join('')}
    </div>
    <datalist id="floors">${[...new Set(rooms.map((r) => r.floor).filter(Boolean))].map((f) => `<option value="${esc(f)}">`).join('')}</datalist>

    <div class="section-title">Add a room</div>
    <form class="form card" id="room-form" style="padding:14px">
      <div class="row2">
        <div class="field"><label for="nr-name">Name</label><input id="nr-name" name="name" required maxlength="80" placeholder="e.g. Garden"></div>
        <div class="field"><label for="nr-floor">Floor / area</label><input id="nr-floor" name="floor" maxlength="80" list="floors" placeholder="e.g. Outside"></div>
      </div>
      <button class="btn secondary" type="submit">Add room</button>
    </form>
    <p class="hint">Rooms with snags can't be deleted until the snags are moved or removed.</p>
    ${
      android
        ? `<div class="section-title">Android app</div>
    <div class="card list">
      <div><div class="grow"><b>Server</b><div class="sub ellipsis">${esc(android.serverUrl())}</div></div></div>
    </div>
    <div style="margin-top:10px"><button class="btn secondary" id="change-server">Change server address</button></div>
    <p class="hint">App version ${esc(android.version())}</p>`
        : ''
    }`,
  );

  $<HTMLFormElement>('#settings-form', view).addEventListener('submit', async (e) => {
    e.preventDefault();
    const fd = new FormData(e.target as HTMLFormElement);
    try {
      settings = await api<Settings>('/settings', { method: 'PUT', json: Object.fromEntries(fd) });
      toast('Saved');
    } catch (err) {
      fail(err);
    }
  });

  $$<HTMLInputElement>('#room-list input', view).forEach((input) =>
    input.addEventListener('change', async () => {
      const id = input.closest<HTMLElement>('[data-id]')!.dataset.id;
      try {
        await api(`/rooms/${id}`, { method: 'PATCH', json: { [input.dataset.f!]: input.value } });
        toast('Room updated');
      } catch (err) {
        fail(err);
        viewSettings();
      }
    }),
  );
  $$('[data-move]', view).forEach((b) =>
    b.addEventListener('click', async () => {
      const id = Number(b.closest<HTMLElement>('[data-id]')!.dataset.id);
      const i = rooms.findIndex((r) => r.id === id);
      const j = i + Number(b.dataset.move);
      if (j < 0 || j >= rooms.length) return;
      try {
        // Renumber everything so equal sort_orders can't get stuck
        const order = rooms.map((r) => r.id);
        [order[i], order[j]] = [order[j], order[i]];
        await Promise.all(order.map((rid, k) => api(`/rooms/${rid}`, { method: 'PATCH', json: { sort_order: (k + 1) * 10 } })));
        viewSettings();
      } catch (err) {
        fail(err);
      }
    }),
  );
  $$('[data-delete]', view).forEach((b) =>
    b.addEventListener('click', async () => {
      const row = b.closest<HTMLElement>('[data-id]')!;
      const room = rooms.find((r) => r.id === Number(row.dataset.id))!;
      if (!confirm(`Delete room "${room.name}"?`)) return;
      try {
        await api(`/rooms/${room.id}`, { method: 'DELETE' });
        toast('Room deleted');
        viewSettings();
      } catch (err) {
        fail(err);
      }
    }),
  );
  $('#change-server', view)?.addEventListener('click', () => android?.openServerSettings());
  $<HTMLFormElement>('#room-form', view).addEventListener('submit', async (e) => {
    e.preventDefault();
    const fd = new FormData(e.target as HTMLFormElement);
    try {
      await api('/rooms', { method: 'POST', json: Object.fromEntries(fd) });
      toast('Room added');
      viewSettings();
    } catch (err) {
      fail(err);
    }
  });
}

function viewNotFound() {
  frame({ title: 'Not found', back: '#/' }, `<div class="empty">That page doesn't exist (or the snag was deleted).<br><br><a href="#/">Go home</a></div>`);
}

// ------------------------------------------------------------------ router

async function route() {
  const hash = location.hash.slice(1) || '/';
  const [path, qs] = hash.split('?');
  const query = new URLSearchParams(qs ?? '');
  const parts = path.split('/').filter(Boolean);
  try {
    if (parts.length === 0) return await viewHome();
    if (parts[0] === 'snags') return await viewList(query);
    if (parts[0] === 'room' && parts[1]) return await viewList(query, Number(parts[1]));
    if (parts[0] === 'snag' && parts[1] === 'new') return await viewForm(null, query);
    if (parts[0] === 'snag' && parts[1] && parts[2] === 'edit') return await viewForm(Number(parts[1]), query);
    if (parts[0] === 'snag' && parts[1]) return await viewSnag(Number(parts[1]));
    if (parts[0] === 'export') return await viewExport();
    if (parts[0] === 'settings') return await viewSettings();
    viewNotFound();
  } catch (err) {
    fail(err);
    $('#view').innerHTML = `<div class="empty">Couldn't load this page.<br><br><button class="btn secondary" onclick="location.reload()">Retry</button></div>`;
  }
}

async function init() {
  initLightbox();
  $('#back').addEventListener('click', () => {
    if (navDepth > 0) history.back();
    else replaceRoute(backFallback);
  });
  window.addEventListener('hashchange', () => {
    if (skipDepth) skipDepth = false;
    else navDepth++;
    $('#lightbox').hidden = true;
    route();
  });
  window.addEventListener('popstate', () => {
    navDepth = Math.max(0, navDepth - 2); // hashchange will +1 again
  });
  try {
    [meta, settings] = await Promise.all([api<Meta>('/meta'), api<Settings>('/settings')]);
  } catch (err) {
    fail(err);
  }
  route();
}

init();
