// The replay page: data from scripts/miner-replay.py, times are client ticks since the start of the run (20 a second).
const THREE_URL = 'https://cdnjs.cloudflare.com/ajax/libs/three.js/0.160.1/three.module.min.js';
const DATA = JSON.parse(document.getElementById('data').textContent);
const TPS = 20;
const SPEEDS = [0.5, 1, 2, 4, 8];
const LEAD = 20; // a jump lands this many ticks before its event
const CATEGORY = DATA.categories.map(([name, label, note]) => ({ name, label, note }));
const EVENT_COLORS = { warp: 'warp', warpfail: 'futile', ability: 'ability', stop: 'futile', end: 'wait', giveup: 'futile', detour: 'aim', glance: 'aim', hesitate: 'aim' };

const $ = (id) => document.getElementById(id);
const el = (tag, attributes = {}, ...children) => {
	const node = document.createElement(tag);
	for (const [name, value] of Object.entries(attributes)) {
		if (name === 'class') node.className = value;
		else if (name === 'style') node.style.cssText += `;${value}`;
		else if (name === 'swatch') node.style.setProperty('--swatch', `var(--${value})`);
		else if (name.startsWith('on')) node.addEventListener(name.slice(2), value);
		else node.setAttribute(name, value);
	}
	node.append(...children.filter((child) => child !== null && child !== undefined));
	return node;
};
const number = (value, digits) => value.toLocaleString('de-DE', { minimumFractionDigits: digits, maximumFractionDigits: digits });
const seconds = (ticks, digits = 1) => `${number(ticks / TPS, digits)}\u00a0s`;
const clock = (ticks, tenths = true) => {
	const total = Math.max(0, ticks) / TPS;
	const minutes = Math.floor(total / 60);
	const rest = tenths ? Math.floor((total % 60) * 10) / 10 : Math.floor(total % 60);
	return `${minutes}:${number(rest, tenths ? 1 : 0).padStart(tenths ? 4 : 2, '0')}`;
};
const clamp = (value, low, high) => Math.min(high, Math.max(low, value));

/** Index of the last entry of a sorted list whose key is at most `at`, or -1. */
function lastAt(length, key, at) {
	let low = 0;
	let high = length;
	while (low < high) {
		const middle = (low + high) >> 1;
		if (key(middle) <= at) low = middle + 1;
		else high = middle;
	}
	return low - 1;
}

const unpack = (text, Type) => {
	const raw = atob(text);
	const bytes = new Uint8Array(raw.length);
	for (let index = 0; index < raw.length; index++) bytes[index] = raw.charCodeAt(index);
	return new Type(bytes.buffer);
};

// ── One run ────────────────────────────────────────────────────────

class Run {
	constructor(data) {
		Object.assign(this, data);
		this.main = data.events.filter((event) => event[4]);
		if (!data.cam) return;
		const cam = data.cam;
		this.camTicks = unpack(cam.ticks, Int32Array);
		this.eyes = unpack(cam.eyes, Int32Array);
		this.flags = unpack(cam.flags, Uint8Array);
		this.keys = unpack(cam.keys, Uint8Array);
		this.at = unpack(cam.at, Int32Array);
		this.yaw = unpack(cam.yaw, Int32Array);
		this.pitch = unpack(cam.pitch, Int16Array);
		this.turning = this.turnSpeeds();
	}

	get hasPlayer() {
		return Boolean(this.cam && this.terrain);
	}

	category(tick) {
		const list = this.categories;
		const index = lastAt(list.length / 3, (i) => list[i * 3], tick);
		return index < 0 ? 0 : list[index * 3 + 2];
	}

	/** Yaw and pitch in degrees at a time between two frames. */
	look(tick) {
		const time = tick * 1000;
		const index = clamp(lastAt(this.at.length, (i) => this.at[i], time), 0, this.at.length - 1);
		const next = Math.min(index + 1, this.at.length - 1);
		const span = this.at[next] - this.at[index];
		const share = span > 0 ? clamp((time - this.at[index]) / span, 0, 1) : 0;
		return [
			(this.yaw[index] + (this.yaw[next] - this.yaw[index]) * share) / 100,
			(this.pitch[index] + (this.pitch[next] - this.pitch[index]) * share) / 100,
		];
	}

	camIndex(tick) {
		return clamp(lastAt(this.camTicks.length, (i) => this.camTicks[i], tick), 0, this.camTicks.length - 1);
	}

	/** The eye; a warp jumps, everything else moves smoothly from tick to tick. */
	eye(tick) {
		const index = this.camIndex(tick);
		const next = Math.min(index + 1, this.camTicks.length - 1);
		const span = this.camTicks[next] - this.camTicks[index];
		const share = span > 0 && !this.jumps(index) ? clamp((tick - this.camTicks[index]) / span, 0, 1) : 0;
		return [0, 1, 2].map((axis) => {
			const from = this.eyes[index * 3 + axis];
			return (from + (this.eyes[next * 3 + axis] - from) * share) / 1000;
		});
	}

	/** Between these two ticks the player was teleported. */
	jumps(index) {
		if (index + 1 >= this.camTicks.length) return false;
		const at = index * 3;
		return Math.hypot(this.eyes[at + 3] - this.eyes[at], this.eyes[at + 4] - this.eyes[at + 1], this.eyes[at + 5] - this.eyes[at + 2]) > 2500;
	}

	/** Degrees a second, one value per tick. */
	turnSpeeds() {
		const speeds = new Float32Array(this.ticks + 1);
		for (let index = 1; index < this.at.length; index++) {
			const middle = Math.cos(((this.pitch[index] + this.pitch[index - 1]) / 200) * (Math.PI / 180));
			const turned = Math.hypot(((this.yaw[index] - this.yaw[index - 1]) / 100) * middle, (this.pitch[index] - this.pitch[index - 1]) / 100);
			speeds[clamp(Math.ceil(this.at[index] / 1000), 0, this.ticks)] += turned * TPS;
		}
		return speeds;
	}

	/** The dig that runs at this time, or null: [start, end, x, y, z, expected ticks, outcome, ore]. */
	dig(tick) {
		const index = lastAt(this.digs.length, (i) => this.digs[i][0], tick);
		return index >= 0 && tick < this.digs[index][1] ? this.digs[index] : null;
	}

	/** The block the bot is after: [tick, x, y, z, aim x, aim y, aim z, ore], or null once it is gone. */
	target(tick) {
		const index = lastAt(this.targets.length, (i) => this.targets[i][0], tick);
		if (index < 0) return null;
		const target = this.targets[index];
		const last = lastAt(this.digs.length, (i) => this.digs[i][1], tick);
		if (last >= 0) {
			const dig = this.digs[last];
			if (dig[1] >= target[0] && dig[6] !== 'aborted' && dig[2] === target[1] && dig[3] === target[2] && dig[4] === target[3]) return null;
		}
		return ['walk', 'warp', 'wait'].includes(CATEGORY[this.category(tick)].name) ? null : target;
	}
}

const runs = DATA.runs.map((run) => new Run(run));

// ── Blocks ─────────────────────────────────────────────────────────

const AIR = 1;
const [SOLID, GLASS, GLOW, LIQUID] = [0, 1, 2, 3];
// Outward normal, the two in-plane axes and the light of each side.
const FACES = [
	{ n: [1, 0, 0], u: 2, v: 1, light: 0.74 }, { n: [-1, 0, 0], u: 2, v: 1, light: 0.74 },
	{ n: [0, 1, 0], u: 0, v: 2, light: 1 }, { n: [0, -1, 0], u: 0, v: 2, light: 0.52 },
	{ n: [0, 0, 1], u: 0, v: 1, light: 0.87 }, { n: [0, 0, -1], u: 0, v: 1, light: 0.87 },
].map((face) => {
	const axis = face.n.findIndex((value) => value !== 0);
	// Counter-clockwise corner order seen from outside.
	const flip = (axis === 0 ? -1 : axis === 1 ? -1 : 1) * face.n[axis] < 0;
	return { ...face, axis, corners: flip ? [[0, 0], [0, 1], [1, 1], [1, 0]] : [[0, 0], [1, 0], [1, 1], [0, 1]] };
});
const CORNER_LIGHT = [0.58, 0.74, 0.88, 1];

