// Joins the module export (MockDataExportTest -> build/mock/data.json) with the dailies catalog into data.js.
import { readFileSync, writeFileSync } from 'node:fs';
const root = new URL('../../', import.meta.url).pathname;
const data = JSON.parse(readFileSync(root + 'build/mock/data.json', 'utf8'));
const src = readFileSync(root + 'src/main/kotlin/de/xclipsen/ircbridge/DailiesCatalog.kt', 'utf8');
const groups = Object.fromEntries([...src.matchAll(/^\t\t([A-Z]+)\("([^"]+)", Items/gm)].map((m) => [m[1], m[2]]));
const consts = Object.fromEntries([...src.matchAll(/const val ([A-Z_]+) = "([^"]+)"/g)].map((m) => [m[1], m[2]]));
data.dailies = [...src.matchAll(/^\t\t(task|cooldown)\(("([^"]+)"|[A-Z_]+), "([^"]+)", Group\.([A-Z]+), (.*)$/gm)].map((m) => ({
	id: m[3] || consts[m[2]], name: m[4], group: groups[m[5]], reset: m[1] === 'cooldown' ? 'Cooldown' : m[6].includes('WEEKLY') ? 'Weekly' : 'Daily', desc: m[6].match(/"([^"]+)"/)[1], rec: m[6].includes('recommended = true'),
}));
for (const m of data.modules) for (const g of m.groups) for (const s of g.settings) for (const k of Object.keys(s)) if (s[k] === null || s[k] === '' && k !== 'v') delete s[k];
// Rows whose getter needs a running game: filled in by hand.
for (const m of data.modules) for (const g of m.groups) for (const s of g.settings) if (s.t === 'note') {
	delete s.err;
	if (/Key/.test(s.l)) Object.assign(s, { t: 'key', v: m.id === 'HIDEONLEAF_MACRO' ? 'K' : '' });
	else if (/^Height/.test(s.l)) Object.assign(s, { t: 'action', text: 'Off (click: Y 72)' });
	else if (s.l === 'Update Channel') Object.assign(s, { t: 'select', o: ['Stable', 'Dev', 'Privat'], v: 2 });
}
data.icons = 'data:image/png;base64,' + readFileSync(new URL('img/icons.png', import.meta.url)).toString('base64');
writeFileSync(new URL('data.js', import.meta.url), 'window.DATA = {\n' + Object.entries(data).map(([k, v]) => JSON.stringify(k) + ': ' + (k === 'modules' || k === 'dailies' ? '[\n' + v.map((x) => JSON.stringify(x)).join(',\n') + ']' : JSON.stringify(v))).join(',\n') + '\n};\n');
console.log(data.modules.length, 'modules', data.modules.flatMap((m) => m.groups.flatMap((g) => g.settings)).length, 'settings', data.sounds.length, 'sounds', data.particles.length, 'particles', data.dailies.length, 'dailies');
