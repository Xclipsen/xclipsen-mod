// Smoke test of one draft at both GUI scales: node check.mjs <id>
import { createRequire } from 'node:module';
const require = createRequire('/root/.claude/skills/roblox-story/package.json');
const { chromium } = require('playwright');
const id = process.argv[2], browser = await chromium.launch();
let bad = 0;
const fail = (...a) => { bad++; console.log('FAIL', ...a); };
for (const gui of [2, 3]) {
	const page = await browser.newPage({ viewport: { width: 1280, height: 720 } });
	page.on('pageerror', (e) => fail(`gui ${gui}`, e.stack.split('\n').slice(0, 3).join(' | ')));
	page.on('console', (m) => m.type() === 'error' && fail(`gui ${gui} console`, m.text()));
	await page.goto(`file://${import.meta.dirname}/${id}.html?gui=${gui}`);
	await page.waitForTimeout(500);
	const missing = await page.evaluate(() => ['openModule', 'openEditor', 'search', 'closeAll'].filter((k) => typeof window.Draft?.[k] !== 'function'));
	if (missing.length) { fail('window.Draft lacks', missing.join()); break; }
	const text = () => page.evaluate(() => document.getElementById('menu').innerText.toLowerCase());
	const off = () => page.evaluate(() => {
		const s = document.getElementById('stage').getBoundingClientRect(), out = [];
		for (const n of document.querySelectorAll('#menu button, #menu input, #menu [role=slider], #menu [role=switch]')) {
			const r = n.getBoundingClientRect(); if (!r.width || !r.height || getComputedStyle(n).visibility === 'hidden') continue;
			let p = n.parentElement, scrolls = false; while (p && p.id !== 'stage') { const o = getComputedStyle(p); if (/auto|scroll/.test(o.overflowY + o.overflowX)) scrolls = true; p = p.parentElement; }
			if (!scrolls && (r.left < s.left - 1 || r.right > s.right + 1 || r.top < s.top - 1 || r.bottom > s.bottom + 1)) out.push((n.getAttribute('aria-label') || n.innerText || n.className || n.tagName).slice(0, 40));
		}
		return out.slice(0, 5);
	});
	for (const m of await page.evaluate(() => Core.modules.map((m) => ({ id: m.id, label: m.label, setting: m.settings.find((s) => Core.visible(s) && s.l && s.t !== 'grid')?.l, some: m.settings.length > 0 })))) {
		await page.evaluate((x) => { Draft.closeAll(); return Draft.openModule(x); }, m.id); await page.waitForTimeout(60);
		const t = await text();
		if (!t.includes(m.label.toLowerCase())) fail(`gui ${gui}`, m.id, 'label not shown');
		if (m.some && m.setting && !t.includes(m.setting.toLowerCase())) { await page.waitForTimeout(300); if (!(await text()).includes(m.setting.toLowerCase())) fail(`gui ${gui}`, m.id, 'setting not shown:', m.setting); }
		const o = await off(); if (o.length) fail(`gui ${gui}`, m.id, 'off stage:', o.join(' / '));
	}
	for (const e of await page.evaluate(() => Object.keys(Core.editors))) {
		await page.evaluate((x) => { Draft.closeAll(); return Draft.openEditor(x); }, e); await page.waitForTimeout(350);
		const first = await page.evaluate((x) => { const ed = Core.editors[x]; return ed.items(ed.filters[0]?.id).slice(0, 3).map((i) => i.title.toLowerCase()); }, e), t = await text();
		if (!first.some((f) => t.includes(f))) fail(`gui ${gui}`, 'editor', e, 'shows none of', first.join(', '));
		const o = await off(); if (o.length) fail(`gui ${gui}`, 'editor', e, 'off stage:', o.join(' / '));
	}
	for (const [q, want] of [['pest', 'pest timer'], ['enderman scream', 'enderman scream'], ['tracer', 'tracer'], ['honeyh', 'honeyhives']]) {
		await page.evaluate((x) => { Draft.closeAll(); return Draft.search(x); }, q); await page.waitForTimeout(250);
		if (!(await text()).includes(want)) fail(`gui ${gui}`, 'search', q, 'does not show', want);
	}
	await page.evaluate(() => Draft.closeAll());
	await page.keyboard.type('chat'); await page.waitForTimeout(250);
	if (!(await text()).includes('chat')) fail(`gui ${gui}`, 'typing anywhere does not search');
	for (let i = 0; i < 6; i++) await page.keyboard.press('Escape');
	if (await page.evaluate(() => Core.isOpen)) fail(`gui ${gui}`, 'six times Escape does not close the menu');
	await page.close();
}
await browser.close();
console.log(bad ? `${bad} problems` : 'OK');
process.exit(bad ? 1 : 0);