class World {
	constructor(terrain) {
		this.palette = terrain.palette.map((entry) => entry && {
			label: entry[0], color: [1, 3, 5].map((at) => parseInt(`#${entry[1]}`.slice(at, at + 2), 16)),
			kind: entry[2], pattern: entry[3], boxes: entry[4] ?? [[0, 0, 0, 16, 16, 16]], full: !entry[4],
		});
		// Hides what is behind it: the unseen rock (0) and full opaque cubes.
		this.opaque = this.palette.map((entry, index) => index === 0 || Boolean(entry && entry.full && (entry.kind === SOLID || entry.kind === GLOW)));
		const at = terrain.sections;
		const low = [Infinity, Infinity, Infinity];
		const high = [-Infinity, -Infinity, -Infinity];
		for (let index = 0; index < at.length; index++) {
			low[index % 3] = Math.min(low[index % 3], at[index] - 1);
			high[index % 3] = Math.max(high[index % 3], at[index] + 1);
		}
		this.low = low.map((value) => value * 16);
		this.size = high.map((value, axis) => (value - low[axis] + 1) * 16);
		this.cells = new Uint16Array(this.size[0] * this.size[1] * this.size[2]);
		this.sections = [];
		const data = unpack(terrain.cells, Uint8Array);
		let position = 0;
		const next = () => {
			let value = 0;
			for (let shift = 0; ; shift += 7) {
				const byte = data[position++];
				value |= (byte & 0x7f) << shift;
				if (byte < 0x80) return value;
			}
		};
		for (let index = 0; index < at.length; index += 3) {
			const origin = [at[index] * 16, at[index + 1] * 16, at[index + 2] * 16];
			this.sections.push(origin);
			for (let cell = 0; cell < 4096;) {
				const until = cell + next();
				const state = next();
				if (state === 0) cell = until;
				for (; cell < until; cell++) this.cells[this.index(origin[0] + (cell & 15), origin[1] + (cell >> 8), origin[2] + ((cell >> 4) & 15))] = state;
			}
		}
		this.changes = terrain.changes;
		this.applied = 0;
	}

	index(x, y, z) {
		return ((y - this.low[1]) * this.size[2] + (z - this.low[2])) * this.size[0] + (x - this.low[0]);
	}

	get(x, y, z) {
		const [lx, ly, lz] = this.low;
		if (x < lx || y < ly || z < lz || x >= lx + this.size[0] || y >= ly + this.size[1] || z >= lz + this.size[2]) return 0;
		return this.cells[this.index(x, y, z)];
	}

	/** Brings the blocks to a time, forwards or backwards; returns the keys of the sections that changed. */
	moveTo(tick) {
		const list = this.changes;
		const dirty = new Set();
		const put = (at, state) => {
			const [x, y, z] = [list[at + 1], list[at + 2], list[at + 3]];
			this.cells[this.index(x, y, z)] = state;
			for (const [dx, dy, dz] of [[0, 0, 0], [1, 0, 0], [-1, 0, 0], [0, 1, 0], [0, -1, 0], [0, 0, 1], [0, 0, -1]]) {
				dirty.add(`${(x + dx) >> 4},${(y + dy) >> 4},${(z + dz) >> 4}`);
			}
		};
		while (this.applied * 6 < list.length && list[this.applied * 6] <= tick) put(this.applied * 6, list[this.applied++ * 6 + 5]);
		while (this.applied > 0 && list[(this.applied - 1) * 6] > tick) put(--this.applied * 6, list[this.applied * 6 + 4]);
		return dirty;
	}

	/** First block a ray meets: {x, y, z, distance, entry} or null. */
	ray(eye, direction, reach) {
		const cell = eye.map(Math.floor);
		const step = direction.map(Math.sign);
		const delta = direction.map((value) => (value === 0 ? Infinity : Math.abs(1 / value)));
		const next = direction.map((value, axis) => (value === 0 ? Infinity : (value > 0 ? cell[axis] + 1 - eye[axis] : eye[axis] - cell[axis]) * delta[axis]));
		for (let distance = 0; distance <= reach;) {
			const state = this.get(...cell);
			const entry = this.palette[state];
			if (state === 0) return { cell, distance, entry: null };
			if (entry) {
				let best = Infinity;
				for (const box of entry.boxes) {
					let near = 0;
					let far = reach;
					for (let axis = 0; axis < 3; axis++) {
						const low = (cell[axis] + box[axis] / 16 - eye[axis]) / direction[axis];
						const high = (cell[axis] + box[axis + 3] / 16 - eye[axis]) / direction[axis];
						near = Math.max(near, Math.min(low, high));
						far = Math.min(far, Math.max(low, high));
					}
					if (near <= far) best = Math.min(best, near);
				}
				if (best < Infinity) return { cell, distance: best, entry };
			}
			const axis = next[0] < next[1] ? (next[0] < next[2] ? 0 : 2) : next[1] < next[2] ? 1 : 2;
			distance = next[axis];
			cell[axis] += step[axis];
			next[axis] += delta[axis];
		}
		return null;
	}

	/** Vertex data of one 16-block section: the opaque part and the see-through part. */
	mesh([ox, oy, oz]) {
		const parts = [{ position: [], color: [], info: [], index: [] }, { position: [], color: [], info: [], index: [] }];
		const at = [0, 0, 0];
		for (at[1] = oy; at[1] < oy + 16; at[1]++) {
			for (at[2] = oz; at[2] < oz + 16; at[2]++) {
				for (at[0] = ox; at[0] < ox + 16; at[0]++) {
					const state = this.get(...at);
					if (state <= AIR) continue;
					const entry = this.palette[state];
					const part = parts[entry.kind === GLASS || entry.kind === LIQUID ? 1 : 0];
					for (const box of entry.boxes) {
						for (let side = 0; side < 6; side++) this.face(part, at, state, entry, box, FACES[side], side);
					}
				}
			}
		}
		return parts;
	}

	face(part, at, state, entry, box, face, side) {
		const { axis, n, u, v } = face;
		const outer = n[axis] > 0 ? box[axis + 3] === 16 : box[axis] === 0;
		if (outer) {
			const beyond = this.get(at[0] + n[0], at[1] + n[1], at[2] + n[2]);
			if (this.opaque[beyond]) return;
			// No walls inside a body of glass, water or packed snow layers.
			if (beyond === state && (entry.kind === GLASS || entry.kind === LIQUID || (axis !== 1 && entry.boxes.length === 1 && entry.boxes[0][3] === 16))) return;
		}
		const base = part.position.length / 3;
		const lights = [];
		for (const corner of face.corners) {
			const point = [0, 0, 0];
			point[axis] = n[axis] > 0 ? box[axis + 3] : box[axis];
			point[u] = corner[0] ? box[u + 3] : box[u];
			point[v] = corner[1] ? box[v + 3] : box[v];
			let light = face.light;
			if (entry.kind === GLOW) light = 1;
			else if (outer && entry.full) light *= CORNER_LIGHT[this.openness(at, face, corner)];
			lights.push(light);
			part.position.push(at[0] + point[0] / 16, at[1] + point[1] / 16, at[2] + point[2] / 16);
			part.color.push(...entry.color, Math.round(light * 255));
			part.info.push(side, entry.pattern + (entry.kind === GLOW ? 8 : 0));
		}
		// The diagonal runs between the brighter corners, or the shading would crease.
		const order = lights[0] + lights[2] >= lights[1] + lights[3] ? [0, 1, 2, 0, 2, 3] : [1, 2, 3, 1, 3, 0];
		for (const corner of order) part.index.push(base + corner);
	}

	/** 0 (tight corner) to 3 (open): how much of the space around a face corner is free. */
	openness(at, face, corner) {
		const cell = [at[0] + face.n[0], at[1] + face.n[1], at[2] + face.n[2]];
		const probe = (du, dv) => {
			const next = [...cell];
			next[face.u] += du;
			next[face.v] += dv;
			return this.opaque[this.get(...next)] ? 1 : 0;
		};
		const du = corner[0] ? 1 : -1;
		const dv = corner[1] ? 1 : -1;
		const [a, b] = [probe(du, 0), probe(0, dv)];
		return a && b ? 0 : 3 - a - b - probe(du, dv);
	}
}

// ── 3D view ────────────────────────────────────────────────────────

