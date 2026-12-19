import fs from 'node:fs';
import type { Response } from 'express';
import PDFDocument from 'pdfkit';
import { db, getSettings, STATUSES } from './db.js';
import { photoPath } from './photos.js';

export interface ExportFilter {
  ids?: number[];
  rooms?: number[];
  statuses?: Array<(typeof STATUSES)[number]>;
  q?: string;
}

interface SnagLike {
  id: number;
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
  reported_at: string | null;
  fixed_at: string | null;
  closed_at: string | null;
}

const STATUS_LABEL: Record<string, string> = { open: 'Open', reported: 'Reported', fixed: 'Fixed', closed: 'Closed' };
const STATUS_COLOUR: Record<string, string> = { open: '#d92d20', reported: '#dc6803', fixed: '#1570ef', closed: '#079455' };
const PRIORITY_LABEL: Record<string, string> = { high: 'High', medium: 'Medium', low: 'Low' };

const fmtDate = (iso: string | null) =>
  iso ? new Date(iso).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' }) : '';

const cap = (s: string) => s.charAt(0).toUpperCase() + s.slice(1);

function fileStamp(): string {
  return new Date().toISOString().slice(0, 10);
}

// ---------------------------------------------------------------- CSV

function csvCell(v: unknown): string {
  const s = v === null || v === undefined ? '' : String(v);
  // Guard against spreadsheet formula injection, then quote.
  const safe = /^[=+\-@\t\r]/.test(s) ? `'${s}` : s;
  return `"${safe.replace(/"/g, '""')}"`;
}

export function streamCsv(res: Response, snags: Array<SnagLike & { photo_count: number }>): void {
  const header = [
    'ID', 'Room', 'Title', 'Location', 'Category', 'Priority', 'Status', 'Builder ref',
    'Description', 'Raised', 'Reported', 'Fixed', 'Closed', 'Photos',
  ];
  const lines = [header.map(csvCell).join(',')];
  for (const s of snags) {
    lines.push(
      [
        s.id, s.room_name, s.title, s.location, s.category, s.priority, STATUS_LABEL[s.status] ?? s.status,
        s.builder_ref, s.description, fmtDate(s.created_at), fmtDate(s.reported_at), fmtDate(s.fixed_at),
        fmtDate(s.closed_at), s.photo_count,
      ].map(csvCell).join(','),
    );
  }
  res.setHeader('Content-Type', 'text/csv; charset=utf-8');
  res.setHeader('Content-Disposition', `attachment; filename="snags-${fileStamp()}.csv"`);
  res.send('\uFEFF' + lines.join('\r\n'));
}

// ---------------------------------------------------------------- PDF

const PAGE_MARGIN = 40;
const GAP = 10;
const PHOTO_H = 190;

