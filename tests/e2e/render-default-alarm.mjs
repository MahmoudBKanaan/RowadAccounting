import { chromium } from 'playwright';
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

// Keep the supplied alarm's first ten seconds, avoiding a click at either edge.
const original = fileURLToPath(new URL('../../frontend/assets/sounds/source/danger-alarm-original.mp3', import.meta.url));
const target = fileURLToPath(new URL('../../frontend/assets/sounds/source/default-alarm-master.wav', import.meta.url));
const source = readFileSync(original).toString('base64');
const browser = await chromium.launch({ headless: true });
try {
  const page = await browser.newPage();
  const result = await page.evaluate(async (base64) => {
    const bytes = Uint8Array.from(atob(base64), (c) => c.charCodeAt(0));
    const decoded = await new AudioContext().decodeAudioData(bytes.buffer);
    const sampleRate = 48_000;
    const seconds = 10;
    if (decoded.duration < seconds) throw new Error('Alarm source is shorter than ten seconds');
    const frames = sampleRate * seconds;
    const offline = new OfflineAudioContext(1, frames, sampleRate);
    const sourceNode = offline.createBufferSource();
    sourceNode.buffer = decoded;
    sourceNode.connect(offline.destination);
    sourceNode.start(0, 0, seconds);
    const samples = (await offline.startRendering()).getChannelData(0);
    let peak = 0;
    for (const sample of samples) peak = Math.max(peak, Math.abs(sample));
    if (peak === 0) throw new Error('Alarm source is silent');
    const gain = Math.min(1, 0.95 / peak);
    const wave = new Uint8Array(44 + frames * 2);
    const view = new DataView(wave.buffer);
    const write = (offset, value) => [...value].forEach((char, index) => { wave[offset + index] = char.charCodeAt(0); });
    write(0, 'RIFF'); view.setUint32(4, wave.length - 8, true); write(8, 'WAVEfmt ');
    view.setUint32(16, 16, true); view.setUint16(20, 1, true); view.setUint16(22, 1, true);
    view.setUint32(24, sampleRate, true); view.setUint32(28, sampleRate * 2, true);
    view.setUint16(32, 2, true); view.setUint16(34, 16, true);
    write(36, 'data'); view.setUint32(40, frames * 2, true);
    for (let index = 0; index < frames; index += 1) {
      const time = index / sampleRate;
      const fade = Math.min(1, time / 0.01, (seconds - time) / 0.25);
      view.setInt16(44 + index * 2, Math.round(samples[index] * gain * fade * 32_767), true);
    }
    const chunks = [];
    for (let offset = 0; offset < wave.length; offset += 16_384) {
      chunks.push(String.fromCharCode(...wave.subarray(offset, offset + 16_384)));
    }
    return { base64: btoa(chunks.join('')), sourceDuration: decoded.duration, peak, gain };
  }, source);
  writeFileSync(target, Buffer.from(result.base64, 'base64'));
  console.log(JSON.stringify({ sourceDuration: result.sourceDuration, peak: result.peak, gain: result.gain }));
} finally { await browser.close(); }
