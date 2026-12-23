import test from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';

const files = (dir) => readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
  const path = join(dir, entry.name);
  return entry.isDirectory() ? files(path) : path.endsWith('.jsx') ? [path] : [];
});

// A screen reader announces a dropdown by its label, so every one needs a name.
test('every dropdown has a label', () => {
  const unnamed = files('src').flatMap((path) => {
    const source = readFileSync(path, 'utf8');
    return [...source.matchAll(/<select\b/g)].flatMap(({ index }) => {
      const before = source.slice(0, index);
      const insideLabel = before.lastIndexOf('<label') > before.lastIndexOf('</label>');
      const attributes = source.slice(index, source.indexOf('<option', index) + 1 || undefined);
      const id = attributes.match(/\bid="([^"]+)"/)?.[1];
      const named = insideLabel || /\baria-label(ledby)?=/.test(attributes)
        || (id && source.includes(`htmlFor="${id}"`));
      return named ? [] : [`${path}:${before.split('\n').length}`];
    });
  });
  assert.deepEqual(unnamed, []);
});
