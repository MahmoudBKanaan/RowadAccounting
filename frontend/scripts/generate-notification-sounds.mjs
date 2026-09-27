import { copyFileSync, mkdirSync } from "node:fs";
import { fileURLToPath } from "node:url";

// Install the user-supplied ten-second alarm under each stable notification URL.
// Re-render the checked-in master with tests/e2e/render-default-alarm.mjs.
const source = fileURLToPath(new URL("../assets/sounds/source/default-alarm-master.wav", import.meta.url));
const output = fileURLToPath(new URL("../public/assets/sounds/", import.meta.url));
mkdirSync(output, { recursive: true });
for (const name of ["task-new.wav", "task-completed.wav", "task-failed.wav"]) {
  copyFileSync(source, fileURLToPath(new URL(`../public/assets/sounds/${name}`, import.meta.url)));
}
