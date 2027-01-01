# The new menu: draft of 2027-01-01

Chosen direction, built from the "Eine Liste" idea of the six drafts. Pictures: `node neu-shot.mjs <ascii.png of the client jar> <folder>`.

## What is wrong today

- Three columns: the eye jumps between category, card and settings. At 1920x1080 much of the window is empty while texts are cut off.
- Module descriptions are cut after two lines on almost every card; large modules hide their settings behind up to five tabs.
- Values of selects and keys look like plain text; nothing says they can be clicked.
- Editors are separate screens behind a module, a settings panel and a button.
- Waypoints: map and form exclude each other; the selected point's actions sit in the footer, far away, and lose their labels in half a window;
  type, count and position share one cut-off grey line; most route actions exist only in the right-click menu.
- At half a screen the categories are icons without names.

## Decisions

1. One window for everything, tabs at the top: Modules, Waypoints, ESP, Dailies, Profiles, Effects (sounds and particles), Macros, Games, HUD.
   Commands and module rows open the same tabs. Escape goes one step back.
2. Modules are one list. Category chips filter it ("All", "On", "Here" = fits the current island). A row has a name, one short line and the
   switch. A click opens all settings below the row, in 1 to 3 columns with headings instead of tabs.
3. Typing searches at once; settings can be changed in the results. Editor entries are found, too.
4. Every value that can be changed has a visible field. A sound has its play button beside it.
5. Waypoints: the map is always there, the list beside it, the selected point or group below the map. Map actions are buttons on the map.
6. ESP, Dailies, Profiles and Effects share that list and detail pattern; no tabs inside the detail.
7. Changes apply at once. "Undo changes" appears in the header only when there are some and replaces Discard. Delete keeps its two steps.
8. Colours: a nearly neutral dark window, the accent only for what is on or selected. The accent stays configurable; pixel icons only.
9. Half a window: chips wrap, one settings column, the waypoint map on top of the list.

## Order of the PRs

1. Shared pieces: tabs, chips, visible fields, setting columns. 2. Modules tab and search. 3. Waypoints. 4. ESP, Dailies, Profiles, Effects.
5. Macros, Games and HUD editor in the same frame. 6. Remove what is left of the old screens, docs.
Each with screenshot targets at 1920x1080 and half a window.
