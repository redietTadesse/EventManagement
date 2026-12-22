const MAX_IMAGE_BYTES = 10 * 1024 * 1024;
const MAX_SOURCE_EDGE = 1600;
const PNG_DATA_URL = 'data:image/png;base64,';

export async function extractSignature(file) {
  if (!['image/png', 'image/jpeg'].includes(file.type) || file.size > MAX_IMAGE_BYTES) {
    throw new Error('Choose a PNG or JPG image up to 10 MB.');
  }

  const url = URL.createObjectURL(file);
  const image = new Image();
  try {
    image.src = url;
    await image.decode();
  } catch {
    throw new Error('This image could not be opened. Try another PNG or JPG.');
  } finally {
    URL.revokeObjectURL(url);
  }

  const scale = Math.min(1, MAX_SOURCE_EDGE / Math.max(image.naturalWidth, image.naturalHeight));
  const canvas = document.createElement('canvas');
  const width = canvas.width = Math.max(1, Math.round(image.naturalWidth * scale));
  const height = canvas.height = Math.max(1, Math.round(image.naturalHeight * scale));
  const context = canvas.getContext('2d', { willReadFrequently: true });
  context.fillStyle = '#fff';
  context.fillRect(0, 0, width, height);
  context.drawImage(image, 0, 0, width, height);
  const pixels = context.getImageData(0, 0, width, height);
  const ink = isolateInk(pixels);
  if (!ink) {
    throw new Error('Could not find a clear signature. Try a close-up of dark ink on plain, well-lit paper.');
  }
  context.putImageData(pixels, 0, 0);

  const result = document.createElement('canvas');
  const padding = 4;
  const fit = Math.min(1, (640 - 2 * padding) / ink.width, (240 - 2 * padding) / ink.height);
  const fitWidth = Math.max(1, Math.round(ink.width * fit));
  const fitHeight = Math.max(1, Math.round(ink.height * fit));
  result.width = fitWidth + 2 * padding;
  result.height = fitHeight + 2 * padding;
  result.getContext('2d').drawImage(canvas, ink.x, ink.y, ink.width, ink.height, padding, padding, fitWidth, fitHeight);
  return result.toDataURL('image/png').slice(PNG_DATA_URL.length);
}

// Turn the contrast against the paper into opacity while retaining soft ink edges.
export function isolateInk({ data, width, height }) {
  const histogram = new Uint32Array(256);
  const luminance = new Uint8Array(width * height);
  for (let pixel = 0; pixel < luminance.length; pixel++) {
    const offset = pixel * 4;
    const light = Math.round(0.2126 * data[offset] + 0.7152 * data[offset + 1] + 0.0722 * data[offset + 2]);
    luminance[pixel] = light;
    histogram[light]++;
  }

  let background = 255;
  let lightPixels = histogram[background];
  while (lightPixels < luminance.length * 0.2) {
    lightPixels += histogram[--background];
  }

  let left = width;
  let top = height;
  let right = -1;
  let bottom = -1;
  let inkPixels = 0;
  for (let pixel = 0; pixel < luminance.length; pixel++) {
    const opacity = Math.max(0, Math.min(255, (background - luminance[pixel] - 24) * 3));
    const offset = pixel * 4;
    data[offset] = data[offset + 1] = data[offset + 2] = 0;
    data[offset + 3] = opacity;
    if (opacity === 0) continue;

    const x = pixel % width;
    const y = Math.floor(pixel / width);
    left = Math.min(left, x);
    top = Math.min(top, y);
    right = Math.max(right, x);
    bottom = Math.max(bottom, y);
    if (opacity >= 96) inkPixels++;
  }

  if (inkPixels < 12 || inkPixels > luminance.length * 0.7 || right - left < 3 || bottom - top < 2) return null;
  return { x: left, y: top, width: right - left + 1, height: bottom - top + 1 };
}
