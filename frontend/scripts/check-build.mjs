import assert from 'node:assert/strict';
import { readFile, readdir, stat } from 'node:fs/promises';
import path from 'node:path';

const output = path.resolve('target/frontend');
const root = await stat(output);
assert.equal(root.mode & 0o005, 0o005, 'The nginx worker needs read and traverse access to the frontend directory.');
for (const entry of await readdir(output, { recursive: true, withFileTypes: true })) {
  const file = path.join(entry.parentPath, entry.name);
  const required = entry.isDirectory() ? 0o005 : 0o004;
  const metadata = await stat(file);
  assert.equal(metadata.mode & required, required, `Public build permissions for ${path.relative(output, file)}`);
}
console.log('Public build permissions verified for nginx.');

// Paginile generate: un singur titlu principal si canonical, iar datele structurate sunt JSON valid.
const pages = (await readdir(output, { recursive: true, withFileTypes: true }))
  .filter((entry) => entry.isFile() && entry.name.endsWith('.html') && entry.name !== 'offline.html')
  .map((entry) => path.join(entry.parentPath, entry.name));
const schemas = new Map();
for (const file of pages) {
  const name = path.relative(output, file);
  const source = await readFile(file, 'utf8');
  assert.equal(source.match(/<link rel="canonical"/g)?.length, 1, `${name}: exactly one canonical link`);
  assert.equal(source.match(/<h1[\s>]/g)?.length ?? 0, name === 'index.html' || name.startsWith('pages/') ? 1 : 0, `${name}: one h1`);
  const types = [];
  for (const [, json] of source.matchAll(/<script type="application\/ld\+json"[^>]*>([\s\S]*?)<\/script>/g)) {
    const data = JSON.parse(json);
    assert.equal(data['@context'], 'https://schema.org', `${name}: schema.org context`);
    for (const node of data['@graph'] || [data]) types.push(node['@type']);
  }
  schemas.set(name, types);
}
const faq = await readFile(path.join(output, 'pages/ajutor.html'), 'utf8');
const faqData = JSON.parse(faq.match(/<script type="application\/ld\+json" id="page-jsonld">([\s\S]*?)<\/script>/)[1]);
assert.equal(faqData['@type'], 'FAQPage');
assert.ok(faqData.mainEntity.length >= 5 && faqData.mainEntity.every((q) => q.name && q.acceptedAnswer?.text), 'FAQ questions have answers');
assert.ok(faqData.mainEntity.every((q) => !/href="\//.test(q.acceptedAnswer.text)), 'FAQ links are absolute');
const skillsTypes = schemas.get('pages/trasee.html') || [];
assert.ok(skillsTypes.includes('ItemList') && skillsTypes.includes('BreadcrumbList'), 'pages/trasee.html: ItemList and BreadcrumbList');
const products = [...schemas].filter(([name]) => name.startsWith('pages/produs/'));
assert.ok(products.length > 0, 'product pages were generated');
for (const [name, types] of products) {
  assert.ok(types.includes('Product') && types.includes('BreadcrumbList'), `${name}: Product and BreadcrumbList`);
}
const sitemap = await readFile(path.join(output, 'sitemap.xml'), 'utf8');
assert.equal(sitemap.match(/<loc>/g).length, pages.length, 'every generated public page is in the sitemap');
console.log(`Structured data verified on ${pages.length} generated pages.`);
