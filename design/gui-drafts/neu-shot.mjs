// node neu-shot.mjs <ascii.png from the Minecraft client jar> <output folder>
import { createRequire } from 'node:module';
import { readFileSync, mkdirSync } from 'node:fs';
const { chromium } = createRequire('/root/.claude/skills/roblox-story/package.json')('playwright');
const [fontFile, out] = process.argv.slice(2);
mkdirSync(out, { recursive: true });
const b = await chromium.launch(), p = await b.newPage();
p.on('pageerror', (e) => console.log(e.stack));
await p.addInitScript(`window.FONT='data:image/png;base64,${readFileSync(fontFile).toString('base64')}'`);
for (const [name, view, w, h] of [['1-module', 'modules', 960, 540], ['2-suche', 'search', 960, 540], ['3-waypoints', 'waypoints', 960, 540], ['4-esp', 'esp', 960, 540], ['5-halb-module', 'modules', 470, 515], ['6-halb-waypoints', 'waypoints', 470, 515]]) {
  await p.setViewportSize({ width: w * 2, height: h * 2 });
  await p.goto(`file://${import.meta.dirname}/neu.html?view=${view}&w=${w}&h=${h}`);
  await p.waitForFunction(() => document.title === 'ready', null, { timeout: 8000 }).catch(() => console.log('not ready', name));
  await p.screenshot({ path: `${out}/${name}.png` });
}
await b.close();