export async function streamPdfReport(
  res: Response,
  snags: SnagLike[],
  filter: ExportFilter,
  opts: { includePhotos: boolean },
): Promise<void> {
  const settings = getSettings();
  const doc = new PDFDocument({
    size: 'A4',
    margins: { top: PAGE_MARGIN, bottom: PAGE_MARGIN + 10, left: PAGE_MARGIN, right: PAGE_MARGIN },
    bufferPages: true,
    info: { Title: `Snagging report – ${settings.propertyName}`, Author: settings.preparedBy || 'Snagging app' },
  });

  const single = snags.length === 1 && filter.ids?.length === 1;
  const filename = single ? `snag-${snags[0].id}-${fileStamp()}.pdf` : `snag-report-${fileStamp()}.pdf`;
  res.setHeader('Content-Type', 'application/pdf');
  res.setHeader('Content-Disposition', `inline; filename="${filename}"`);
  doc.pipe(res);

  const left = doc.page.margins.left;
  const width = doc.page.width - doc.page.margins.left - doc.page.margins.right;
  const bottom = () => doc.page.height - doc.page.margins.bottom;
  const ensure = (h: number) => {
    if (doc.y + h > bottom()) doc.addPage();
  };

  // ---- Cover / summary
  doc.font('Helvetica-Bold').fontSize(24).fillColor('#101828').text(single ? 'Snag Report' : 'Snagging Report', left, doc.y);
  doc.moveDown(0.3);
  doc.font('Helvetica-Bold').fontSize(14).fillColor('#344054').text(settings.propertyName || 'My New Build');
  doc.font('Helvetica').fontSize(10).fillColor('#475467');
  if (settings.address) doc.text(settings.address);
  doc.moveDown(0.5);
  const metaLines: string[] = [`Generated: ${new Date().toLocaleString('en-GB', { dateStyle: 'long', timeStyle: 'short' })}`];
  if (settings.builder) metaLines.push(`Builder / developer: ${settings.builder}`);
  if (settings.preparedBy) metaLines.push(`Prepared by: ${settings.preparedBy}`);
  metaLines.push(`Filter: ${describeFilter(filter)}`);
  metaLines.push(`Snags in this report: ${snags.length}`);
  for (const l of metaLines) doc.text(l);
  doc.moveDown(1);

  if (!single && snags.length) drawSummaryTable(doc, snags, left, width, ensure);

  if (!snags.length) {
    doc.moveDown(2).font('Helvetica-Oblique').fontSize(12).fillColor('#667085').text('No snags match this filter.');
  }

  // ---- Snag details, grouped by room
  let currentRoom: number | null = null;
  for (const snag of snags) {
    const photos = opts.includePhotos
      ? (db.prepare('SELECT id, kind, caption FROM photos WHERE snag_id = ? ORDER BY kind, created_at').all(snag.id) as Array<{
          id: string;
          kind: string;
          caption: string;
        }>).filter((p) => fs.existsSync(photoPath(snag.id, p.id, 'medium')))
      : [];

    if (snag.room_id !== currentRoom) {
      currentRoom = snag.room_id;
      if (!single) {
        // Details start on a fresh page after the summary; later rooms flow on,
        // keeping the room heading together with its first snag.
        if (snag === snags[0]) doc.addPage();
        else ensure(Math.min(60 + measureSnag(doc, snag, photos, width).keepTogether, pageContentH(doc)));
        if (doc.y > doc.page.margins.top + 1) doc.moveDown(0.8);
        doc.font('Helvetica-Bold').fontSize(18).fillColor('#101828').text(snag.room_name, left, doc.y);
        const roomCount = snags.filter((s) => s.room_id === snag.room_id).length;
        doc.font('Helvetica').fontSize(10).fillColor('#667085').text(`${roomCount} snag${roomCount === 1 ? '' : 's'}`);
        doc.moveDown(0.8);
      } else {
        doc.moveDown(0.5);
      }
    }

    drawSnag(doc, snag, photos, left, width, ensure, bottom);
  }

  // ---- Footer with page numbers
  const range = doc.bufferedPageRange();
  for (let i = range.start; i < range.start + range.count; i++) {
    doc.switchToPage(i);
    const oldBottom = doc.page.margins.bottom;
    doc.page.margins.bottom = 0;
    doc
      .font('Helvetica')
      .fontSize(8)
      .fillColor('#98a2b3')
      .text(`${settings.propertyName || ''}  ·  Snagging report  ·  Page ${i + 1} of ${range.count}`, left, doc.page.height - 30, {
        width,
        align: 'center',
        lineBreak: false,
      });
    doc.page.margins.bottom = oldBottom;
  }

  doc.end();
  await new Promise<void>((resolve, reject) => {
    res.on('finish', resolve);
    res.on('close', resolve);
    doc.on('error', reject);
  });
}

function describeFilter(filter: ExportFilter): string {
  const parts: string[] = [];
  if (filter.ids?.length) parts.push(`snag #${filter.ids.join(', #')}`);
  if (filter.rooms?.length) {
    const names = db
      .prepare(`SELECT name FROM rooms WHERE id IN (${filter.rooms.map(() => '?').join(',')}) ORDER BY sort_order`)
      .all(...filter.rooms) as Array<{ name: string }>;
    parts.push(names.map((n) => n.name).join(', '));
  }
  if (filter.statuses?.length) parts.push(filter.statuses.map((s) => STATUS_LABEL[s]).join(' / '));
  if (filter.q) parts.push(`matching "${filter.q}"`);
  return parts.length ? parts.join(' — ') : 'All rooms, all statuses';
}