const VERTEX = `
attribute vec4 color; attribute vec2 info;
varying vec3 vAt; varying vec4 vColor; varying vec2 vInfo;
void main() { vAt = position; vColor = color; vInfo = info; gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0); }`;
// Flat block colours with a pixel grain of 16 a side and a thin joint between blocks, so single blocks stay countable.
const FRAGMENT = `
precision highp float;
varying vec3 vAt; varying vec4 vColor; varying vec2 vInfo;
uniform vec3 focus; uniform vec3 fog; uniform vec2 reach; uniform float opacity;
float hash(vec3 p) { p = fract(p * vec3(.1031, .11369, .13787)); p += dot(p, p.yzx + 19.19); return fract((p.x + p.y) * p.z); }
void main() {
	int side = int(vInfo.x + .5);
	float glow = step(7.5, vInfo.y);
	int pattern = int(mod(vInfo.y + .5, 8.0));
	vec2 t = side < 2 ? vAt.zy : side < 4 ? vAt.xz : vAt.xy;
	float plane = side < 2 ? vAt.x : side < 4 ? vAt.y : vAt.z;
	float inside = mod(float(side), 2.0) < .5 ? -.02 : .02;
	float wide = max(fwidth(t.x), fwidth(t.y));
	float near = clamp(1.6 - wide * 16.0, 0.0, 1.0);
	vec3 px = vec3(floor(t * 16.0 + .001), floor((plane + inside) * 16.0));
	float grain = hash(px + 3.0) - .5;
	float shade = 1.0;
	vec2 f = fract(t);
	if (pattern == 0) shade += near * (grain * .16 + (hash(floor(px / 3.0) + 9.0) - .5) * .14);
	else if (pattern == 1) shade += near * grain * .05 + clamp(1.4 - wide * 5.0, 0.0, 1.0) * (.06 * step(.62, fract((t.x + t.y) * 1.5 + hash(floor(px / 16.0)))) - .02);
	else if (pattern == 2) shade += near * grain * .035;
	else if (pattern == 3) { shade += near * grain * .10 + (hash(vec3(floor(t * vec2(2.0, 4.0) + vec2(floor(mod(t.y * 4.0, 2.0)) * .5, 0.0)), px.z)) - .5) * .20; }
	else if (pattern == 4) shade += near * grain * .10 - .16 * step(fract(t.y * 4.0), .1) * clamp(1.4 - wide * 8.0, 0.0, 1.0);
	vec2 rim = min(f, 1.0 - f);
	float line = 1.0 - smoothstep(0.0, wide * 1.2 + .018, min(rim.x, rim.y));
	shade -= line * (pattern == 5 ? -.35 : .20) * clamp(1.25 - wide * 6.0, .25, 1.0);
	vec3 paint = vColor.rgb * mix(vColor.a * shade, 1.05, glow);
	float away = distance(vAt, focus);
	paint *= mix(1.02, .80, clamp(away / 22.0, 0.0, 1.0));
	gl_FragColor = vec4(mix(paint, fog, smoothstep(reach.x, reach.y, away)), opacity);
}`;
// The dig's progress: more and more pixels of the block go dark, like the game's cracks.
const CRACKS = `
precision highp float;
varying vec3 vAt; uniform vec3 origin; uniform float progress;
float hash(vec3 p) { p = fract(p * vec3(.1031, .11369, .13787)); p += dot(p, p.yzx + 19.19); return fract((p.x + p.y) * p.z); }
void main() {
	vec3 cell = clamp(floor((vAt - origin) * 16.0), 0.0, 15.0);
	float order = hash(cell + 5.0) * .75 + hash(floor(cell / 3.0) + 2.0) * .35;
	if (order > progress * .62) discard;
	gl_FragColor = vec4(.04, .05, .07, .62);
}`;

class Scene {
	constructor(THREE, canvas) {
		this.THREE = THREE;
		this.renderer = new THREE.WebGLRenderer({ canvas, antialias: true });
		this.scene = new THREE.Scene();
		this.fog = new THREE.Color(0x10161c);
		this.scene.background = this.fog;
		// Vanilla's 70 degrees field of view, top to bottom.
		this.camera = new THREE.PerspectiveCamera(70, 1, 0.05, 200);
		this.camera.rotation.order = 'YXZ';
		this.first = true;
		this.orbit = { yaw: 0, pitch: 34, distance: 7 };
		this.focus = null;
		const material = (opacity) => new THREE.ShaderMaterial({
			vertexShader: VERTEX, fragmentShader: FRAGMENT, transparent: opacity < 1,
			uniforms: { focus: { value: new THREE.Vector3() }, fog: { value: new THREE.Vector3(16 / 255, 22 / 255, 28 / 255) }, reach: { value: new THREE.Vector2(15, 30) }, opacity: { value: opacity } },
		});
		this.materials = [material(1), material(0.72)];
		this.blocks = new THREE.Group();
		this.scene.add(this.blocks);
		this.addMarks();
	}

	addMarks() {
		const THREE = this.THREE;
		const frame = (color) => {
			const group = new THREE.Group();
			const paint = new THREE.MeshBasicMaterial({ color });
			for (let axis = 0; axis < 3; axis++) {
				for (const a of [0, 1]) {
					for (const b of [0, 1]) {
						const bar = new THREE.Mesh(new THREE.BoxGeometry(1, 1, 1), paint);
						bar.userData.axis = axis;
						const at = [0.5, 0.5, 0.5];
						at[(axis + 1) % 3] = a;
						at[(axis + 2) % 3] = b;
						bar.position.set(...at);
						group.add(bar);
					}
				}
			}
			return group;
		};
		this.outline = frame(0xffd24a);
		this.aim = new THREE.Mesh(new THREE.BoxGeometry(1, 1, 1), new THREE.MeshBasicMaterial({ color: 0xff5a36 }));
		this.cracks = new THREE.Mesh(new THREE.BoxGeometry(1.004, 1.004, 1.004), new THREE.ShaderMaterial({
			vertexShader: 'varying vec3 vAt; void main() { vec4 at = modelMatrix * vec4(position * .998, 1.0); vAt = at.xyz; gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0); }',
			fragmentShader: CRACKS, transparent: true, depthWrite: false,
			uniforms: { origin: { value: new THREE.Vector3() }, progress: { value: 0 } },
		}));
		this.player = this.figure();
		this.beam = new THREE.Mesh(new THREE.CylinderGeometry(0.02, 0.02, 1, 8).rotateX(Math.PI / 2).translate(0, 0, 0.5), new THREE.MeshBasicMaterial({ color: 0xffd24a }));
		this.beamEnd = new THREE.Mesh(new THREE.SphereGeometry(0.06, 12, 8), new THREE.MeshBasicMaterial({ color: 0xffd24a }));
		this.path = new THREE.Group();
		this.scene.add(this.outline, this.aim, this.cracks, this.player, this.beam, this.beamEnd, this.path);
	}

	/** A plain blocky miner, 1.8 blocks tall, eyes at 1.62; the head turns with the look. */
	figure() {
		const THREE = this.THREE;
		const box = (w, h, d, y, color, z = 0) => {
			const geometry = new THREE.BoxGeometry(w, h, d).translate(0, y, z);
			const tint = new THREE.Color(color);
			const normals = geometry.getAttribute('normal');
			const colors = [];
			for (let index = 0; index < normals.count; index++) {
				const light = normals.getY(index) > 0.5 ? 1 : normals.getY(index) < -0.5 ? 0.5 : Math.abs(normals.getX(index)) > 0.5 ? 0.72 : 0.86;
				colors.push(tint.r * light, tint.g * light, tint.b * light);
			}
			geometry.setAttribute('color', new THREE.Float32BufferAttribute(colors, 3));
			return new THREE.Mesh(geometry, new THREE.MeshBasicMaterial({ vertexColors: true }));
		};
		const group = new THREE.Group();
		this.head = new THREE.Group();
		// Looks along +z, yaw 0.
		this.head.add(box(0.46, 0.46, 0.46, 0.05, 0xe2b48c), box(0.5, 0.2, 0.5, 0.23, 0xf0b429), box(0.12, 0.09, 0.05, 0.24, 0xfff6d8, 0.26), box(0.3, 0.06, 0.02, 0.02, 0x23303c, 0.235));
		this.body = new THREE.Group();
		this.body.add(box(0.5, 0.68, 0.26, 1.06, 0x2d6fb0), box(0.48, 0.72, 0.24, 0.36, 0x33414e), box(0.14, 0.62, 0.2, 1.08, 0xe2b48c, 0.02).translateX(0.33), box(0.14, 0.62, 0.2, 1.08, 0xe2b48c, 0.02).translateX(-0.33));
		group.add(this.body, this.head);
		return group;
	}

