# Inventar-Presets und Slot Binds: Plan

Stand 2027-01-02, aus der Grilling-Session mit la. Gebaut wird frühestens ab 2027-01-03, 14:00, und erst, wenn la diesen Plan
gut findet. Den von la bestätigten Entwurf der Oberfläche zeigt `docs/drafts/inventory-presets-2027-01-02.html` (im Browser
öffnen).

## Ziel

Ein Profilwechsel bringt auch das passende Inventar mit: Loadout, Hotbar und der Rest des Inventars, fehlende Items kommen
aus dem Storage. Alles ist ein fester Teil der Mod und hängt an den vorhandenen Profilen. Dazu Slot Binds: Shift-Klick
tauscht ein Item mit seinem verbundenen Hotbar-Platz.

## Entscheidungen von la

| Thema | Entscheidung |
|---|---|
| Auslöser | Sofort und von selbst nach dem Profilwechsel, sobald der Spieler stillsteht. Die Mod öffnet das Inventar selbst |
| Umfang | Je Preset wählbar: nur Hotbar oder ganzes Inventar. Einzelne Plätze können „egal" sein |
| Fehlende Items | Die Mod holt sie selbst aus Backpacks und Ender Chests |
| Übrige Items | Was zu einem anderen Preset gehört, geht an seinen Platz im Storage zurück. Alles andere (Drops) bleibt im Inventar |
| Noch kein Platz im Storage | Je Preset ein Backpack oder eine Ender-Chest-Seite. Ohne Auswahl bleibt das Item im Inventar |
| Loadout | Wird über `/loadouts` mit angezogen, vor dem Umräumen |
| Inseln | Überall in SkyBlock, außer im Dungeon selbst: das Dungeon-Preset lädt nur davor, etwa im Dungeon Hub |
| Tempo | 0,1 s je Schritt, mit Regler |
| Unterbrechung | Bewegung oder Schaden: Pause, weiter im Stillstand. Fenster selbst geschlossen: Schluss bis zum nächsten Start |
| Macros | Startet ein Macro mit einem Profil, lädt es vorher dessen Preset. Fehlt ein Item, startet es nicht. Während ein Macro läuft, wird nie umgeräumt |
| Welches Item | Nur genau dieses Item, kein Ersatz. Bei stapelbaren Items zählt die Art (SkyBlock-ID) |
| Oberfläche | Eigenes Fenster mit Taste, im Stil des neuen Menüs, wie im Entwurf |
| Storage im Fenster | Nur zum Auswählen eines Items. Das Storage von Hypixel bleibt, wie es ist |
| Slot Binds | Überall gleich, ein Profil kann eigene haben. Angelegt im Inventar mit einer Taste |
| „Load now" | Darf als zweite Ausnahme neben „Warp there" aus einem Mod-Fenster heraus etwas auslösen |

## Technik

Festgelegt vom Agenten, nicht von la.

### Modul und Daten

- **Modul „Inventory Presets"** in `CONTROLS`. Slot Binds sind eine Gruppe darin. Einstellungen: Umräumen an/aus, Slot Binds
  an/aus, Tempo (Start 100 ms), Wartezeit im Stillstand (Start 3 s), Bind-Taste, Taste für das Fenster.
- **Fenster** `InventoryPresetsScreen` auf `XclipsenNebulaSubScreen`: Liste links, `DetailCanvas` mit den 36 Plätzen und das
  Formular darunter. Ein Klick auf einen Platz wählt ein Item aus dem Inventar oder einer schon gesehenen Seite, „Any item"
  oder leer.
- **Presets und Plätze im Storage gelten je Account und SkyBlock-Profil** (`config/Xclipsen/players/<uuid>.json`, darin nach
  `SkyBlockProfile`-ID). Sie nennen einzelne Items dieses Accounts und wären auf einem anderen sinnlos. Ohne bekannte
  Profil-ID wird nicht umgeräumt. Ein Preset verweist auf die ID seines Xclipsen-Profils, jedes Profil hat höchstens eins.
- **Loadout beim Wechsel** (1 bis 12 oder keins) und **eigene Slot Binds** sind Felder von `ActivityProfile`, die
  allgemeinen Slot Binds liegen in der gemeinsamen Config. Neue Felder folgen der Liste in `AGENTS.md` (Default, `copy()`,
  Normalisierung, Arbeitskopie, Menü, Speichern). Das „Loadout on Start" eines Macros geht dem des Profils vor.

### Items erkennen

Gelesen wird wie in `SkyBlockItemIds` aus den Custom Data:

1. Hat das Item eine `uuid` (Waffen, Werkzeuge, Rüstung), zählt genau diese. Sie bleibt bei Reforge und Verzauberung gleich.
2. Sonst zählt die SkyBlock-ID, zum Beispiel `SUPERBOOM_TNT` oder `ENDER_PEARL`. Tränke, Bücher und Runen brauchen dazu Art und
   Stufe, sonst wären alle Tränke dasselbe. Die Menge ist egal; bei mehreren Stapeln zählt der größte.
3. Ohne beides zählt Minecraft-Art und Name.

### Umräumen

- **Jeder Schritt ist ein `ContainerInput.SWAP`** zwischen einem Platz und einem Hotbar-Platz, also eine Zahlentaste über
  einem Item. Nichts hängt am Cursor, auch nicht bei einem Abbruch. In die Hotbar ist das ein Schritt. In einen anderen Platz
  sind es drei über einen Hotbar-Platz, der danach wieder sein altes Item hat.
