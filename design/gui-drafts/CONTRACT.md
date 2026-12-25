# GUI drafts for the Xclipsen mod: contract for one draft

Six clickable drafts of the mod's menu ("ClickGUI", opened in game with Right Shift). The player picks one tomorrow; it is then
built in Kotlin for Minecraft. Each draft is one file `<id>.html` (own CSS and JS inline) next to the shared files:
`base.css` (stage, game background, HUD text), `data.js` (real modules and settings, exported from the mod), `core.js` (all
logic without looks, global `Core`), `img/`. Only edit your own `<id>.html`. Do not edit shared files; report a bug in them.

## What the player said

- Today: a window with three columns (category sidebar, module cards, settings). Disliked: **the three columns** (the eye jumps between
  category, card and settings) and **the sub-windows** (Waypoints, Profiles, Sound Manager and so on open as separate screens).
- Likes NoammAddons: "simply a list with everything that you can search".
- Wants it **modern**, and each of the six drafts **entirely its own** in layout, color, shape and type. Accent color stays configurable.
- Hates emoji and icon-font glyphs. Use the pixel icons (`Core.icon`) or plain text. No arrows or symbols as icons from Unicode.
- Plays at 1920x1080 with GUI scale 2.

## Rules for every draft

1. Skeleton: `<!DOCTYPE html>`, `<html lang="en">`, `<meta charset="utf-8">`, a `<title>`, `<link rel="stylesheet" href="base.css">`, `<div id="stage"><div id="menu">…</div></div>`, `<script src="data.js"></script><script src="core.js"></script>`, then your script, which calls `Core.init({ accent, onOpen, onEscape })`.
2. **The stage is in Minecraft GUI pixels**: 960x540 at GUI scale 2, 640x360 at GUI scale 3 (`#stage[data-gui="3"]`, event `size`). Core scales it to the
   window. So body text is about 8 to 10 px, a row 14 to 24 px high, a switch about 18x10. Everything has to be usable at both sizes: nothing off
   screen, long content scrolls inside its panel. Pointer math: use `getBoundingClientRect()` ratios or divide by `Core.scale()`.
3. Must be buildable in Minecraft: rectangles, rounded rectangles, gradients, textures, one full-screen background blur, text, scissored scrolling, simple
   eased motion. No per-element backdrop blur over moving content, no SVG filters, no blend-mode tricks. The one background blur is `--game-blur` / `--game-dim` / `--game-sat` on `#stage`.
4. Fonts: Google Fonts (OFL) via `<link>`, one or two families that fit your direction (Minecraft can load TTF fonts). HUD text keeps its pixel font.
5. **No three-column layout and no separate windows or screens for editors.** Settings appear next to or at the thing you clicked. Editors are part of the menu.
6. All 51 modules reachable, toggleable, with **all** their settings: kinds `toggle, slider, color, sound, select, search, text, key, button, action, grid`. Respect `Core.visible(s)` and `Core.enabled(s)`.
   Show `s.d` (description) in some quiet way (tooltip after a short hover, or a line under the label). Module descriptions can be long: clamp and show the rest on demand.