	/** Shows another run. */
	load(run) {
		const THREE = this.THREE;
		this.run = run;
		this.world = new World(run.terrain);
		this.world.moveTo(0);
		this.blocks.clear();
		this.meshes = new Map();
		for (const origin of this.world.sections) this.build(origin);
		this.path.clear();
		this.pathParts = [];
		// The way as a ribbon just above the feet; warps as a thin arc between start and landing.
		const position = [];
		const ticks = [];
		const points = [];
		for (let index = 0; index < run.camTicks.length; index++) {
			const height = run.flags[index] & 2 ? 1.27 : 1.62;
			points.push([run.eyes[index * 3] / 1000, run.eyes[index * 3 + 1] / 1000 - height + 0.04, run.eyes[index * 3 + 2] / 1000]);
		}
		let last = 0;
		for (let index = 1; index < points.length; index++) {
			if (run.jumps(index - 1)) {
				this.addWarpArc(points[index - 1], points[index], run.camTicks[index]);
				last = index;
				continue;
			}
			const [a, b] = [points[last], points[index]];
			const length = Math.hypot(b[0] - a[0], b[2] - a[2]);
			if (length < 0.12) continue;
			const side = [(-(b[2] - a[2]) / length) * 0.05, ((b[0] - a[0]) / length) * 0.05];
			const corners = [[a, 1], [b, 1], [b, -1], [a, 1], [b, -1], [a, -1]];
			for (const [point, sign] of corners) position.push(point[0] + side[0] * sign, point[1], point[2] + side[1] * sign);
			ticks.push(run.camTicks[index]);
			last = index;
		}
		const geometry = new THREE.BufferGeometry();
		geometry.setAttribute('position', new THREE.Float32BufferAttribute(position, 3));
		const ribbon = (color, opacity) => new THREE.Mesh(geometry.clone(), new THREE.MeshBasicMaterial({ color, side: THREE.DoubleSide, transparent: true, opacity }));
		this.walked = ribbon(0x35d07f, 0.95);
		this.ahead = ribbon(0xffffff, 0.22);
		this.pathTicks = ticks;
		this.path.add(this.walked, this.ahead);
		this.focus = null;
	}

	addWarpArc(from, to, tick) {
		const THREE = this.THREE;
		const middle = new THREE.Vector3((from[0] + to[0]) / 2, Math.max(from[1], to[1]) + 1.2, (from[2] + to[2]) / 2);
		const curve = new THREE.QuadraticBezierCurve3(new THREE.Vector3(...from), middle, new THREE.Vector3(...to));
		const arc = new THREE.Mesh(new THREE.TubeGeometry(curve, 24, 0.05, 6), new THREE.MeshBasicMaterial({ color: 0x8b63ff, transparent: true }));
		this.path.add(arc);
		this.pathParts.push([tick, arc]);
	}

	build(origin) {
		const THREE = this.THREE;
		const key = origin.map((value) => value >> 4).join(',');
		for (const mesh of this.meshes.get(key) ?? []) {
			this.blocks.remove(mesh);
			mesh.geometry.dispose();
		}
		const made = [];
		this.world.mesh(origin).forEach((part, kind) => {
			if (!part.index.length) return;
			const geometry = new THREE.BufferGeometry();
			geometry.setAttribute('position', new THREE.Float32BufferAttribute(part.position, 3));
			geometry.setAttribute('color', new THREE.Uint8BufferAttribute(part.color, 4, true));
			geometry.setAttribute('info', new THREE.Uint8BufferAttribute(part.info, 2));
			geometry.setIndex(part.index);
			const mesh = new THREE.Mesh(geometry, this.materials[kind]);
			mesh.renderOrder = kind;
			this.blocks.add(mesh);
			made.push(mesh);
		});
		this.meshes.set(key, made);
	}

	resize() {
		const { clientWidth, clientHeight } = this.renderer.domElement;
		const ratio = Math.min(window.devicePixelRatio || 1, 2);
		if (this.width === clientWidth && this.height === clientHeight && this.ratio === ratio) return;
		[this.width, this.height, this.ratio] = [clientWidth, clientHeight, ratio];
		this.renderer.setPixelRatio(ratio);
		this.renderer.setSize(clientWidth, clientHeight, false);
		this.camera.aspect = clientWidth / Math.max(1, clientHeight);
		this.camera.updateProjectionMatrix();
	}

	/** Draws the run at a time; returns what the crosshair points at. */
	draw(tick) {
		const run = this.run;
		for (const key of this.world.moveTo(tick)) {
			if (this.meshes.has(key)) this.build(key.split(',').map((value) => value * 16));
		}
		const eye = run.eye(tick);
		const [yaw, pitch] = run.look(tick);
		const [y, p] = [(yaw * Math.PI) / 180, (pitch * Math.PI) / 180];
		const direction = [-Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p)];
		const hit = this.world.ray(eye, direction, 60);
		const target = run.target(tick);
		const dig = run.dig(tick);
		const sneaking = Boolean(run.flags[run.camIndex(tick)] & 2);

		this.outline.visible = this.aim.visible = Boolean(target);
		if (target) {
			this.outline.position.set(target[1], target[2], target[3]);
			this.aim.position.set(target[4], target[5], target[6]);
			// Lines and dot keep their size on the screen, however close the block is.
			const away = this.first ? Math.hypot(eye[0] - target[4], eye[1] - target[5], eye[2] - target[6]) : this.orbit.distance;
			const thin = clamp(away * 0.007, 0.004, 0.06);
			for (const bar of this.outline.children) bar.scale.set(...[0, 1, 2].map((axis) => (axis === bar.userData.axis ? 1 + thin : thin)));
			this.aim.scale.setScalar(clamp(away * 0.014, 0.008, 0.1));
		}
		this.cracks.visible = Boolean(dig);
		if (dig) {
			this.cracks.position.set(dig[2] + 0.5, dig[3] + 0.5, dig[4] + 0.5);
			this.cracks.material.uniforms.origin.value.set(dig[2], dig[3], dig[4]);
			this.cracks.material.uniforms.progress.value = clamp((tick - dig[0]) / (dig[6] === 'broken' ? dig[1] - dig[0] : dig[5] || 80), 0, 1);
		}
		const onTarget = Boolean(hit && target && hit.distance <= 6 && hit.cell[0] === target[1] && hit.cell[1] === target[2] && hit.cell[2] === target[3]);

		this.player.visible = this.beam.visible = this.beamEnd.visible = this.path.visible = !this.first;
		if (this.first) {
			this.camera.position.set(...eye);
			this.camera.rotation.set(-p, Math.PI - y, 0);
		} else {
			this.chase(eye, y, p, direction, hit, onTarget, sneaking, tick);
		}
		for (const material of this.materials) material.uniforms.focus.value.set(...eye);
		this.resize();
		this.renderer.render(this.scene, this.camera);
		return { hit, target, dig, onTarget, eye, yaw, pitch };
	}

	chase(eye, y, p, direction, hit, onTarget, sneaking, tick) {
		const drop = sneaking ? 1.27 : 1.62;
		this.player.position.set(eye[0], eye[1] - drop, eye[2]);
		this.body.rotation.y = -y;
		this.body.scale.y = sneaking ? 0.82 : 1;
		this.head.position.y = drop;
		this.head.rotation.set(p, -y, 0, 'YXZ');
		const length = Math.min(hit ? hit.distance : 30, 30);
		const color = onTarget ? 0xffd24a : 0xffffff;
		this.beam.material.color.set(color);
		this.beamEnd.material.color.set(color);
		this.beam.position.set(...eye);
		this.beam.scale.set(1, 1, length);
		this.beam.lookAt(eye[0] + direction[0], eye[1] + direction[1], eye[2] + direction[2]);
		this.beamEnd.position.set(eye[0] + direction[0] * length, eye[1] + direction[1] * length, eye[2] + direction[2] * length);
		const walked = lastAt(this.pathTicks.length, (i) => this.pathTicks[i], tick) + 1;
		this.walked.geometry.setDrawRange(0, walked * 6);
		this.ahead.geometry.setDrawRange(walked * 6, Infinity);
		for (const [at, arc] of this.pathParts) arc.material.opacity = at <= tick ? 0.9 : 0.25;

		const aim = [eye[0], eye[1] - 0.4, eye[2]];
		// Steps move the camera softly, a warp takes it along at once.
		if (!this.focus || Math.hypot(...aim.map((value, axis) => value - this.focus[axis])) > 5) this.focus = aim;
		else this.focus = this.focus.map((value, axis) => value + (aim[axis] - value) * 0.25);
		const [oy, op] = [(this.orbit.yaw * Math.PI) / 180, (this.orbit.pitch * Math.PI) / 180];
		const far = this.orbit.distance;
		this.camera.position.set(this.focus[0] + Math.sin(oy) * Math.cos(op) * far, this.focus[1] + Math.sin(op) * far, this.focus[2] - Math.cos(oy) * Math.cos(op) * far);
		this.camera.lookAt(...this.focus);
	}

	/** Puts the orbit camera behind the player's back, or where the most open air lies in between. */
	behind(tick) {
		const eye = this.run.eye(tick);
		const look = this.run.look(tick)[0];
		let widest = -1;
		for (const pitch of [34, 15, 55, 75]) {
			for (const offset of [50, -50, 25, -25, 80, -80, 110, -110, 140, -140]) {
				const [oy, op] = [((look + offset) * Math.PI) / 180, (pitch * Math.PI) / 180];
				const hit = this.world.ray(eye, [Math.sin(oy) * Math.cos(op), Math.sin(op), -Math.cos(oy) * Math.cos(op)], this.orbit.distance);
				const free = hit ? hit.distance : this.orbit.distance;
				if (free <= widest + 0.5) continue;
				widest = free;
				[this.orbit.yaw, this.orbit.pitch] = [look + offset, pitch];
			}
		}
	}
}

