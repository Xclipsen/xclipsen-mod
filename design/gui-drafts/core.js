/*
 * Shared model of the GUI drafts. It holds the mod's real modules and settings (data.js, exported from the mod) and
 * sample content for the editors, and it does everything that is not design: state, search, slider and key logic,
 * scaling. It draws almost nothing; every draft brings its own look. See CONTRACT.md.
 */
(() => {
	'use strict';
	const D = window.DATA;
	const listeners = new Set();
	const emit = (type, target) => listeners.forEach((fn) => fn({ type, target }));
	const el = (tag, cls, text) => {
		const node = document.createElement(tag);
		if (cls) node.className = cls;
		if (text != null) node.textContent = text;
		return node;
	};
	const clamp = (v, a, b) => Math.min(b, Math.max(a, v));
	const words = (id) => id.replace(/[._/]+/g, ' ').replace(/\b\w/g, (c) => c.toUpperCase()).trim();

	// ---------------------------------------------------------------- settings
	let nextId = 0;
	/** Makes a setting; the same shape as the exported ones, so editors and modules use one renderer. */
	const S = (t, l, v, extra = {}) => ({ id: 'x' + nextId++, t, l, v, def: v, d: null, ...extra });
	const percent = (l, v = 100, extra = {}) => S('slider', l, v, { min: 0, max: 200, step: 5, suf: '%', dec: 0, def: 100, ...extra });

	const modules = D.modules.map((m) => {
		const flat = [];
		const mod = { ...m, def: m.on, groups: m.groups.map((g) => ({ label: g.label, settings: [] })) };
		m.groups.forEach((g, gi) => g.settings.forEach((s, si) => {
			const copy = { ...s, id: `${m.id}/${gi}/${si}`, mod, group: g.label };
			if (copy.t === 'search') { copy.o = [...(copy.o || [])]; if (copy.text && !copy.o.includes(copy.text)) copy.o.unshift(copy.text); copy.v = Math.max(0, copy.o.indexOf(copy.text)); }
			if (copy.t === 'grid') copy.v = [...copy.on];
			if (copy.t === 'action') copy.v = copy.text;
			copy.def = Array.isArray(copy.v) ? [...copy.v] : copy.v;
			if (copy.t === 'sound') { copy.volDef = copy.vol; copy.pitDef = copy.pit; }
			flat.push(copy);
			mod.groups[gi].settings.push(copy);
		}));
		mod.settings = flat;
		return mod;
	});
	// The Particle Manager is being built right now and is not in the export yet.
	const soundIndex = modules.findIndex((m) => m.id === 'SOUND_MANAGER');
	if (!modules.some((m) => m.id === 'PARTICLE_MANAGER')) {
		modules.splice(soundIndex + 1, 0, {
			id: 'PARTICLE_MANAGER', label: 'Particle Manager', cat: 'VISUALS', toggle: true, on: true, def: true, groups: [], settings: [],
			desc: 'Shows more, fewer or none of any particle: smoke, crits, enchant glyphs, and the splinters and dust of broken blocks. Lists what you just saw.',
		});
	}
	const byId = new Map(modules.map((m) => [m.id, m]));
	const EDITOR_OF = { SOUND_MANAGER: 'sounds', PARTICLE_MANAGER: 'particles', WAYPOINTS: 'waypoints', CUSTOM_ESP: 'esp', PROFILES: 'profiles', DAILIES: 'dailies', MACRO_LAUNCHER: 'macros', MINIGAMES: 'minigames' };
	for (const [id, editor] of Object.entries(EDITOR_OF)) if (byId.has(id)) byId.get(id).editor = editor;
	// The buttons that open an editor in its own window today: in every draft the editor is part of the menu.
	for (const m of modules) if (m.editor) for (const g of m.groups) g.settings = g.settings.filter((s) => !(s.t === 'button' && /editor|open|hub|overview|choose/i.test(s.l)));
	for (const m of modules) { m.groups = m.groups.filter((g) => g.settings.length); m.settings = m.groups.flatMap((g) => g.settings); }

	const parentOf = (s, i) => byId.get(s.id.split('/')[0])._flat[i];
	for (const m of modules) m._flat = D.modules.find((x) => x.id === m.id)?.groups.flatMap((g, gi) => g.settings.map((_, si) => `${m.id}/${gi}/${si}`)).map((id) => m.settings.find((s) => s.id === id)) || [];
	const visible = (s) => {
		if (s.hidden) return false;
		if (s.show) { const p = parentOf(s, s.show.i); if (p && p.v !== s.show.v) return false; }
		if (s.showIn) { const p = parentOf(s, s.showIn.i); if (p && !s.showIn.in.includes(p.v)) return false; }
		return s.when ? s.when() : true;
	};
	const enabled = (s) => {
		if (!s.enable) return true;
		const p = parentOf(s, s.enable.i);
		return !p || p.v === s.enable.v;
	};
	const num = (v, dec) => Number(v).toLocaleString('en-US', { minimumFractionDigits: dec, maximumFractionDigits: dec, useGrouping: Math.abs(v) >= 10000 });
	/** The value as the mod shows it. */
	const text = (s) => {
		switch (s.t) {
			case 'toggle': return s.v ? 'On' : 'Off';
			case 'slider': return s.minText && s.v === s.min && !/\d/.test(s.minText) ? s.minText : (s.pre || '') + num(s.v * (s.mul || 1), s.dec || 0) + (s.suf || '');
			case 'color': return s.v;
			case 'sound': return soundTitle(s.v);
			case 'select': case 'search': return String((s.o || [])[s.v] ?? s.text ?? '');
			case 'text': return s.masked && s.v ? '*'.repeat(Math.min(12, s.v.length)) : s.v || s.ph || '';
			case 'key': return s.v || 'None';
			case 'grid': return s.v.length + ' selected';
			default: return s.v ?? s.text ?? '';
		}
	};
	const set = (s, v) => {
		if (s.t === 'slider') v = clamp(Math.round((v - s.min) / s.step) * s.step + s.min, s.min, s.max);
		if (s.t === 'slider') v = +v.toFixed(6);
		s.v = v;
		s.onSet?.(v);
		emit('setting', s);
	};
	const pct = (s) => (s.max <= s.min ? 0 : (s.v - s.min) / (s.max - s.min));
	const isChanged = (x) => x.settings ? x.settings.some(isChanged) || (x.toggle && x.on !== x.def)
		: x.t === 'sound' ? x.v !== x.def || x.vol !== x.volDef || x.pit !== x.pitDef
		: Array.isArray(x.v) ? x.v.join() !== x.def.join() : !['button', 'note', 'action'].includes(x.t) && x.v !== x.def;
	const reset = (s) => { if (s.t === 'sound') { s.vol = s.volDef; s.pit = s.pitDef; } set(s, Array.isArray(s.def) ? [...s.def] : s.def); };
	const toggleModule = (m, on = !m.on) => { if (m.toggle) { m.on = on; emit('module', m); } };
	/** Volume and pitch of a sound setting as two ordinary sliders. */
	const soundSliders = (s) => s._sliders ||= [
		S('slider', 'Volume', s.vol, { min: 0, max: 2, step: 0.05, dec: 2, onSet: (v) => { s.vol = v; } }),
		S('slider', 'Pitch', s.pit, { min: 0.1, max: 2, step: 0.05, dec: 2, onSet: (v) => { s.pit = v; } }),
	];

	// ---------------------------------------------------------------- sounds and particles
	const DROP = new Set(['entity', 'block', 'item', 'music', 'ambient', 'event', 'ui', 'weather', 'enchant', 'particle']);
	const soundGroup = (id) => {
		const p = id.replace(/^minecraft:/, '').split('.');
		const start = DROP.has(p[0]) && p.length > 1 ? 1 : 0;
		return words(p.length - start > 1 ? p[start] : p[0]);
	};
	const soundTitle = (id) => {
		const p = String(id || '').replace(/^minecraft:/, '').split('.');
		return words((DROP.has(p[0]) && p.length > 1 ? p.slice(1) : p).join(' ')) || 'None';
	};
	const soundKind = (id) => ({ entity: 'Mobs', block: 'Blocks', item: 'Items', music: 'Music', ambient: 'Ambient', ui: 'Interface', event: 'Events' }[id.split('.')[0]] || 'Other');
	const PARTICLE_GROUPS = [
		['Blocks', /^block|falling_dust|brush|terrain/], ['Smoke and fire', /smoke|flame|lava|campfire|ash|spore$/], ['Water', /water|bubble|splash|rain|fishing|dolphin|current|nautilus|geyser|noxious|sulfur/],
		['Combat', /crit|damage|sweep|hit|explosion|sonic|gust|totem|flash|trial|vault|infested|raid|ominous/], ['Magic', /enchant|effect|portal|witch|end_rod|dragon|soul|sculk|glow|electric|trail|vibration|shriek|firefly/],
		['Nature', /leaves|spore|nectar|honey|snow|egg|blossom|composter|cherry|slime/],
	];
	const particleGroup = (id) => (PARTICLE_GROUPS.find(([, re]) => re.test(id)) || ['Other'])[0];
	const RECENT_SOUNDS = [['entity.shulker.hurt_closed', 0, 1.2], ['block.note_block.pling', 1, 2], ['entity.arrow.hit_player', 2, 1], ['entity.experience_orb.pickup', 2, 1.4], ['entity.enderman.teleport', 4, 1], ['block.amethyst_block.chime', 6, 0.8], ['entity.shulker.shoot', 9, 1],
		['entity.player.levelup', 14, 1], ['block.wood.break', 15, 0.8], ['entity.bat.takeoff', 21, 1.1], ['entity.generic.explode', 38, 1], ['block.chest.open', 52, 1], ['ui.button.click', 58, 1]];
	const RECENT_PARTICLES = [['block_break', 0], ['block_hit', 0], ['crit', 2], ['enchanted_hit', 2], ['campfire_cosy_smoke', 3], ['tinted_leaves', 5], ['dust', 7], ['portal', 11], ['firework', 26], ['flame', 33]];
	const ago = (s) => s === 0 ? 'now' : s < 60 ? s + ' s ago' : Math.round(s / 60) + ' min ago';
	const CHANGED = { 'entity.enderman.scream': 0, 'entity.enderman.stare': 0, 'entity.bat.ambient': 25, 'block.note_block.pling': 160, 'weather.rain': 30, 'entity.generic.explode': 45, campfire_cosy_smoke: 0, campfire_signal_smoke: 0, block_break: 0, crit: 50 };

	const levelItems = (ids, group, title, kind, recent) => {
		const groups = new Map();
		const items = ids.map((id) => {
			const g = group(id);
			if (!groups.has(g)) groups.set(g, percent('All ' + g, 100, { isGroup: true }));
			const quick = percent('Volume', CHANGED[id] ?? 100);
			quick.pathText = title(id);
			return { id, title: title(id), group: g, kind: kind(id), quick, fields: [quick], recent: recent.find((r) => r[0] === id) };
		});
		for (const it of items) {
			it.groupLevel = groups.get(it.group);
			if (it.recent) it.sub = ago(it.recent[1]) + (it.recent[2] ? ' · pitch ' + it.recent[2].toFixed(2) : '');
		}
		return { items, groups };
	};
	const filterLevels = (items, recent, f) => f === 'recent' ? recent.map((r) => items.find((i) => i.id === r[0])).filter(Boolean)
		: f === 'changed' ? items.filter((i) => i.quick.v !== 100) : items;

	// ---------------------------------------------------------------- editors (sample content, real structure)
	const TYPES = ['Waypoint', 'Outlined Waypoint', 'Highlight', 'Outlined Highlight', 'Outline'];
	const ISLANDS = ['Hub', 'Garden', 'The Park', 'Galatea', 'Torrhus Canyon', 'Dwarven Mines', 'Crystal Hollows', 'Mineshaft', 'Spider\'s Den', 'The End', 'Crimson Isle', 'Dungeon Hub', 'Catacombs', 'The Rift', 'Safari', 'Private Island'];
	const point = (name, x, y, z, color = '#00FF00', ether = 0) => {
		const f = [S('text', 'Name', name), S('text', 'X', String(x)), S('text', 'Y', String(y)), S('text', 'Z', String(z)), S('color', 'Color', color), S('slider', 'Opacity', 50, { min: 5, max: 100, step: 5, suf: '%', dec: 0 }), S('select', 'Etherwarp', ether, { o: ['Off', 'Etherwarp', 'Etherwarp chain'] })];
		return { id: 'wp' + nextId++, get title() { return f[0].v; }, get sub() { return `${f[1].v}, ${f[2].v}, ${f[3].v}`; }, on: true, get color() { return f[4].v; }, x, y, z, fields: f };
	};
	const wpGroup = (name, island, ordered, pts) => {
		const f = [S('text', 'Name', name), S('select', 'Island', ISLANDS.indexOf(island), { o: ISLANDS }), S('toggle', 'Ordered route', ordered), S('toggle', 'Show through walls', true), S('select', 'Style', 1, { o: TYPES }), S('toggle', 'Show names', true),
			S('toggle', 'Show the full route', ordered), S('toggle', 'Route line through all points', false), S('slider', 'Hide within', 0, { min: 0, max: 32, step: 1, suf: ' blocks', dec: 0, minText: 'Off' }), S('toggle', 'Only where a block is', false)];
		return { id: 'wg' + nextId++, get title() { return f[0].v; }, get sub() { return `${ISLANDS[f[1].v]}, ${this.children.length} points${f[2].v ? ', ordered' : ''}`; }, get group() { return ISLANDS[f[1].v]; }, on: true, fields: f, children: pts };
	};
	const waypointGroups = [
		wpGroup('Hideonleaf route', 'Galatea', true, [point('Start tree', -642, 122, 31, '#38E8B0', 1), point('Shulker 1', -655, 129, 44, '#38E8B0', 2), point('Shulker 2', -671, 126, 58, '#38E8B0', 2), point('Ledge', -688, 131, 49, '#38E8B0', 1), point('Shulker 3', -701, 124, 27, '#38E8B0', 2), point('Back to start', -660, 121, 19, '#38E8B0', 1)]),
		wpGroup('Honeyhives', 'Torrhus Canyon', false, [point('North wall', 212, 88, -140, '#FFC53D'), point('Bridge', 241, 95, -118, '#FFC53D'), point('Under the arch', 263, 79, -96, '#FFC53D'), point('Waterfall', 230, 71, -61, '#FFC53D')]),
		wpGroup('Tungsten veins', 'Dwarven Mines', false, [point('Base camp vein', -9, 124, 232, '#C7C9D9'), point('Deep vein', 34, 117, 268, '#C7C9D9'), point('Side tunnel', 58, 121, 291, '#C7C9D9')]),
		wpGroup('Fairy Grottos', 'Crystal Hollows', false, [point('Grotto 1', 401, 88, 633, '#FF7AD9'), point('Grotto 2', 512, 104, 720, '#FF7AD9')]),
		wpGroup('Fishing spots', 'Crimson Isle', false, [point('Lava lake', -361, 81, -702, '#FF6B3D'), point('Behind the Dojo', -240, 112, -590, '#FF6B3D')]),
	];
	const espRule = (name, kind, filter, islands, color, mode, tracer, label, on = true) => {
		const kinds = ['Hypixel Mob', 'Name', 'Mob', 'Player', 'Dropped Item', 'Block', 'Display', 'Skin'];
		const f = [S('text', 'Name', name), S('select', 'Target', kinds.indexOf(kind), { o: kinds }), S('text', 'Filter', filter, { ph: 'minecraft:zombie' }), S('select', 'Match', 0, { o: ['Contains', 'Exact', 'Starts with'], when: () => kinds[f[1].v] === 'Name' }), S('text', 'Islands', islands, { ph: 'Every island' }),
			S('color', 'Color', color), S('select', 'Draw as', mode, { o: ['Glow', 'Box'] }), S('toggle', 'Fill', true), S('toggle', 'Tracer', tracer), S('toggle', 'Label', label), S('slider', 'Distance', 64, { min: 8, max: 128, step: 8, suf: ' blocks', dec: 0 }), S('toggle', 'Sound when found', false)];
		return { id: 'er' + nextId++, get title() { return f[0].v; }, get sub() { return `${kinds[f[1].v]}, ${f[4].v || 'every island'}`; }, get group() { return kinds[f[1].v]; }, on, get color() { return f[5].v; }, fields: f };
	};
	const espRules = [
		espRule('Goblins', 'Hypixel Mob', 'Goblin', 'Dwarven Mines, Crystal Hollows', '#FFAA00', 1, false, true), espRule('Pests', 'Hypixel Mob', 'Pests', 'Garden', '#7CFF4F', 1, true, true), espRule('Titanium', 'Block', 'minecraft:polished_diorite', 'Dwarven Mines', '#E8E8F0', 1, false, false),
		espRule('Key Guardian', 'Name', 'Key Guardian', 'Crystal Hollows', '#C77DFF', 0, true, true, false), espRule('Players', 'Player', '', '', '#36C5F0', 0, false, false, false), espRule('Glacite Walkers', 'Name', 'Glacite Walker', 'Dwarven Mines', '#8AD9FF', 0, false, true),
	];
	const profile = (name, islands, keys, sounds, on) => {
		const f = [S('text', 'Name', name), S('text', 'Auto islands', islands, { ph: 'None' }), S('select', 'Sound and particle set', sounds, { o: ['Default', 'Mining quiet', 'Slayer', 'Night'] }), ...keys.map(([l, k]) => S('key', l, k))];
		return { id: 'pr' + nextId++, get title() { return f[0].v; }, get sub() { return (f[1].v || 'By hand') + `, ${keys.length} keys`; }, on, fields: f };
	};
	const profiles = [
		profile('Foraging', 'Galatea, Torrhus Canyon', [['/warp galatea', 'G'], ['/pets', 'V'], ['Loadout 3', '3'], ['Etherwarp waypoint', 'Mouse 4']], 0, true), profile('Mining', 'Dwarven Mines, Crystal Hollows', [['/commissions', 'C'], ['Loadout 1', '1'], ['Etherwarp waypoint', 'Mouse 4']], 1, false),
		profile('Farming', 'Garden', [['/warp garden', 'G'], ['/sethome', 'H'], ['Loadout 5', '5']], 0, false), profile('Slayer', '', [['/bank', 'B'], ['Loadout 2', '2']], 2, false), profile('Dungeons', 'Dungeon Hub, Catacombs', [['/party list', 'P'], ['Loadout 4', '4']], 0, false),
	];
	const DAILY_STATE = { tree_gifts: ['138 / 250', 0], mining_commissions: ['2 / 4', 0], experiment_table: ['Open', 0], fetchur: ['Open', 0], honeyhives: ['Refill in 23:10', 1], pest_traps: ['Ready in 41:05', 1], puzzler: ['Done', 2], starlyn_contests: ['1 / 3', 0], forest_whispers: ['Done', 2], daily_grind_glacite: ['Done', 2] };
	const dailies = D.dailies.map((t) => {
		const st = DAILY_STATE[t.id];
		const f = [S('toggle', 'Track this task', t.rec || !!st), S('toggle', 'Remind me when it is ready', t.reset === 'Cooldown')];
		return { id: 'da_' + t.id, title: t.name, sub: t.desc, group: t.group, status: st ? st[0] : t.reset === 'Cooldown' ? 'Ready' : 'Open', done: st?.[1] === 2, wait: st?.[1] === 1, get on() { return f[0].v; }, set on(v) { set(f[0], v); }, fields: f, reset: t.reset };
	});
	const macros = [['Hideonleaf Macro', 'HIDEONLEAF_MACRO', 'Running, 38 min', true], ['Auto Miner', 'AUTO_MINER', 'Stopped', false], ['Commission Macro', 'COMMISSION_MACRO', 'Stopped', false], ['Divan Treasure Macro', 'DIVAN_TREASURE_MACRO', 'Needs Crystal Hollows', false], ['Auto Experiments', 'EXPERIMENTS', 'Needs Private Island', false]]
		.map(([title, module, sub, on]) => ({ id: 'ma_' + module, title, sub, on, module, group: 'Macros', fields: [S('select', 'Profile on start', 0, { o: ['Keep current', ...profiles.map((p) => p.title)] }), S('select', 'Loadout on start', 0, { o: ['Keep current', '1', '2', '3', '4', '5'] })] }));
	const games = ['Connect Four', 'Tic-Tac-Toe', 'Ultimate Tic-Tac-Toe', 'Checkers', 'Reversi', 'Battleship', 'Dots and Boxes', 'Rock Paper Scissors', '2048', 'Minesweeper', 'Snake', 'Memory'].map((title, i) => ({ id: 'ga' + i, title, sub: i < 8 ? 'Against a friend or the computer' : 'Alone', group: i < 8 ? 'Together' : 'Alone', on: undefined, fields: [S('select', 'Difficulty', 1, { o: ['Easy', 'Normal', 'Hard'] }), S('button', i < 8 ? 'Invite a player' : 'Start')] }));

	const sound = levelItems(D.sounds, soundGroup, soundTitle, soundKind, RECENT_SOUNDS);
	const particle = levelItems(['block_break', 'block_hit', ...D.particles.filter((p) => p !== 'block')], particleGroup, (id) => ({ block_break: 'Broken block dust', block_hit: 'Block hit splinters' }[id] || words(id)), particleGroup, RECENT_PARTICLES);
	for (const i of particle.items) i.quick.l = 'Amount';
	// A sound heard at several pitches can have one level per pitch.
	const pling = sound.items.find((i) => i.id === 'block.note_block.pling');
	if (pling) pling.fields = [pling.quick, percent('Only at pitch 2.00', 180), percent('Only at pitch 1.00', 100)];
	const levelFilters = [{ id: 'recent', label: 'Recent' }, { id: 'all', label: 'All' }, { id: 'changed', label: 'Changed' }];
	const all = (list) => () => list;
	const add = (list, make) => ({ label: 'Add', icon: 'PLUS', run: () => { const it = make(); list.unshift(it); emit('editor', it); return it; } });
	const editors = {
		sounds: { title: 'Sound Manager', noun: 'sounds', filters: levelFilters, items: (f = 'recent') => filterLevels(sound.items, RECENT_SOUNDS, f), groupLevels: sound.groups, play: true, actions: [{ label: 'Reset all', danger: true, confirm: 'Reset all?', run: () => sound.items.forEach((i) => reset(i.quick)) }] },
		particles: { title: 'Particle Manager', noun: 'particles', filters: levelFilters, items: (f = 'recent') => filterLevels(particle.items, RECENT_PARTICLES, f), groupLevels: particle.groups, actions: [{ label: 'Reset all', danger: true, confirm: 'Reset all?', run: () => particle.items.forEach((i) => reset(i.quick)) }] },
		waypoints: { title: 'Waypoints', noun: 'waypoint groups', filters: [{ id: 'here', label: 'This island' }, { id: 'all', label: 'All' }], items: (f = 'all') => f === 'here' ? waypointGroups.filter((g) => g.group === Core.island) : waypointGroups, map: true,
			actions: [add(waypointGroups, () => wpGroup('New group', Core.island, false, [point('Here', -642, 122, 31)])), { label: 'Import', icon: 'SHARE', run: () => {} }], addChild: (g) => { const p = point('Waypoint ' + (g.children.length + 1), -640 + Math.round(Math.random() * 40), 122, 30 + Math.round(Math.random() * 30)); g.children.push(p); emit('editor', g); return p; } },
		esp: { title: 'Custom ESP', noun: 'rules', filters: [{ id: 'all', label: 'All' }, { id: 'on', label: 'On' }], items: (f = 'all') => f === 'on' ? espRules.filter((r) => r.on) : espRules, actions: [add(espRules, () => espRule('New rule', 'Mob', '', '', '#36C5F0', 1, false, false))], templates: ['Goblins', 'Pests', 'Titanium', 'Players'] },
		profiles: { title: 'Profiles', noun: 'profiles', filters: [], items: all(profiles), single: true, activate: (p) => { profiles.forEach((x) => { x.on = x === p; }); emit('editor', p); }, actions: [add(profiles, () => profile('New profile', '', [], 0, false))] },
		dailies: { title: 'Dailies', noun: 'tasks', filters: [{ id: 'open', label: 'Open' }, { id: 'tracked', label: 'Tracked' }, { id: 'all', label: 'All' }], items: (f = 'open') => f === 'all' ? dailies : dailies.filter((t) => t.on && (f === 'tracked' || !t.done)), complete: (t, done = !t.done) => { t.done = done; t.status = done ? 'Done' : 'Open'; emit('editor', t); }, actions: [] },
		macros: { title: 'Macro Launcher', noun: 'macros', filters: [], items: all(macros), start: (m) => { const on = !m.on; macros.forEach((x) => { if (x.on) { x.on = false; x.sub = 'Stopped'; } }); m.on = on; m.sub = on ? 'Running, just started' : 'Stopped'; emit('editor', m); }, actions: [] },
		minigames: { title: 'Minigames', noun: 'games', filters: [], items: all(games), actions: [] },
	};
	for (const [id, e] of Object.entries(editors)) {
		e.id = id;
		e.module = modules.find((m) => m.editor === id) || null;
		/** Removes an item (or a child of [parent]); sounds, particles, dailies, macros and games cannot be removed. */
		e.canRemove = ['waypoints', 'esp', 'profiles'].includes(id);
		e.remove = (it, parent) => { const list = parent ? parent.children : { waypoints: waypointGroups, esp: espRules, profiles }[id]; const i = list?.indexOf(it) ?? -1; if (i >= 0) { list.splice(i, 1); emit('editor', it); } };
	}

	// ---------------------------------------------------------------- HUD
	const hud = [
		{ id: 'dailies', title: 'Dailies', module: 'DAILIES', x: 0.012, y: 0.12, lines: [[['Dailies: ', '#FFFF55'], ['4 open', '#55FFFF']], [['Superpairs', '#FFFFFF']], [['Fetchur', '#FFFFFF']], [['Mining Commissions ', '#FFFFFF'], ['2/4', '#AAAAAA']], [['250 Tree Gifts ', '#FFFFFF'], ['138/250', '#AAAAAA']]] },
		{ id: 'commissions', title: 'Commissions', module: 'COMMISSIONS', x: 0.012, y: 0.36, lines: [[['Commissions', '#55FFFF']], [['Mithril Miner ', '#FFFFFF'], ['71%', '#55FF55'], [' 142 left', '#AAAAAA']], [['Goblin Slayer ', '#FFFFFF'], ['40%', '#FFFF55']], [['Titanium Miner ', '#FFFFFF'], ['DONE', '#55FF55']]] },
		{ id: 'pest', title: 'Pest Timer', module: 'PEST_TIMER', x: 0.42, y: 0.05, lines: [[['Pests in ', '#FFAA00'], ['2:41', '#FFFFFF']]] },
		{ id: 'pickaxe', title: 'Pickaxe Cooldown', module: 'PICKAXE_COOLDOWN', x: 0.44, y: 0.62, lines: [[['Mining Speed Boost ', '#FFAA00'], ['34s', '#FF5555']]] },
		{ id: 'rng', title: 'Slayer RNG meter', module: 'SLAYER', x: 0.36, y: 0.72, lines: [[['High Class Archfiend Dice ', '#FFFFFF'], ['in ', '#AAAAAA'], ['351 ', '#FFFF55'], ['bosses', '#AAAAAA']]] },
		{ id: 'profit', title: 'Hideonleaf profit', module: 'HIDEONLEAF_MACRO', x: 0.012, y: 0.58, lines: [[['Hideonleaf Macro ', '#FFAA00'], ['38m', '#AAAAAA']], [['Shards/h ', '#AAAAAA'], ['212', '#FFFFFF']], [['Coins/h ', '#AAAAAA'], ['14.2M', '#FFAA00']], [['Hunting XP/h ', '#AAAAAA'], ['96k', '#55FFFF']]] },
		{ id: 'profile', title: 'Active profile', module: 'PROFILES', x: 0.012, y: 0.95, lines: [[['Profile: ', '#AAAAAA'], ['Foraging', '#55FF55']]] },
		{ id: 'spotify', title: 'Spotify Lyrics', module: 'SPOTIFY_LYRICS', x: 0.76, y: 0.84, card: true, lines: [[['Now playing', '#1DB954']], [['Song title', '#FFFFFF']], [['Artist', '#AAAAAA']]] },
	].map((h) => ({ ...h, scale: 1, def: { x: h.x, y: h.y, scale: 1 } }));
	/** One HUD element as it looks in game (pixel text with a shadow); position and scale are up to the caller. */
	const hudDom = (h) => {
		const box = el('div', 'hud-el' + (h.card ? ' hud-card' : ''));
		box.dataset.hud = h.id;
		for (const line of h.lines) { const row = el('div'); for (const [t, c] of line) { const span = el('span', '', t); span.style.color = c; row.append(span); } box.append(row); }
		return box;
	};
	const LIVE = { PEST_TIMER: 'Pests in 2:41', DAILIES: '4 open', COMMISSIONS: '1 of 3 done', PICKAXE_COOLDOWN: 'Ready in 34s', SPOTIFY_LYRICS: 'Song title', HIDEONLEAF_MACRO: 'Running, 38 min', PROFILES: 'Foraging', SOUND_MANAGER: '6 changed', PARTICLE_MANAGER: '4 changed', WAYPOINTS: '17 points', CUSTOM_ESP: '4 rules on', SLAYER: '351 bosses left', MINIGAMES: '2 friends online' };

	// ---------------------------------------------------------------- search
	const index = [];
	const norm = (s) => String(s || '').toLowerCase();
	for (const m of modules) {
		index.push({ kind: 'module', module: m, title: m.label, path: catLabel(m.cat), hay: norm(m.label), more: norm(m.desc) });
		for (const s of m.settings) if (s.l) index.push({ kind: 'setting', module: m, setting: s, title: s.l, path: m.label + (s.group ? ' › ' + s.group : ''), hay: norm(s.l), more: norm(m.label + ' ' + s.group + ' ' + (s.d || '')) });
	}
	for (const e of Object.values(editors)) for (const it of e.items('all')) {
		index.push({ kind: 'item', editor: e, module: e.module, item: it, title: it.title, path: e.title + (it.group && it.group !== it.title ? ' › ' + it.group : ''), hay: norm(it.title), more: norm(it.group) });
		for (const c of it.children || []) index.push({ kind: 'item', editor: e, module: e.module, parent: it, item: c, title: c.title, path: e.title + ' › ' + it.title, hay: norm(c.title), more: norm(it.title) });
	}
	for (const h of hud) index.push({ kind: 'hud', hud: h, module: byId.get(h.module), title: h.title, path: 'HUD position', hay: norm(h.title), more: 'hud position move' });
	const KIND_BONUS = { module: 30, setting: 12, hud: 6, item: 0 };
	/** Best matches over modules, settings, editor items and HUD elements; every word of the query has to occur. */
	const search = (query, { limit = 60, kinds = null } = {}) => {
		const ws = norm(query).split(/\s+/).filter(Boolean);
		if (!ws.length) return [];
		const out = [];
		for (const e of index) {
			if (kinds && !kinds.includes(e.kind)) continue;
			let score = KIND_BONUS[e.kind];
			for (const w of ws) {
				const at = e.hay.indexOf(w);
				if (at === 0) score += 60; else if (at > 0 && e.hay[at - 1] === ' ') score += 45; else if (at > 0) score += 25;
				else if (e.more.includes(w)) score += 8; else { score = -1; break; }
			}
			if (score > 0) out.push({ ...e, score: score - e.hay.length / 100, at: e.hay.indexOf(ws[0]), len: ws[0].length });
		}
		return out.sort((a, b) => b.score - a.score).slice(0, limit);
	};
	function catLabel(id) { return D.categories.find((c) => c.id === id)?.label || id; }

	// ---------------------------------------------------------------- DOM helpers
	const ICONS = ['MINING', 'GARDEN', 'GALATEA', 'SAFARI', 'DUNGEON', 'SKYBLOCK', 'VISUALS', 'CONTROLS', 'SOCIAL', 'SYSTEM', 'HUD_EDITOR', 'BACK', 'PLUS', 'TRASH', 'CHEVRON_UP', 'CHEVRON_DOWN', 'CHEVRON_RIGHT', 'CHECK', 'MAP', 'SHARE', 'PIN', 'FILTER'];
	/** One of the mod's own 9x9 pixel icons, drawn in currentColor. [size] should be a multiple of 9. */
	const icon = (name, size = 9) => {
		const i = el('i', 'px-icon');
		i.setAttribute('aria-hidden', 'true');
		const n = Math.max(0, ICONS.indexOf(name));
		i.style.cssText = `display:inline-block;flex:none;width:${size}px;height:${size}px;background:currentColor;-webkit-mask:url(${D.icons}) -${n * size}px 0/${ICONS.length * size}px ${size}px no-repeat;mask:url(${D.icons}) -${n * size}px 0/${ICONS.length * size}px ${size}px no-repeat;image-rendering:pixelated`;
		return i;
	};
	const scaleNow = () => document.getElementById('stage').getBoundingClientRect().width / document.getElementById('stage').offsetWidth || 1;
	/** Makes [track] a slider for setting [s]: drag, click, wheel with Shift, arrow keys. Redraw on Core.on('setting'). */
	const bindSlider = (track, s) => {
		track.tabIndex = 0;
		track.setAttribute('role', 'slider');
		const aria = () => { track.setAttribute('aria-valuemin', s.min); track.setAttribute('aria-valuemax', s.max); track.setAttribute('aria-valuenow', s.v); track.setAttribute('aria-valuetext', text(s)); track.setAttribute('aria-label', s.l); };
		aria();
		const at = (ev) => { const r = track.getBoundingClientRect(); set(s, s.min + clamp((ev.clientX - r.left) / r.width, 0, 1) * (s.max - s.min)); aria(); };
		track.addEventListener('pointerdown', (ev) => { if (ev.button) return; ev.preventDefault(); ev.stopPropagation(); track.focus({ preventScroll: true }); track.setPointerCapture(ev.pointerId); at(ev); const move = (e) => at(e); track.addEventListener('pointermove', move); track.addEventListener('pointerup', () => track.removeEventListener('pointermove', move), { once: true }); });
		track.addEventListener('keydown', (ev) => { const d = { ArrowLeft: -1, ArrowDown: -1, ArrowRight: 1, ArrowUp: 1 }[ev.key]; if (d) { ev.preventDefault(); ev.stopPropagation(); set(s, s.v + d * s.step); aria(); } });
	};
	/** Calls [done] with the name of the next key or mouse button (null for Escape). Returns a cancel function. */
	const captureKey = (done) => {
		const finish = (v, ev) => { ev.preventDefault(); ev.stopImmediatePropagation(); off(); done(v); };
		const key = (ev) => finish(ev.key === 'Escape' ? null : ev.key === 'Backspace' || ev.key === 'Delete' ? '' : ev.key === ' ' ? 'Space' : ev.key.length === 1 ? ev.key.toUpperCase() : ev.key, ev);
		const mouse = (ev) => finish('Mouse ' + (ev.button + 1), ev);
		const off = () => { removeEventListener('keydown', key, true); removeEventListener('pointerdown', mouse, true); };
		addEventListener('keydown', key, true);
		addEventListener('pointerdown', mouse, true);
		return off;
	};
	/** A long list that only builds the visible rows. row(i) returns an element; call the result's refresh(count) after a change. */
	const vlist = (box, rowHeight, count, row) => {
		box.style.overflowY = 'auto';
		box.style.position ||= 'relative';
		const inner = el('div');
		inner.style.position = 'relative';
		box.append(inner);
		let live = new Map();
		const draw = (fresh) => {
			if (fresh) { live.forEach((n) => n.remove()); live = new Map(); }
			inner.style.height = count * rowHeight + 'px';
			const from = Math.max(0, Math.floor(box.scrollTop / rowHeight) - 3), to = Math.min(count, Math.ceil((box.scrollTop + (box.clientHeight || 400)) / rowHeight) + 3);
			live.forEach((n, i) => { if (i < from || i >= to) { n.remove(); live.delete(i); } });
			for (let i = from; i < to; i++) if (!live.has(i)) { const n = row(i); n.style.position = 'absolute'; n.style.left = n.style.right = '0'; n.style.top = i * rowHeight + 'px'; n.style.height = rowHeight + 'px'; inner.append(n); live.set(i, n); }
		};
		box.addEventListener('scroll', () => draw(false), { passive: true });
		new ResizeObserver(() => draw(false)).observe(box);
		draw(true);
		return { refresh: (c = count, keep = false) => { count = c; if (!keep) box.scrollTop = 0; draw(true); }, scrollTo: (i) => { box.scrollTop = Math.max(0, i * rowHeight - box.clientHeight / 2); draw(false); } };
	};
	const rgb = (hex) => { const n = parseInt(String(hex).slice(1), 16) || 0; return [n >> 16 & 255, n >> 8 & 255, n & 255]; };
	const toHex = (r, g, b) => '#' + [r, g, b].map((v) => Math.round(clamp(v, 0, 255)).toString(16).padStart(2, '0')).join('').toUpperCase();
	const hsv = (hex) => { const [r, g, b] = rgb(hex).map((v) => v / 255), mx = Math.max(r, g, b), d = mx - Math.min(r, g, b); const h = !d ? 0 : mx === r ? ((g - b) / d + 6) % 6 : mx === g ? (b - r) / d + 2 : (r - g) / d + 4; return [h * 60, mx ? d / mx : 0, mx]; };
	const fromHsv = (h, s, v) => { const f = (n) => { const k = (n + h / 60) % 6; return (v - v * s * Math.max(0, Math.min(k, 4 - k, 1))) * 255; }; return toHex(f(5), f(3), f(1)); };
	/** An unstyled colour picker (plane, hue bar, hex field) for setting [s]; style it through .cp, .cp-plane, .cp-hue, .cp-hex. */
	const colorPicker = (s) => {
		let [h, sat, v] = hsv(s.v);
		const box = el('div', 'cp'), plane = el('div', 'cp-plane'), hue = el('div', 'cp-hue'), hex = el('input', 'cp-hex'), knob = el('b', 'cp-knob'), mark = el('b', 'cp-mark');
		plane.append(knob); hue.append(mark); box.append(plane, hue, hex);
		hex.maxLength = 7; hex.spellcheck = false; hex.setAttribute('aria-label', 'Hex color');
		const draw = () => { plane.style.background = `linear-gradient(to top,#000,transparent),linear-gradient(to right,#fff,hsl(${h} 100% 50%))`; knob.style.left = sat * 100 + '%'; knob.style.top = (1 - v) * 100 + '%'; mark.style.left = h / 3.6 + '%'; if (document.activeElement !== hex) hex.value = s.v; };
		const drag = (node, fn) => node.addEventListener('pointerdown', (ev) => { ev.preventDefault(); ev.stopPropagation(); node.setPointerCapture(ev.pointerId); const go = (e) => { const r = node.getBoundingClientRect(); fn(clamp((e.clientX - r.left) / r.width, 0, 1), clamp((e.clientY - r.top) / r.height, 0, 1)); set(s, fromHsv(h, sat, v)); draw(); }; go(ev); node.addEventListener('pointermove', go); node.addEventListener('pointerup', () => node.removeEventListener('pointermove', go), { once: true }); });
		drag(plane, (x, y) => { sat = x; v = 1 - y; });
		drag(hue, (x) => { h = Math.min(359.9, x * 360); });
		hex.addEventListener('input', () => { if (/^#[0-9a-f]{6}$/i.test(hex.value)) { [h, sat, v] = hsv(hex.value); set(s, hex.value.toUpperCase()); draw(); } });
		hex.addEventListener('keydown', (ev) => ev.stopPropagation());
		draw();
		return box;
	};
	let audio;
	/** A short tone in place of the game's sound: level in percent and pitch are audible. */
	const play = (id, level = 100, pitch = 1) => {
		try {
			audio ||= new AudioContext();
			const n = [...String(id)].reduce((a, c) => (a * 31 + c.charCodeAt(0)) % 997, 7), o = audio.createOscillator(), g = audio.createGain(), t = audio.currentTime;
			o.type = ['triangle', 'sine', 'square', 'sawtooth'][n % 4]; o.frequency.setValueAtTime((180 + n * 0.7) * pitch, t); o.frequency.exponentialRampToValueAtTime((140 + n * 0.5) * pitch, t + 0.18);
			g.gain.setValueAtTime(Math.max(0.0001, 0.05 * level / 100), t); g.gain.exponentialRampToValueAtTime(0.0001, t + 0.28);
			o.connect(g).connect(audio.destination); o.start(t); o.stop(t + 0.3);
		} catch { /* no audio here */ }
	};

	// ---------------------------------------------------------------- stage
	let opts = {}, open = true, size = 2;
	const fit = () => {
		const stage = document.getElementById('stage'), w = size === 3 ? 640 : 960, h = size === 3 ? 360 : 540;
		stage.style.width = w + 'px'; stage.style.height = h + 'px';
		const k = Math.min(innerWidth / w, innerHeight / h);
		stage.style.transform = `translate(${(innerWidth - w * k) / 2}px, ${(innerHeight - h * k) / 2}px) scale(${k})`;
		stage.dataset.gui = size;
	};
	const applyAccent = (hex) => {
		const [r, g, b] = rgb(hex), root = document.documentElement.style, light = (0.299 * r + 0.587 * g + 0.114 * b) > 150;
		root.setProperty('--accent', hex); root.setProperty('--accent-rgb', `${r} ${g} ${b}`); root.setProperty('--on-accent', light ? '#14141A' : '#FFFFFF');
		Core.accent = hex; emit('accent', hex);
	};
	const setOpen = (v) => { open = v; const stage = document.getElementById('stage'); stage.classList.toggle('closed', !v); document.getElementById('menu').inert = !v; if (v) opts.onOpen?.(); emit('open', v); };
	const Core = window.Core = {
		categories: D.categories, modules, module: (id) => byId.get(id), editors, hud, hudDom, live: (id) => LIVE[id] || null, islands: ISLANDS,
		island: 'Galatea', hereCats: ['GALATEA'], favorites: ['HIDEONLEAF_MACRO', 'WAYPOINTS', 'SOUND_MANAGER', 'DAILIES', 'PICKAXE_COOLDOWN', 'CUSTOM_ESP', 'PROFILES', 'PEST_TIMER'],
		visible, enabled, text, set, pct, reset, isChanged, toggleModule, soundSliders, search, soundTitle, soundGroup, sounds: D.sounds, catLabel,
		on: (fn) => { listeners.add(fn); return () => listeners.delete(fn); }, emit, el, icon, bindSlider, captureKey, vlist, colorPicker, hsv, fromHsv, rgb, play, scale: scaleNow, clamp,
		/** Starts a draft: { accent, onOpen, onEscape() -> true when it closed something itself }. */
		init(options) {
			opts = options;
			const stage = document.getElementById('stage');
			const game = el('div'); game.id = 'game'; stage.prepend(game);
			const hint = el('button', 'reopen', 'Open the menu again (Right Shift)'); hint.addEventListener('click', () => setOpen(true)); stage.append(hint);
			const params = new URLSearchParams(location.search);
			size = params.get('gui') === '3' ? 3 : 2;
			game.style.backgroundImage = `url(img/${params.get('bg') === 'crimson' ? 'crimson' : 'autumn'}.jpg)`;
			applyAccent(/^[0-9a-f]{6}$/i.test(params.get('accent') || '') ? '#' + params.get('accent').toUpperCase() : options.accent);
			addEventListener('resize', fit); fit();
			addEventListener('message', (ev) => { const m = ev.data || {}; if (m.accent) applyAccent(m.accent === 'default' ? options.accent : m.accent); if (m.gui) { size = +m.gui; fit(); emit('size', size); } if (m.bg) game.style.backgroundImage = `url(img/${m.bg}.jpg)`; if (m.focus) focus(); });
			addEventListener('contextmenu', (ev) => ev.preventDefault());
			addEventListener('keydown', (ev) => {
				if (ev.key === 'Shift' && ev.location === 2 && !open) setOpen(true);
				else if (ev.key === 'Escape' && open && !ev.defaultPrevented) { ev.preventDefault(); if (!opts.onEscape?.()) setOpen(false); }
			});
			setOpen(true);
		},
		get isOpen() { return open; }, close: () => setOpen(false),
	};
})();
