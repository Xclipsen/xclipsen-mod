// Screenshot of one draft: node shot.mjs <id> <name> [--gui 3] [--bg crimson] [--accent HEX] [--do '<js>']
import { createRequire } from 'node:module';
import { mkdirSync } from 'node:fs';
const require = createRequire('/root/.claude/skills/roblox-story/package.json');
const { chromium } = require('playwright');
const [id, name, ...rest] = process.argv.slice(2), opt = {};
for (let i = 0; i < rest.length; i += 2) opt[rest[i].slice(2)] = rest[i + 1];
const browser = await chromium.launch(), page = await browser.newPage({ viewport: { width: 1920, height: 1080 } });
page.on('console', (m) => ['error', 'warning'].includes(m.type()) && console.log(m.type(), m.text()));
page.on('pageerror', (e) => console.log('pageerror', e.stack));
await page.goto(`file://${import.meta.dirname}/${id}.html?gui=${opt.gui || 2}&bg=${opt.bg || 'autumn'}${opt.accent ? '&accent=' + opt.accent : ''}`);
await page.evaluate(() => document.fonts.ready);
await page.waitForTimeout(400);
if (opt.do) { await page.evaluate(`(async () => { ${opt.do} })()`); await page.waitForTimeout(450); }
mkdirSync('/tmp/gui-drafts', { recursive: true });
await page.screenshot({ path: `/tmp/gui-drafts/${id}-${name}.png` });
console.log(`/tmp/gui-drafts/${id}-${name}.png`);
await browser.close();