// ── Player ─────────────────────────────────────────────────────────

const state = { run: runs[runs.length - 1], tick: 0, playing: false, speed: 1, jump: null, dirty: true };
let scene = null;
const theme = {};
function readTheme() {
	const style = getComputedStyle(document.documentElement);
	for (const name of ['page', 'panel', 'ink', 'soft', 'line', 'accent', ...CATEGORY.map((entry) => entry.name)]) theme[name] = style.getPropertyValue(`--${name}`).trim();
	theme.numbers = style.getPropertyValue('--numbers').trim();
	state.dirty = true;
}

function seek(tick, play = null) {
	state.tick = clamp(tick, 0, state.run.ticks);
	if (play !== null) setPlaying(play);
	state.dirty = true;
}

function setPlaying(playing) {
	if (playing && state.tick >= state.run.ticks) state.tick = 0;
	state.playing = playing;
	state.dirty = true;
	$('play').classList.toggle('playing', playing);
	$('play').setAttribute('aria-label', playing ? 'Pause' : 'Abspielen');
}

/** From a list: a moment before the event, playing, with the player in view. */
function jumpTo(tick, runIndex = null) {
	if (runIndex !== null && runs[runIndex] !== state.run) selectRun(runIndex);
	state.jump = null;
	seek(tick - LEAD, state.run.hasPlayer);
	$('player').scrollIntoView({ block: 'start', behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth' });
}

function step(way) {
	const events = state.run.main;
	let index;
	if (state.jump !== null && Math.abs(state.tick - Math.max(0, events[state.jump][0] - LEAD)) < 1) index = state.jump + way;
	else if (way > 0) index = events.findIndex((event) => event[0] > state.tick + LEAD);
	else index = events.findLastIndex((event) => event[0] < state.tick);
	if (index < 0 || index >= events.length) return;
	state.jump = index;
	seek(events[index][0] - LEAD);
}

const DOING = { aim: 'dreht zum nächsten Block', ability: 'wirft Pickobulus', walk: 'läuft', warp: 'warpt', wait: 'wartet' };

function drawPlayer() {
	const { run, tick } = state;
	const category = CATEGORY[run.category(Math.min(tick, run.ticks - 1))].name;
	const dig = run.dig(tick);
	let text = DOING[category] ?? 'gräbt';
	if (dig) text = `gräbt ${dig[7]}, ${seconds(tick - dig[0])} von ${seconds(dig[6] === 'broken' ? dig[1] - dig[0] : dig[5])}${dig[6] === 'given_up' ? ', bricht nie' : ''}`;
	$('doing').lastElementChild.textContent = text;
	$('doing').firstElementChild.style.setProperty('--swatch', `var(--${category})`);
	$('clock').textContent = clock(tick);
	const track = $('overview');
	track.setAttribute('aria-valuenow', Math.round(tick / TPS));
	track.setAttribute('aria-valuetext', `${clock(tick)}, ${text}`);

	const event = run.events.findLast(([at]) => at <= tick + 2 && at >= tick - 50) ?? (state.jump !== null ? run.main.find(([at]) => at > tick && at <= tick + LEAD + 1) : undefined);
	$('caption').hidden = !event;
	if (event) {
		$('caption').textContent = `${event[2]}: ${event[3]}`;
		$('caption').style.setProperty('--swatch', `var(--${EVENT_COLORS[event[1]]})`);
	}
	if (scene) {
		const seen = scene.draw(tick);
		$('crosshair').classList.toggle('on', seen.onTarget);
		$('aimed').textContent = seen.hit && seen.hit.entry && seen.hit.distance < 20
			? `${seen.hit.entry.label}, ${number(seen.hit.distance, 1)} Blöcke` : 'nichts im Fadenkreuz';
		const index = run.camIndex(tick);
		const pressed = run.keys[index] | (run.flags[index] & 2 ? 64 : 0);
		for (const key of $('keys').children) key.classList.toggle('on', Boolean(pressed & Number(key.dataset.key)));
		state.seen = seen;
	}
	drawOverview();
	drawDetail();
}

let before = 0;
function loop(now) {
	const passed = Math.min(0.25, (now - before) / 1000);
	before = now;
	if (state.playing) {
		state.tick = Math.min(state.run.ticks, state.tick + passed * TPS * state.speed);
		if (state.tick >= state.run.ticks) setPlaying(false);
		state.dirty = true;
	}
	if (state.dirty) {
		state.dirty = false;
		drawPlayer();
	}
	requestAnimationFrame(loop);
}

// ── Timelines ──────────────────────────────────────────────────────

function begin(canvas) {
	const ratio = window.devicePixelRatio || 1;
	const [width, height] = [canvas.clientWidth, canvas.clientHeight];
	if (canvas.width !== Math.round(width * ratio) || canvas.height !== Math.round(height * ratio)) {
		canvas.width = Math.round(width * ratio);
		canvas.height = Math.round(height * ratio);
	}
	const pen = canvas.getContext('2d');
	pen.setTransform(ratio, 0, 0, ratio, 0, 0);
	pen.clearRect(0, 0, width, height);
	pen.font = `12px ${theme.numbers}`;
	pen.textBaseline = 'middle';
	return { pen, width, height };
}

/** The sign of an event: warps point up, throws are diamonds, stops are squares, camera things are dots. */
function sign(pen, type, x, y, size) {
	pen.fillStyle = theme[EVENT_COLORS[type]];
	pen.beginPath();
	if (type === 'warp' || type === 'warpfail') {
		pen.moveTo(x, y - size);
		pen.lineTo(x + size, y + size * 0.8);
		pen.lineTo(x - size, y + size * 0.8);
	} else if (type === 'ability') {
		pen.moveTo(x, y - size);
		pen.lineTo(x + size, y);
		pen.lineTo(x, y + size);
		pen.lineTo(x - size, y);
	} else if (type === 'stop' || type === 'end' || type === 'giveup') {
		pen.rect(x - size * 0.8, y - size * 0.8, size * 1.6, size * 1.6);
	} else {
		pen.arc(x, y, size * 0.75, 0, Math.PI * 2);
	}
	pen.closePath();
	pen.lineWidth = 2;
	pen.strokeStyle = theme.page;
	pen.stroke();
	pen.fill();
}

const STRIP = { top: 22, height: 26 };

function drawOverview() {
	const { pen, width } = begin($('overview'));
	const { run, tick } = state;
	const scale = width / run.ticks;
	// Narrow columns, each split by what its seconds went to: single digs of a fast drill are thinner than a pixel.
	const list = run.categories;
	const columns = Math.min(Math.floor(width / 3), run.ticks);
	const step = run.ticks / columns;
	for (let column = 0, index = 0; column < columns; column++) {
		const [from, until] = [column * step, (column + 1) * step];
		const parts = CATEGORY.map(() => 0);
		while (list[index + 1] <= from) index += 3;
		for (let at = index; at < list.length && list[at] < until; at += 3) parts[list[at + 2]] += Math.min(until, list[at + 1]) - Math.max(from, list[at]);
		let y = STRIP.top + STRIP.height;
		parts.forEach((ticks, category) => {
			const part = (ticks / step) * STRIP.height;
			pen.fillStyle = theme[CATEGORY[category].name];
			if (part > 0) pen.fillRect((column * width) / columns, y - part, width / columns + 0.3, part);
			y -= part;
		});
	}
	const every = [10, 30, 60, 120, 300, 600].find((step) => step * TPS * scale > 56) ?? 1200;
	pen.fillStyle = theme.soft;
	for (let at = 0; at * TPS < run.ticks; at += every) {
		const x = at * TPS * scale;
		pen.fillRect(x, STRIP.top + STRIP.height, 1, 4);
		if (x + 30 < width) pen.fillText(clock(at * TPS, false), x + 4, STRIP.top + STRIP.height + 8);
	}
	for (const event of run.main) sign(pen, event[1], clamp(event[0] * scale, 6, width - 6), 11, 6);
	const x = clamp(tick * scale, 1, width - 1);
	pen.fillStyle = theme.page;
	pen.fillRect(x - 2.5, STRIP.top - 5, 5, STRIP.height + 10);
	pen.fillStyle = theme.ink;
	pen.fillRect(x - 1, STRIP.top - 5, 2, STRIP.height + 10);
}

const windowTicks = () => ($('detail').clientWidth < 520 ? 160 : 320);

/** The seconds around the play head: what the bot does, how fast the camera turns, and every small event. */
function drawDetail() {
	const { pen, width, height } = begin($('detail'));
	const { run, tick } = state;
	const span = windowTicks();
	const from = tick - span / 2;
	const scale = width / span;
	const place = (at) => (at - from) * scale;
	const list = run.categories;
	for (let index = Math.max(0, lastAt(list.length / 3, (i) => list[i * 3], from)) * 3; index < list.length && list[index] < from + span; index += 3) {
		const [left, right] = [Math.max(0, place(list[index])), Math.min(width, place(list[index + 1]))];
		const name = CATEGORY[list[index + 2]].name;
		pen.fillStyle = theme[name];
		pen.fillRect(left, 0, Math.max(1, right - left - 1), 20);
		const label = name === 'dig' ? seconds(list[index + 1] - list[index]) : CATEGORY[list[index + 2]].label;
		if (pen.measureText(label).width + 12 < right - left) {
			pen.fillStyle = ['dig', 'aim', 'wait'].includes(name) ? '#0b1218' : '#ffffff';
			pen.fillText(label, left + 6, 10.5);
		}
	}
	// Camera speed as an area on a square-root scale, so slow drifts stay visible beside fast turns.
	const [top, bottom] = [30, height - 20];
	const most = 900;
	const rise = (speed) => bottom - Math.sqrt(Math.min(speed, most) / most) * (bottom - top);
	if (run.turning) {
		pen.fillStyle = theme.line;
		for (const speed of [100, 400]) pen.fillRect(0, rise(speed), width, 1);
		pen.beginPath();
		const first = Math.max(0, Math.floor(from));
		pen.moveTo(place(first - 1), bottom);
		for (let at = first; at <= Math.min(run.ticks, from + span + 1); at++) {
			pen.lineTo(place(at - 1), rise(run.turning[at]));
			pen.lineTo(place(at), rise(run.turning[at]));
		}
		pen.lineTo(Math.min(width, place(run.ticks)), bottom);
		pen.closePath();
		pen.fillStyle = theme.aim;
		pen.globalAlpha = 0.55;
		pen.fill();
		pen.globalAlpha = 1;
	}
	pen.fillStyle = theme.soft;
	if (run.turning) for (const speed of [100, 400]) pen.fillText(`${speed} °/s`, 4, rise(speed) - 7);
	for (let at = Math.ceil(from / 40) * 40; at < from + span; at += 40) {
		if (at < 0 || at > run.ticks) continue;
		pen.fillRect(place(at), bottom, 1, 4);
		if (place(at) < width - 34) pen.fillText(clock(at, false), place(at) + 4, bottom + 11);
	}
	// Names where they fit: right of the axis labels and before the next mark.
	const shown = run.events.filter((event) => event[0] >= from && event[0] <= from + span);
	shown.forEach((event, index) => {
		const x = place(event[0]);
		sign(pen, event[1], x, top + 14, 5);
		const next = index + 1 < shown.length ? place(shown[index + 1][0]) - 6 : Infinity;
		if (x < 48 || x + 9 + pen.measureText(event[2]).width > next) return;
		pen.fillStyle = theme.ink;
		pen.fillText(event[2], x + 9, top + 14.5);
	});
	pen.fillStyle = theme.page;
	pen.fillRect(width / 2 - 2.5, 0, 5, bottom);
	pen.fillStyle = theme.ink;
	pen.fillRect(width / 2 - 1, 0, 2, bottom);
}

function setUpTimelines() {
	const overview = $('overview');
	const tickAt = (event) => ((event.clientX - overview.getBoundingClientRect().left) / overview.clientWidth) * state.run.ticks;
	const markAt = (event) => {
		const box = overview.getBoundingClientRect();
		if (event.clientY - box.top > STRIP.top) return -1;
		const scale = overview.clientWidth / state.run.ticks;
		let [best, found] = [event.pointerType === 'touch' ? 20 : 10, -1];
		state.run.main.forEach((mark, index) => {
			const away = Math.abs(clamp(mark[0] * scale, 6, overview.clientWidth - 6) - (event.clientX - box.left));
			if (away <= best) [best, found] = [away, index];
		});
		return found;
	};
	let dragging = false;
	overview.addEventListener('pointerdown', (event) => {
		const mark = markAt(event);
		if (mark >= 0) {
			state.jump = mark;
			seek(state.run.main[mark][0] - LEAD);
			return;
		}
		dragging = true;
		overview.setPointerCapture(event.pointerId);
		seek(tickAt(event));
	});
	overview.addEventListener('pointermove', (event) => {
		if (dragging) return seek(tickAt(event));
		const mark = markAt(event);
		const tip = $('tip');
		if (event.pointerType === 'touch') return;
		tip.hidden = false;
		if (mark >= 0) {
			const [at, , title, detail] = state.run.main[mark];
			tip.replaceChildren(el('b', {}, `${title}, ${clock(at)}`), detail);
		} else {
			const at = clamp(tickAt(event), 0, state.run.ticks - 1);
			tip.replaceChildren(el('b', {}, clock(at)), CATEGORY[state.run.category(at)].label);
		}
		tip.style.left = `${clamp(event.clientX + 12, 8, innerWidth - tip.offsetWidth - 8)}px`;
		tip.style.top = `${event.clientY - tip.offsetHeight - 12}px`;
	});
	overview.addEventListener('pointerleave', () => ($('tip').hidden = true));
	for (const kind of ['pointerup', 'pointercancel']) overview.addEventListener(kind, () => (dragging = false));

	const detail = $('detail');
	let held = null;
	detail.addEventListener('pointerdown', (event) => {
		held = [event.clientX, state.tick, false];
		detail.setPointerCapture(event.pointerId);
	});
	detail.addEventListener('pointermove', (event) => {
		if (!held) return;
		const moved = event.clientX - held[0];
		if (Math.abs(moved) > 3) held[2] = true;
		if (held[2]) seek(held[1] - (moved / detail.clientWidth) * windowTicks(), false);
	});
	detail.addEventListener('pointerup', (event) => {
		// A tap moves the play head to the tapped moment.
		if (held && !held[2]) seek(state.tick + ((event.clientX - detail.getBoundingClientRect().left) / detail.clientWidth - 0.5) * windowTicks());
		held = null;
	});
	detail.addEventListener('pointercancel', () => (held = null));
}

function setUpOrbit() {
	const canvas = $('view');
	const fingers = new Map();
	let spread = 0;
	const zoom = (factor) => {
		scene.orbit.distance = clamp(scene.orbit.distance * factor, 2.5, 30);
		state.dirty = true;
	};
	canvas.addEventListener('pointerdown', (event) => {
		if (!scene || scene.first) return;
		fingers.set(event.pointerId, [event.clientX, event.clientY]);
		canvas.setPointerCapture(event.pointerId);
		spread = 0;
	});
	canvas.addEventListener('pointermove', (event) => {
		const last = fingers.get(event.pointerId);
		if (!last) return;
		fingers.set(event.pointerId, [event.clientX, event.clientY]);
		if (fingers.size === 1) {
			scene.orbit.yaw += (event.clientX - last[0]) * 0.4;
			scene.orbit.pitch = clamp(scene.orbit.pitch + (event.clientY - last[1]) * 0.3, -80, 88);
			state.dirty = true;
		} else {
			const [a, b] = [...fingers.values()];
			const now = Math.hypot(a[0] - b[0], a[1] - b[1]);
			if (spread > 0) zoom(spread / now);
			spread = now;
		}
	});
	for (const kind of ['pointerup', 'pointercancel']) canvas.addEventListener(kind, (event) => fingers.delete(event.pointerId));
	canvas.addEventListener('wheel', (event) => {
		if (!scene || scene.first) return;
		event.preventDefault();
		zoom(Math.exp(event.deltaY * 0.0012));
	}, { passive: false });
}

function setView(first) {
	$('view-first').setAttribute('aria-pressed', first);
	$('view-chase').setAttribute('aria-pressed', !first);
	$('stage').classList.toggle('chase', !first);
	if (scene) {
		if (scene.first && !first) scene.behind(state.tick);
		scene.first = first;
		scene.focus = null;
	}
	state.dirty = true;
}

function setUpControls() {
	$('play').addEventListener('click', () => setPlaying(!state.playing));
	$('previous').addEventListener('click', () => step(-1));
	$('next').addEventListener('click', () => step(1));
	$('view-first').addEventListener('click', () => setView(true));
	$('view-chase').addEventListener('click', () => setView(false));
	for (const speed of SPEEDS) {
		$('speeds').append(el('button', { type: 'button', 'aria-pressed': String(speed === state.speed), onclick: () => setSpeed(speed) }, `${number(speed, speed < 1 ? 1 : 0)}x`));
	}
	addEventListener('keydown', (event) => {
		if (event.ctrlKey || event.metaKey || event.altKey) return;
		const button = event.target.closest?.('button');
		if (event.key === ' ' && button && button.id !== 'play') return;
		const actions = {
			' ': () => setPlaying(!state.playing), ArrowLeft: () => (event.shiftKey ? step(-1) : seek(state.tick - 2 * TPS)),
			ArrowRight: () => (event.shiftKey ? step(1) : seek(state.tick + 2 * TPS)),
		};
		if (!actions[event.key]) return;
		event.preventDefault();
		actions[event.key]();
	});
}

function setSpeed(speed) {
	state.speed = speed;
	[...$('speeds').children].forEach((button, index) => button.setAttribute('aria-pressed', String(SPEEDS[index] === speed)));
}

function selectRun(index) {
	state.run = runs[index];
	state.jump = null;
	setPlaying(false);
	[...$('run-switch').children].forEach((button, at) => button.setAttribute('aria-pressed', String(at === index)));
	const run = state.run;
	$('run-line').textContent = [run.module, run.mod && `Mod ${run.mod}`, run.speed && run.speed !== '?' && `Mining Speed ${run.speed}`, `${clock(run.ticks, false)} Minuten`].filter(Boolean).join(', ');
	$('length').textContent = `von ${clock(run.ticks)}`;
	$('overview').setAttribute('aria-valuemax', Math.round(run.ticks / TPS));
	state.tick = run.digs.length ? Math.min(run.digs[0][0] + 10, run.ticks) : 0;
	showNotice();
	if (scene && run.hasPlayer) {
		scene.load(run);
		if (!scene.first) scene.behind(state.tick);
	}
	drawVerdicts();
	drawLists();
	state.dirty = true;
}

/** What the 3D view has to say while it is not there (loading, failed); stays when another run is chosen. */
let viewNotice = null;

function showNotice(text = viewNotice) {
	const missing = !state.run.hasPlayer;
	if (missing) text = 'In diesem Log fehlen die Kamera-Zeilen, deshalb gibt es hier nur die Zahlen.';
	$('notice').hidden = !text;
	$('notice').textContent = text ?? '';
	$('stage').classList.toggle('empty', missing);
	$('view-first').parentElement.hidden = missing;
	for (const id of ['keys', 'aimed', 'crosshair']) $(id).style.visibility = text ? 'hidden' : '';
}

// ── Numbers and lists ──────────────────────────────────────────────

const FORMAT = {
	n: (value) => number(value, 0), n1: (value) => number(value, 1), pct: (value) => `${number(value, value < 10 ? 1 : 0)}\u00a0%`,
	deg: (value) => `${number(value, 0)}°`, degs: (value) => `${number(value, 0)}\u00a0°/s`, s: (value) => `${number(value, 2)}\u00a0s`,
	blocks: (value) => `${number(value, 1)}\u00a0Blöcke`,
};
const show = (value, unit) => (value === null || value === undefined ? 'nicht im Log' : FORMAT[unit](value));
const plural = (value, one, many) => `${value} ${value === 1 ? one : many}`;

function rate(name, value) {
	const [good, weak] = DATA.ratings[name];
	const better = good > weak ? (a, b) => a >= b : (a, b) => a <= b;
	return better(value, good) ? 'good' : better(value, weak) ? 'middle' : 'bad';
}
const RATED = { good: 'gut', middle: 'mittel', bad: 'schwach' };

/** The three questions, each with one number, what is behind it and the worst moment to look at. */
function drawVerdicts() {
	const run = state.run;
	const { numbers, shares } = run;
	const old = runs.length > 1 && run !== runs[0] ? runs[0] : null;
	const card = (rating, title, figure, words, what, more, link) => el('div', { class: `verdict ${rating}` }, el('h3', {}, title),
		el('p', { class: 'figure' }, figure, el('small', {}, words)), el('p', { class: 'what' }, what), more ? el('p', {}, more) : null, link);
	const link = (text, tick) => el('button', { type: 'button', class: 'link', onclick: () => jumpTo(tick) }, text);
	const was = (text) => (old ? `Vorher ${text}. ` : '');

	const slow = rate('dig_share', shares.dig);
	const gap = run.gaps[0];
	const cards = [card(slow, 'Ist er träge?', `${number(shares.dig, 0)} %`, RATED[slow], 'der Zeit gräbt er an einem Block, der auch kaputt geht.',
		`${was(`${number(old?.shares.dig ?? 0, 0)} %`)}${numbers.dig_extra >= 5 ? `Ein Block dauert ${show(numbers.dig_time, 's')} statt ${show(numbers.dig_expected, 's')}. ` : ''}Zwischen zwei Blöcken am selben Platz vergehen ${show(numbers.pause, 's')}, bei jedem zehnten ${show(numbers.pause_p90, 's')} oder mehr.`,
		gap ? link(`Längste Lücke ansehen, ${seconds(gap.end - gap.start)}`, gap.start) : null)];

	if (numbers.turn_waste === null) {
		cards.push(card('', 'Schaut er komisch herum?', '?', '', 'Ohne Kamera-Zeilen im Log nicht messbar.',
			`${plural(numbers.glances, 'Blick', 'Blicke')} zur Seite, ${numbers.hesitations}-mal gezögert.`, null));
	} else {
		const look = rate('turn_waste', numbers.turn_waste);
		const worst = run.detours[0];
		cards.push(card(look, 'Schaut er komisch herum?', `${number(numbers.turn_waste, 0)} %`, RATED[look], 'seiner Drehung beim Abbauen war Umweg.',
			`${was(`${old?.numbers.turn_waste == null ? 'nicht gemessen' : `${number(old.numbers.turn_waste, 0)} %`}`)}${show(numbers.turn_per_block, 'deg')} pro Block, `
				+ `${plural(numbers.overshoots, 'Überschwinger', 'Überschwinger')}, ${plural(numbers.glances, 'Blick', 'Blicke')} zur Seite, ${numbers.hesitations}-mal gezögert.`,
			worst ? link(`Größten Umweg ansehen, ${number(worst.path, 0)}° statt ${number(worst.direct, 0)}°`, worst.start) : null));
	}

	const hops = run.warps.filter((warp) => warp.kind !== '/warp camp');
	const good = hops.filter((warp) => warp.outcome === 'landed').length;
	const snow = hops.filter((warp) => warp.ground.startsWith('Schnee,'));
	const snowGood = snow.filter((warp) => warp.outcome === 'landed').length;
	const stop = run.events.find((event) => event[1] === 'stop');
	const culprit = run.warps.find((warp) => warp.outcome === 'stopped');
	const travel = culprit ? 'bad' : stop || good < hops.length * 0.8 ? 'middle' : hops.length ? 'good' : '';
	const words = culprit ? 'Failsafe nach Warp' : stop ? 'Failsafe, nicht vom Warp' : hops.length ? (travel === 'good' ? 'kein Failsafe' : hops.every((warp) => ['landed', 'failed'].includes(warp.outcome)) ? 'einige abgebrochen' : 'einige daneben') : '';
	cards.push(card(travel, 'Löst Warpen den Failsafe aus?', hops.length ? `${good} von ${hops.length}` : 'Kein Warp', words,
		hops.length ? 'Warps sind da gelandet, wo er hinwollte.' : 'In diesem Lauf hat er nicht gewarpt.',
		[snow.length ? `Auf Schneelagen: ${snowGood} von ${snow.length}.` : hops.some((warp) => warp.ground) ? 'Keiner davon ging auf Schneelagen.' : '', stop ? `Gestoppt: ${stop[3]}.` : ''].filter(Boolean).join(' '),
		stop ? link(`Zum Stopp bei ${clock(stop[0])}`, stop[0] - 40) : snow.length ? link('Einen Warp auf Schnee ansehen', snow[0].start) : null));
	$('verdicts').replaceChildren(...cards);
}

// Averages over things that may not happen at all in a run.
const PER = { blocks_per_throw: 'throws', warp_time: 'warps', trip_time: 'trips' };

function drawNumbers() {
	const compare = runs.length > 1;
	const bars = el('div', { class: 'share' });
	for (const run of runs) {
		bars.append(el('span', { class: 'name' }, compare ? run.label : 'Zeit'), el('div', { class: 'stack', role: 'img', 'aria-label': `Zeitanteile ${run.label}` },
			...CATEGORY.filter(({ name }) => run.shares[name] > 0).map(({ name, label }) => el('i', { swatch: name, title: `${label}: ${number(run.shares[name], 1)} %`, style: `flex: ${run.shares[name]} 0 0` }))));
	}
	const head = (first) => el('thead', {}, el('tr', {}, el('th', { scope: 'col' }, first), ...runs.map((run) => el('th', { scope: 'col', class: 'value' }, run.label))));
	const shares = el('table', { class: 'sharelist' }, compare ? head('Zeitanteil') : null, el('tbody', {}, ...CATEGORY.map(({ name, label, note }) => el('tr', {},
		el('th', { scope: 'row' }, el('i', { class: 'swatch', swatch: name }), ` ${label}`, el('small', {}, note)),
		...runs.map((run) => el('td', { class: 'value' }, `${number(run.shares[name], 1)} %`, el('small', {}, seconds((run.shares[name] / 100) * run.ticks, 0))))))));
	$('shares').replaceChildren(bars);

	const block = (title, rows) => el('div', {}, el('h3', {}, title), el('table', {}, compare ? head('') : null, el('tbody', {}, ...rows)));
	const blocks = { time: el('div', {}, el('h3', {}, 'Wofür die Zeit draufgeht'), shares) };
	for (const [group, title] of Object.entries(DATA.groups)) {
		const rows = DATA.metrics.filter((metric) => metric[1] === group).map(([key, , label, unit, better, note]) => {
			const values = runs.map((run) => run.numbers[key]);
			const none = (run) => run.numbers[PER[key]] === 0;
			return el('tr', {}, el('th', { scope: 'row' }, label, el('small', {}, note)), ...values.map((value, index) => el('td', { class: 'value' }, none(runs[index]) ? '-' : show(value, unit),
				compare && index === 1 ? difference(values[0], value, better, (unit === 'n' && key !== 'stops') || key.endsWith('_cost')) : null)));
		});
		blocks[group] = block(title, rows);
	}
	$('metrics').replaceChildren(el('div', {}, blocks.time, blocks.pace, blocks.travel), el('div', {}, blocks.yield, blocks.camera, blocks.flow));
}

/** Change from the first to the second run; totals of runs of different length compare per minute. */
function difference(old, now, better, total) {
	if (old === null || now === null || old === undefined || now === undefined) return null;
	if (total) [old, now] = [old / runs[0].numbers.minutes, now / runs[1].numbers.minutes];
	if (Math.abs(now - old) <= Math.abs(old) * 0.02) return el('small', {}, 'gleich');
	const change = old ? `${now > old ? '+' : '-'}${number(Math.abs((now - old) / old) * 100, 0)}\u00a0%${total ? ' pro\u00a0min' : ''}` : '';
	if (!better) return el('small', {}, change);
	const good = (now - old) * better > 0;
	return el('small', { class: good ? 'better' : 'worse' }, `${change} ${good ? 'besser' : 'schlechter'}`.trim());
}

function drawLists() {
	const run = state.run;
	const row = (tick, big, text, more, parts, bad) => el('li', {}, el('button', { type: 'button', onclick: () => jumpTo(tick) },
		el('span', { class: `big${bad ? ' bad' : ''}` }, big), el('span', {}, text, more ? el('small', {}, more) : null), el('span', { class: 'at' }, `bei ${clock(tick)}`), parts));
	const none = (text) => el('li', { class: 'none' }, text);

	const longest = run.gaps[0] ? run.gaps[0].end - run.gaps[0].start : 1;
	$('gaps').replaceChildren(...(run.gaps.length ? run.gaps.map((gap) => {
		const length = gap.end - gap.start;
		const parts = el('span', { class: 'parts', style: `width: ${Math.max(4, (length / longest) * 100)}%` }, ...gap.parts.map((ticks, index) => (ticks ? el('i', { swatch: CATEGORY[index].name, style: `flex: ${ticks} 0 0` }) : null)));
		return row(gap.start, seconds(length), gap.text, null, parts);
	}) : [none('Keine Lücke, er hat durchgegraben.')]));

	$('detours-lead').textContent = 'Von Dig zu Dig: so weit hat er gedreht, so weit wäre nötig gewesen.';
	$('detours').replaceChildren(...(run.detours.length ? run.detours.map((turn) => row(turn.start, `${number(turn.path, 0)}°`,
		`statt ${number(turn.direct, 0)}°`, [turn.why, `Pause ${seconds(turn.pause, 2)}`].filter(Boolean).join(', '))) : [none(run.cam ? 'Kein großer Umweg.' : 'Ohne Kamera-Zeilen im Log nicht messbar.')]));

	$('warps-lead').textContent = 'Jeder Warp mit Dauer bis zur Landung und dem Block, auf dem er landet.';
	const stop = run.events.find((event) => event[1] === 'stop' || event[1] === 'end');
	// First what went wrong and what landed on snow layers; the rest on request.
	const telling = (warp) => warp.outcome !== 'landed' || warp.ground.startsWith('Schnee,');
	const line = (warp) => row(warp.start, seconds(warp.ticks, 2), `${warp.kind}, ${warp.text}`,
		[warp.ground && `${warp.outcome === 'landed' ? 'auf' : 'Ziel'}: ${warp.ground}`, warp.cell && `(${warp.cell.join(', ')})`, warp.detail].filter(Boolean).join(' '), null, warp.outcome !== 'landed');
	const chosen = run.warps.length <= 8 ? run.warps : run.warps.filter(telling);
	const rows = chosen.map(line);
	if (stop) rows.push(row(stop[0], stop[2], run.stop, null, null, stop[1] === 'stop'));
	if (!rows.length) rows.push(none(`Keine Warps. ${run.stop}`));
	if (chosen.length < run.warps.length) {
		const all = el('button', { type: 'button', class: 'link', onclick: () => $('warps').replaceChildren(...run.warps.map(line), ...(stop ? rows.slice(chosen.length, -1) : [])) }, `Alle ${run.warps.length} Warps zeigen`);
		rows.push(el('li', { class: 'more' }, all));
	}
	$('warps').replaceChildren(...rows);
}

function drawChrome() {
	$('legend').replaceChildren(...CATEGORY.map(({ name, label }) => el('li', {}, el('i', { class: 'swatch', swatch: name }), label)));
	if (runs.length > 1) {
		$('run-switch').hidden = false;
		runs.forEach((run, index) => $('run-switch').append(el('button', { type: 'button', 'aria-pressed': 'false', onclick: () => selectRun(index) }, run.label)));
	}
	const [good, weak] = DATA.ratings.dig_share;
	const [calm, wild] = DATA.ratings.turn_waste;
	$('footer').textContent = `Einstufung: Graben ab ${good} % gut, unter ${weak} % schwach. Umwege der Kamera bis ${calm} % gut, über ${wild} % schwach. Das sind Richtwerte, keine gemessenen Grenzen. `
		+ 'Tastatur: Leertaste spielt ab, Pfeiltasten springen 2 Sekunden, mit Umschalt zum nächsten Ereignis. Der gelbe Rahmen ist der Zielblock, der rote Punkt die Stelle, auf die er zielen will.';
}

// ── Start ──────────────────────────────────────────────────────────

readTheme();
drawChrome();
setUpControls();
setUpTimelines();
setUpOrbit();
drawNumbers();
selectRun(runs.length - 1);
matchMedia('(prefers-color-scheme: dark)').addEventListener('change', readTheme);
new MutationObserver(readTheme).observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
new ResizeObserver(() => (state.dirty = true)).observe($('player'));
requestAnimationFrame(loop);

if (runs.some((run) => run.hasPlayer)) {
	try {
		viewNotice = 'Die 3D-Ansicht lädt.';
		showNotice();
		const THREE = await import(THREE_URL);
		scene = new Scene(THREE, $('view'));
		viewNotice = null;
		if (state.run.hasPlayer) {
			scene.load(state.run);
			showNotice();
		}
		state.dirty = true;
	} catch (error) {
		console.warn('replay: no 3D view', error);
		scene = null;
		viewNotice = 'Die 3D-Ansicht lässt sich nicht starten. Dafür braucht die Seite Internet und WebGL. Zeitleiste und Zahlen gehen trotzdem.';
		showNotice();
	}
}
// For checks from the console and automated tests.
window.minerReplay = { state, seek, runs, get scene() { return scene; }, setView, selectRun };