function drawSummaryTable(
  doc: PDFKit.PDFDocument,
  snags: SnagLike[],
  left: number,
  width: number,
  ensure: (h: number) => void,
) {
  const rooms = new Map<number, { name: string; counts: Record<string, number> }>();
  for (const s of snags) {
    if (!rooms.has(s.room_id)) rooms.set(s.room_id, { name: s.room_name, counts: { open: 0, reported: 0, fixed: 0, closed: 0 } });
    rooms.get(s.room_id)!.counts[s.status] = (rooms.get(s.room_id)!.counts[s.status] ?? 0) + 1;
  }
  const cols = ['Room', ...STATUSES.map((s) => STATUS_LABEL[s]), 'Total'];
  const firstW = width - 5 * 62;
  const colX = [left, ...Array.from({ length: 5 }, (_, i) => left + firstW + i * 62)];
  const rowH = 20;

  doc.font('Helvetica-Bold').fontSize(12).fillColor('#101828').text('Summary', left, doc.y);
  doc.moveDown(0.4);

  const drawRow = (cells: string[], opts: { bold?: boolean; fill?: string }) => {
    ensure(rowH);
    const y = doc.y;
    if (opts.fill) doc.rect(left, y, width, rowH).fill(opts.fill);
    doc.font(opts.bold ? 'Helvetica-Bold' : 'Helvetica').fontSize(9.5).fillColor('#101828');
    cells.forEach((c, i) => {
      doc.text(c, colX[i] + 6, y + 6, { width: (i === 0 ? firstW : 62) - 12, align: i === 0 ? 'left' : 'center', lineBreak: false });
    });
    doc.moveTo(left, y + rowH).lineTo(left + width, y + rowH).lineWidth(0.5).strokeColor('#eaecf0').stroke();
    doc.x = left;
    doc.y = y + rowH;
  };

  drawRow(cols, { bold: true, fill: '#f2f4f7' });
  const totals: Record<string, number> = { open: 0, reported: 0, fixed: 0, closed: 0 };
  for (const { name, counts } of rooms.values()) {
    const total = STATUSES.reduce((a, s) => a + (counts[s] ?? 0), 0);
    STATUSES.forEach((s) => (totals[s] += counts[s] ?? 0));
    drawRow([name, ...STATUSES.map((s) => (counts[s] ? String(counts[s]) : '–')), String(total)], {});
  }
  drawRow(['Total', ...STATUSES.map((s) => String(totals[s])), String(snags.length)], { bold: true, fill: '#f9fafb' });
}

const pageContentH = (doc: PDFKit.PDFDocument) => doc.page.height - doc.page.margins.top - doc.page.margins.bottom;

function snagTexts(snag: SnagLike) {
  const meta = [
    `Room: ${snag.room_name}`,
    snag.location && `Location: ${snag.location}`,
    `Category: ${cap(snag.category)}`,
    `Priority: ${PRIORITY_LABEL[snag.priority] ?? snag.priority}`,
    snag.builder_ref && `Builder ref: ${snag.builder_ref}`,
  ].filter(Boolean).join('    ');
  const dates = [
    `Raised ${fmtDate(snag.created_at)}`,
    snag.reported_at && `Reported ${fmtDate(snag.reported_at)}`,
    snag.fixed_at && `Fixed ${fmtDate(snag.fixed_at)}`,
    snag.closed_at && `Closed ${fmtDate(snag.closed_at)}`,
  ].filter(Boolean).join('    ');
  const statusText = (STATUS_LABEL[snag.status] ?? snag.status).toUpperCase();
  return { meta, dates, statusText, title: `#${snag.id}  ${snag.title}` };
}