7. All editors: `sounds, particles, waypoints, esp, profiles, dailies, macros, minigames` plus HUD positions (`Core.hud`). Sound rows have their level slider **directly in the row** plus Play and the group's level. Long lists use `Core.vlist`.
8. Search: typing anywhere starts it. It covers modules, settings, editor items (2,000 sounds) and HUD elements (`Core.search`). A hit leads straight to the thing, opened and briefly marked.
9. Escape goes one step back (`onEscape` returns true when it closed something), and closes the menu at the top level. Keyboard: arrows/Tab/Enter work for the main path, visible focus.
10. Texts in the draft are English (the mod's UI language), sentence case, short. No lorem ipsum, no marketing, no explanation of the design in the UI. Clipped text ends with an ellipsis.
11. Motion: 120 to 220 ms, only as the answer to an action, `prefers-reduced-motion` respected (base.css does the basics).
12. The accent comes from CSS variables Core sets: `--accent`, `--accent-rgb` (for `rgb(var(--accent-rgb) / .2)`), `--on-accent`. The draft must still look good with purple, blue, mint, orange and pink accents.
13. Performance as in a game: no layout of thousands of nodes, no work per frame while idle.
14. First frame: the menu opens in a realistic working state (something selected or open, as if the player just used it), not an empty shell.

## Core API

- `Core.categories` `[{id,label,group}]` (10: MINING, GARDEN, GALATEA, SAFARI, DUNGEON = group "Islands"; SKYBLOCK, VISUALS, CONTROLS, SOCIAL, SYSTEM = "General"), `Core.catLabel(id)`.
- `Core.modules` `[{id,label,desc,cat,toggle,on,groups:[{label,settings}],settings,editor?}]`; `toggle:false` means it has no switch. A module without settings and editor only toggles.
  `Core.module(id)`, `Core.toggleModule(m[, on])`, `Core.isChanged(m|s)`, `Core.live(id)` (short live value such as "Pests in 2:41", or null), `Core.favorites` (ids), `Core.island` ("Galatea"), `Core.hereCats`.
- Setting `s`: `{id,t,l,d,v,def,…}`; `Core.set(s, v)`, `Core.reset(s)`, `Core.text(s)` (value as shown), `Core.pct(s)` (0..1).
  - `toggle` v bool. `slider` min,max,step. `color` v "#RRGGBB" (`Core.colorPicker(s)` returns an unstyled picker: `.cp .cp-plane .cp-hue .cp-hex`). `select`/`search` `o` = option labels, v = index (`search`: show a filter field).
  - `sound` v = id, `Core.soundSliders(s)` = [volume, pitch] as slider settings, ids in `Core.sounds`, names `Core.soundTitle(id)`, `Core.play(id, percent, pitch)`.
  - `text` v, `ph`, `masked`. `key` v; `Core.captureKey(cb)`. `button` `danger`, `confirm` (two-step). `action` shows `v`, click acts. `grid` `n` x `n` cells, `cells` labels (null = empty), `v` = array of active indices.
- `Core.editors[id]`: `{title, noun, module, filters:[{id,label}], items(filterId), actions:[{label,icon?,danger?,confirm?,run}], canRemove, remove(item, parent?)}`.
  - Item: `{id,title,sub?,group?,on?,color?,fields:[settings],children?:[items],quick?}`. `quick` (sounds, particles) is the level slider for the row, `item.groupLevel` the slider setting of its group, `item.recent` set when just heard/seen. `on` undefined = no switch; to toggle set `item.on = …; Core.emit('editor', item)`.
  - waypoints: groups with `children` (points with x,y,z,color), `addChild(group)`. esp: `templates`. profiles: `activate(p)` (one active). dailies: `complete(t)`, `t.done`, `t.wait`, `t.status`. macros: `start(m)`, `m.module`.
- `Core.hud` `[{id,title,module,x,y,scale,lines,def}]` (x,y as 0..1 of the stage for the top-left corner), `Core.hudDom(h)` returns the element; drag, scale 0.5 to 4, reset to `h.def`.
- `Core.search(query, {limit, kinds})` → `[{kind:'module'|'setting'|'item'|'hud', module, setting, editor, item, parent, hud, title, path, at, len}]` (`at`,`len` = match in the title, at = -1 when it matched elsewhere).
- Events: `Core.on(({type, target}) => …)` with `setting`, `module`, `editor`, `accent`, `size`, `open`. Values change only through Core; redraw the touched part on the event (search results and open panels may show the same setting twice).
- DOM: `Core.el(tag, class, text)`, `Core.icon(NAME, 9|18|27)` in currentColor (MINING GARDEN GALATEA SAFARI DUNGEON SKYBLOCK VISUALS CONTROLS SOCIAL SYSTEM HUD_EDITOR BACK PLUS TRASH CHEVRON_UP CHEVRON_DOWN CHEVRON_RIGHT CHECK MAP SHARE PIN FILTER),
  `Core.bindSlider(track, s)`, `Core.vlist(box, rowHeight, count, row(i))` → `{refresh(count, keepScroll), scrollTo(i)}`, `Core.close()`.

## Checking your draft

`node shot.mjs <id> <name> [--gui 3] [--bg crimson] [--accent 38E8B0] [--do '<js run in the page, may be async>']` writes `/tmp/gui-drafts/<id>-<name>.png` (1920x1080) and prints console errors. Look at the
pictures with the Read tool and fix what you see. `node check.mjs <id>` runs the shared smoke test (all modules open, editors reachable by search, no errors, nothing off stage).
For it your page must define `window.Draft = { openModule(id), openEditor(id), search(query), closeAll() }`, which use the same code as clicks do and open instantly enough (≤ 300 ms).
