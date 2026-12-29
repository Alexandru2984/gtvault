import assert from 'node:assert/strict';
import { readdir, readFile } from 'node:fs/promises';
import path from 'node:path';
import test from 'node:test';
import { gzipSync } from 'node:zlib';

const root = path.resolve('frontend');

function parseHex(hex) {
  const clean = hex.trim().replace(/^#/, '');
  const full = clean.length === 3 ? clean.split('').map((c) => c + c).join('') : clean;
  assert.match(full, /^[0-9a-fA-F]{6}$/, `Expected 6-digit hex color, got ${hex}`);
  return [
    Number.parseInt(full.slice(0, 2), 16),
    Number.parseInt(full.slice(2, 4), 16),
    Number.parseInt(full.slice(4, 6), 16),
  ];
}

function luminance([r, g, b]) {
  const channel = (v) => {
    const s = v / 255;
    return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
  };
  return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b);
}

function contrastRatio(fgHex, bgHex) {
  const l1 = luminance(parseHex(fgHex));
  const l2 = luminance(parseHex(bgHex));
  const [bright, dark] = l1 > l2 ? [l1, l2] : [l2, l1];
  return (bright + 0.05) / (dark + 0.05);
}

function extractTokens(css, selector) {
  const idx = css.indexOf(selector);
  assert.ok(idx >= 0, `Missing selector ${selector}`);
  const open = css.indexOf('{', idx);
  const close = css.indexOf('}', open);
  const block = css.slice(open + 1, close);
  const map = new Map();
  for (const [, key, val] of block.matchAll(/(--[a-z0-9-]+)\s*:\s*([^;]+);/gi)) {
    map.set(key.trim(), val.trim());
  }
  return map;
}

test('light and dark theme color tokens satisfy WCAG 2.1 AA contrast ratios', async () => {
  const css = await readFile(path.join(root, 'css/app.css'), 'utf8');
  const light = extractTokens(css, ':root {');
  const dark = extractTokens(css, ':root[data-theme="dark"]');

  const pairs = [
    ['--text', '--bg', 12],
    ['--text', '--surface', 12],
    ['--text', '--surface-2', 10],
    ['--text-2', '--bg', 7],
    ['--text-2', '--surface-2', 6],
    ['--muted', '--bg', 4.5],
    ['--muted', '--surface', 4.5],
    ['--muted', '--surface-2', 4.5],
    ['--on-brand', '--brand', 4.5],
    ['--brand-ink', '--brand-soft', 4.5],
    ['--gold-strong', '--gold-soft', 4.5],
  ];

  for (const [themeName, tokens] of [['light', light], ['dark', dark]]) {
    for (const [fgKey, bgKey, minRatio] of pairs) {
      const fg = tokens.get(fgKey);
      const bg = tokens.get(bgKey);
      assert.ok(fg && bg, `${themeName}: missing ${fgKey} or ${bgKey}`);
      const ratio = contrastRatio(fg, bg);
      assert.ok(
        ratio >= minRatio,
        `${themeName} ${fgKey} (${fg}) on ${bgKey} (${bg}) contrast ${ratio.toFixed(2)} < ${minRatio}`,
      );
    }
  }
  assert.ok(contrastRatio('#e6edf3', '#12151c') >= 12, 'code viewer foreground contrast');
  assert.ok(contrastRatio('#7d8799', '#12151c') >= 4.5, 'code viewer line numbers contrast');
});

test('static frontend assets stay within performance budgets and avoid inline style attributes', async () => {
  const cssBytes = await readFile(path.join(root, 'css/app.css'));
  const cssGzip = gzipSync(cssBytes).byteLength;
  assert.ok(cssGzip <= 24 * 1024, `app.css gzipped budget exceeded: ${cssGzip} bytes`);

  const coreFiles = [
    'index.html', 'css/app.css', 'js/theme.js', 'js/main.js',
    'js/dom.js', 'js/api.js', 'js/store.js', 'js/router.js',
    'js/ui.js', 'js/components.js', 'js/seo.js', 'js/icons.js',
    'js/format.js', 'js/compare.js', 'js/session-settings.js', 'js/identity-links.js',
  ];
  let coreGzipTotal = 0;
  for (const rel of coreFiles) {
    const raw = await readFile(path.join(root, rel));
    coreGzipTotal += gzipSync(raw).byteLength;
  }
  assert.ok(coreGzipTotal <= 90 * 1024, `Initial critical bundle gzipped budget exceeded: ${coreGzipTotal} bytes`);

  const viewDir = path.join(root, 'js/views');
  for (const entry of await readdir(viewDir)) {
    if (!entry.endsWith('.js')) continue;
    const raw = await readFile(path.join(viewDir, entry));
    const gz = gzipSync(raw).byteLength;
    assert.ok(gz <= 24 * 1024, `Lazy view ${entry} gzipped budget exceeded: ${gz} bytes`);
  }

  const fontDir = path.join(root, 'images/type');
  let fontTotal = 0;
  for (const entry of await readdir(fontDir)) {
    if (!entry.endsWith('.woff2')) continue;
    const raw = await readFile(path.join(fontDir, entry));
    fontTotal += raw.byteLength;
  }
  assert.ok(fontTotal <= 96 * 1024, `WOFF2 font budget exceeded: ${fontTotal} bytes`);

  // CSP style-src 'self' interzice atributele HTML inline style="..."
  for (const rel of ['index.html', 'offline.html']) {
    const htmlSource = await readFile(path.join(root, rel), 'utf8');
    assert.ok(!/\sstyle\s*=\s*["']/i.test(htmlSource), `${rel} must not contain inline style attributes`);
  }
});