/** Heights used to decide page breaks (header + text + first photo row kept together). */
function measureSnag(doc: PDFKit.PDFDocument, snag: SnagLike, photos: unknown[], width: number) {
  const t = snagTexts(snag);
  doc.font('Helvetica-Bold').fontSize(8.5);
  const pillW = doc.widthOfString(t.statusText) + 16;
  doc.font('Helvetica-Bold').fontSize(12);
  const titleW = width - pillW - 30;
  const headerH = Math.max(26, doc.heightOfString(t.title, { width: titleW }) + 12);
  doc.font('Helvetica').fontSize(9);
  const metaH = doc.heightOfString(t.meta, { width }) + doc.heightOfString(t.dates, { width }) + 8;
  doc.fontSize(10.5);
  const descH = snag.description ? doc.heightOfString(snag.description, { width }) + 8 : 0;
  const firstPhotoRow = photos.length ? PHOTO_H + 22 : 0;
  return { pillW, titleW, headerH, keepTogether: headerH + 6 + metaH + descH + firstPhotoRow + 16, textOnly: headerH + metaH + 40 };
}

function drawSnag(
  doc: PDFKit.PDFDocument,
  snag: SnagLike,
  photos: Array<{ id: string; kind: string; caption: string }>,
  left: number,
  width: number,
  ensure: (h: number) => void,
  bottom: () => number,
) {
  const { meta, dates, statusText, title } = snagTexts(snag);
  const m = measureSnag(doc, snag, photos, width);
  const photoCellW = (width - GAP) / 2;
  if (m.keepTogether < pageContentH(doc)) ensure(m.keepTogether);
  else ensure(m.textOnly);

  // Header bar
  const y0 = doc.y;
  doc.roundedRect(left, y0, width, m.headerH, 4).fill('#f2f4f7');
  doc.font('Helvetica-Bold').fontSize(8.5);
  doc.roundedRect(left + width - m.pillW - 6, y0 + 6, m.pillW, 14, 7).fill(STATUS_COLOUR[snag.status] ?? '#667085');
  doc.fillColor('#ffffff').text(statusText, left + width - m.pillW - 6, y0 + 10, { width: m.pillW, align: 'center', lineBreak: false });
  doc.font('Helvetica-Bold').fontSize(12).fillColor('#101828').text(title, left + 10, y0 + 7, { width: m.titleW });
  doc.x = left;
  doc.y = y0 + m.headerH + 6;

  // Meta + description
  doc.font('Helvetica').fontSize(9).fillColor('#475467').text(meta, left, doc.y, { width });
  doc.text(dates, { width });
  doc.moveDown(0.4);
  if (snag.description) {
    doc.font('Helvetica').fontSize(10.5).fillColor('#101828').text(snag.description, left, doc.y, { width });
    doc.moveDown(0.4);
  }

  // Photos in a 2-column grid
  for (let i = 0; i < photos.length; i += 2) {
    if (doc.y + PHOTO_H + 18 > bottom()) doc.addPage();
    const rowY = doc.y;
    photos.slice(i, i + 2).forEach((p, j) => {
      const x = left + j * (photoCellW + GAP);
      doc.rect(x, rowY, photoCellW, PHOTO_H).fill('#f9fafb');
      try {
        doc.image(photoPath(snag.id, p.id, 'medium'), x, rowY, {
          fit: [photoCellW, PHOTO_H],
          align: 'center',
          valign: 'center',
        });
      } catch {
        doc.font('Helvetica-Oblique').fontSize(9).fillColor('#98a2b3').text('Image unavailable', x, rowY + PHOTO_H / 2, {
          width: photoCellW,
          align: 'center',
        });
      }
      const label = `${cap(p.kind)}${p.caption ? ' – ' + p.caption : ''}`;
      doc.font('Helvetica').fontSize(8).fillColor('#667085').text(label, x, rowY + PHOTO_H + 3, {
        width: photoCellW,
        height: 11,
        ellipsis: true,
        lineBreak: false,
      });
    });
    doc.x = left;
    doc.y = rowY + PHOTO_H + 18;
  }

  // Divider
  doc.moveDown(0.6);
  if (doc.y < bottom()) {
    doc.moveTo(left, doc.y).lineTo(left + width, doc.y).lineWidth(0.5).strokeColor('#eaecf0').stroke();
  }
  doc.moveDown(1);
}
