import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createRequire } from 'node:module';
import { readFileSync } from 'node:fs';
import { JSDOM } from 'jsdom';
import ts from 'typescript';

const require = createRequire(import.meta.url);
const { createElement: h } = require('react');
const { renderToStaticMarkup } = require('react-dom/server');
const catalog = {
  parties: [{ id: 'party', name: 'Rocknacht' }],
  venues: [{ id: 'venue', name: 'MTC' }],
  actors: [], entries: [], drafts: [],
};
const source = readFileSync(new URL('../src/app/dashboard/page.tsx', import.meta.url), 'utf8');
const code = ts.transpileModule(source, {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX },
}).outputText;
const component = { exports: {} };
new Function('require', 'module', 'exports', code)(specifier => {
  if (specifier === 'next/link') return { __esModule: true, default: ({ children, ...props }) => h('a', props, children) };
  if (specifier === './CatalogProvider') return { useCatalog: () => catalog };
  if (specifier === './WorkspaceIcon') return { __esModule: true, default: () => null };
  return require(specifier);
}, component, component.exports);

test('upcoming events show German weekday, short date, saved start time and location', t => {
  t.mock.timers.enable({ apis: ['Date'], now: new Date('2026-12-30T12:00:00Z') });
  const base = { type: 'event', partyId: 'party', locationId: 'venue' };
  catalog.entries = [
    { ...base, id: 'nye', date: '2026-12-31', startTime: '23:00' },
    { ...base, id: 'unknown', date: '2027-01-02', startTime: '', eventStatus: 'PLANNED' },
    { ...base, id: 'midnight', date: '2027-01-03', startTime: '00:00', eventStatus: 'CANCELLED' },
  ];
  const dom = new JSDOM(renderToStaticMarkup(h(component.exports.default)));
  assert.deepEqual([...dom.window.document.querySelectorAll('.cc-record-list li span')].map(element => element.textContent), [
    'Donnerstag 31.12.26 - 23:00 Uhr · MTC',
    'Samstag 02.01.27 · MTC · Geplant – nicht bestätigt',
    'Sonntag 03.01.27 - 00:00 Uhr · MTC · Abgesagt',
  ]);
  dom.window.close();
});
