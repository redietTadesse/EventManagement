import test from 'node:test';
import assert from 'node:assert/strict';
import { isolateInk } from './signatureImage.js';

test('signature extraction clears off-white paper and crops to blue ink', () => {
  const width = 40;
  const height = 24;
  const data = new Uint8ClampedArray(width * height * 4);
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const ink = x >= 8 && x < 23 && Math.abs(y - Math.floor(x / 2)) <= 1;
      data.set(ink ? [25, 56, 168, 255] : [243, 238, 229, 255], (y * width + x) * 4);
    }
  }

  assert.deepEqual(isolateInk({ data, width, height }), { x: 8, y: 3, width: 15, height: 10 });
  assert.deepEqual(Array.from(data.slice(0, 4)), [0, 0, 0, 0]);
  const stroke = (4 * width + 8) * 4;
  assert.deepEqual(Array.from(data.slice(stroke, stroke + 4)), [0, 0, 0, 255]);
});

test('signature extraction rejects blank paper with isolated specks', () => {
  const width = 30;
  const height = 20;
  const data = new Uint8ClampedArray(width * height * 4).fill(255);
  data.set([0, 0, 0, 255], 4);
  data.set([0, 0, 0, 255], (width * height - 2) * 4);
  assert.equal(isolateInk({ data, width, height }), null);
});
