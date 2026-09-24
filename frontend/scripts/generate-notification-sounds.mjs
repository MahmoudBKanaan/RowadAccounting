import { mkdirSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";

// Original, short local tones. Keep the checked-in WAVs reproducible without
// fetching audio or requiring an external synthesis program at build time.
const output = fileURLToPath(new URL("../public/assets/sounds/", import.meta.url));
const sampleRate = 44_100;
const sounds = {
  "task-new.wav": [[659.25, 0.22], [880, 0.29]],
  "task-completed.wav": [[523.25, 0.16], [659.25, 0.16], [783.99, 0.29]],
  "task-failed.wav": [[523.25, 0.22], [392, 0.33]],
};

function makeWave(notes) {
  const gap = 0.025;
  const tail = 0.08;
  const duration = notes.reduce((sum, [, seconds]) => sum + seconds + gap, tail);
  const frames = Math.ceil(duration * sampleRate);
  const dataBytes = frames * 2;
  const wave = Buffer.alloc(44 + dataBytes);
  wave.write("RIFF", 0);
  wave.writeUInt32LE(36 + dataBytes, 4);
  wave.write("WAVEfmt ", 8);
  wave.writeUInt32LE(16, 16);
  wave.writeUInt16LE(1, 20); // PCM
  wave.writeUInt16LE(1, 22); // mono
  wave.writeUInt32LE(sampleRate, 24);
  wave.writeUInt32LE(sampleRate * 2, 28);
  wave.writeUInt16LE(2, 32);
  wave.writeUInt16LE(16, 34);
  wave.write("data", 36);
  wave.writeUInt32LE(dataBytes, 40);

  let start = 0;
  for (const [frequency, seconds] of notes) {
    const count = Math.floor(seconds * sampleRate);
    for (let i = 0; i < count; i += 1) {
      const time = i / sampleRate;
      const attack = Math.min(1, time / 0.012);
      const release = Math.min(1, (seconds - time) / 0.09);
      const envelope = Math.max(0, attack * release);
      const tone = Math.sin(2 * Math.PI * frequency * time)
        + 0.22 * Math.sin(2 * Math.PI * frequency * 2 * time);
      wave.writeInt16LE(Math.round(tone * envelope * 0.16 * 32_767), 44 + (start + i) * 2);
    }
    start += count + Math.floor(gap * sampleRate);
  }
  return wave;
}

mkdirSync(output, { recursive: true });
for (const [name, notes] of Object.entries(sounds)) {
  writeFileSync(new URL(`../public/assets/sounds/${name}`, import.meta.url), makeWave(notes));
}