- **Der Planer ist reine Logik** ohne Minecraft und hat Unit-Tests: Inventar, gesehene Seiten und Preset hinein, der nächste
  Schritt heraus. Er plant nach jedem Schritt vom echten Stand aus. Eine Pause braucht deshalb keinen Merkzettel.
- **Nach jedem Schritt** prüft der Ausführer Fenster, Quelle, Ziel und leeren Cursor. Weicht etwas ab, wartet er kurz auf den
  Server und hört sonst mit einer Meldung auf. Höchstens eine Aktion je Tick, unabhängig vom Regler.
- **Seiten** öffnet er mit `/bp N` und `/ec N`, höchstens eine je Sekunde und innerhalb von `commandSpamScore`. Alle Schritte
  einer Seite laufen zusammen. Öffnet sie nicht in 5 s, ist Schluss.
- **Gesehene Seiten** merkt sich die Mod, wenn der Spieler oder sie selbst sie öffnet. Ist ein Item nirgends bekannt, sucht sie
  die Seiten einmal der Reihe nach durch.
- **Storage voll:** Das Item bleibt im Inventar. Passt dann etwas nicht mehr hinein, wird es gemeldet.

### Wann es läuft

- Erst nach der Wartezeit im Stillstand auf dem Boden, ohne Schaden in dieser Zeit und ohne offenes Fenster. So löst kurzes
  Durchlaufen durch eine Insel nichts aus. Ein neuer Profilwechsel ersetzt den wartenden.
- Reihenfolge: Loadout (`ProfilesFeature.equipLoadoutForMacro`, verallgemeinert), dann Inventar.
- **Nie** in `CATACOMBS` und `KUUDRA_ARENA`, auf fremden Inseln oder während `MacroLauncher` ein Macro laufen hat.
- **The Rift** hat ein eigenes Inventar. Dort wird nur sortiert, was da ist, das Storage bleibt zu.
- Weltwechsel, Disconnect und Account-Wechsel beenden alles. Nach dem Ankommen zählt nur der neue Profilstand.
- **Macro-Start:** `MacroLauncher` bereitet Loadout, dann Preset vor und startet danach. Derselbe Ausführer, kein zweiter Weg.

### Slot Binds

- Nur im eigenen Inventar (`InventoryScreen`), Plätze 5 bis 44, einer von beiden in der Hotbar. Shift-Klick auf einen davon
  sendet genau einen `SWAP` statt des normalen Klicks. Einstieg ist `HandledScreenClickMixin`.
- Anlegen: über einen Platz gehen, Bind-Taste drücken, Gegenstück anklicken. Noch einmal dasselbe löscht. Beim Darüberfahren
  zeigt eine Linie in der Akzentfarbe das Paar.
- Vorbild ist die gleichnamige Funktion von Odin (BSD-3-Clause). Wird Code übernommen, kommt der Copyright-Hinweis mit.

## Sicherheit

- **Slot Binds:** ein Klick, eine Aktion, die es in Vanilla gibt. Hypixel erlaubt sie nirgends ausdrücklich.
- **Presets sind Automatisierung** und damit heikler, am meisten von selbst und mit festem Abstand. la hat das so gewählt und
  kennt das Risiko. Der Regler erlaubt langsamere Pausen.
- Nie Items wegwerfen: kein `THROW`, kein Klick außerhalb des Fensters, keiner mit Item am Cursor.
- Platz 9 der Hotbar (SkyBlock-Menü) ist in Planer, Ausführer und Slot Binds gesperrt.
- Gesendet werden nur normale Inventar-Klicks und Befehle, keine selbst gebauten Pakete.

## Im Spiel zu prüfen, bevor der Storage-Teil fertig gebaut wird

- Nimmt Hypixel `SWAP` auf Backpack- und Ender-Chest-Seiten an? Falls nicht, geht es dort mit Linksklicks, dann mit Regeln für das
  Item am Cursor.
- Gehen `/bp N` und `/ec N` mit la's Rang und auf allen Inseln? Sonst der Weg über `/storage` mit `MenuWalk`.
- Titel und Aufbau der Seiten, auch gesperrte (GUI-Scanner).

## Schritte

Jeder Schritt ist ein eigener PR auf `main`, mit Tests, `CHANGELOG.md` und `RELEASE_NOTES.md`.

1. **Slot Binds:** Modul, Einstellungen, Klick, Linie, Bind-Taste, eigene Binds je Profil.
2. **Preset-Daten und Planer:** Item-Erkennung, Speicherung je Account, Planer mit Unit-Tests. Noch ohne Wirkung im Spiel.
3. **Fenster:** Liste, Plätze, Auswahl, „New from inventory", „Update from inventory"; Screenshot-Ziel.
4. **Umräumen im Inventar:** Ausführer, Fortschritt, „Load now" samt Ausnahme in `docs/developer-guide.md`. Erster Test im Spiel.
5. **Storage:** gesehene Seiten, Holen, Zurücklegen, Backpack je Preset.
6. **Von selbst:** Profilwechsel, Loadout, Stillstand, Pause, dann der Macro-Start.

Berührt werden Dateien des Menü-Umbaus (`ProfilesScreen`, `ConfigSection`, `settings/ControlsSettings.kt`); vor Schritt 1 und 3
die Reihenfolge mit dem Menü-Thread absprechen.
