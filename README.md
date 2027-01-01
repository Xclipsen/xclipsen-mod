# Xclipsen Mod

Fabric-Clientmod fuer Minecraft `26.3`.

Aktuelle Version: `1.4.5`

## Kurzuebersicht

- `Settings GUI`: ClickGUI-style Konfigurationsscreen unter `/xclipsen`, `/xclipsen config` oder `/irc config`.
- `IRC Bridge`: Discord-/IRC-Nachrichten im Minecraft-Chat, `/irc <nachricht>`, `/i <nachricht>` und temporaerer IRC-Chatmodus.
- `Anmeldung`: Die Mod meldet sich ohne Discord automatisch mit dem Minecraft-Account beim Mod-Backend an (Mojang-Session-Pruefung wie beim Server-Join, das Zugangstoken geht nur an Mojang; gejoint wird ein Hash aus der Backend-Challenge und einer eigenen Zufalls-Nonce, nie ein vom Backend gewaehlter Wert). Online-Minigames, Hideonleaf und Mob-Modelle brauchen nur das. Lehnt das Backend die Anmeldung spaeter ab oder wurde der Account umbenannt, meldet sich die Mod selbst neu an. Den IRC-Chat gibt es weiter nur mit Discord-Link (`/link username:<ign>` im Discord); danach ist in Minecraft nichts mehr noetig. Backends ohne Minecraft-Anmeldung (HTTP 404) fragt die Mod nur alle 30 Minuten erneut; dort bleibt `/link` im Discord plus `/xclipsen link CODE`.
- `Hypixel Co-op Relay`: Hypixel-Co-op-Chat automatisch ins Backend weiterleiten, wenn die Bridge aktiv und der Account gelinkt ist.
- `Image Preview`: Discord-/Chat-Bildlinks als Hover-Preview im Chat anzeigen, inklusive Shift-Grossansicht.
- `Hideonleaf Helper`: Shulker Glow, Projektil-Glow, Tracer-Linie, Lost-Fight-Alert und konfigurierbarer Alert-Sound.
- `Sven Solver`: Im eigenen Sven-Packmaster-Kampf (Stufe I bis V, überall) den Wolf markieren, den man schlagen soll. Stufe I bis IV: den Boss, bei drei oder vier Alpha Pups zuerst den gefährlichsten Pup, bis nur noch zwei leben. Stufe V: den Alpha Chief, zu dem der Boss schwebt oder in dem er unsichtbar steckt, sonst den Boss; ist der Mod nicht sicher, markiert er nichts. Glow-Umrandung, Box und Tracer einzeln schaltbar; `Only Target Glows` blendet Hypixels Leuchten der anderen Wölfe aus, `Write Fight Log` schreibt je Kampf eine Datei nach `config/Xclipsen/sven-log`.
- `Safari ESP`: Separate Floor-Drop-, Duplico- und Hideyho-Module mit gemeinsamem Box-/Tracer- oder X-Ray-Glow-Modus.
- `Custom ESP`: Eigene ESP-Regeln fuer Hypixel-Mobs, Namen, Mobs, Spieler, Items, Bloecke, Displays und Skins (NPC-/Mob-Skins aus der Naehe mit Kopf-Vorschau waehlen); Regeln durchsuchen, per Drag & Drop sortieren und in an- und abschaltbare Kategorien einordnen, Inseln im Inselfilter per Tippen auswaehlen.
- `Visitor Helper`: Freigeschaltete Garden-Visitors im Logbuch abhaken und fehlende NPCs auf ihren SkyBlock-Inseln mit ESP und Tracern finden.
- `Pest Timer`: Im eigenen Garden kurz vor dem naechsten moeglichen Pest-Spawn einen Ping spielen, mit eigenem Pest-Cooldown (130-300 s, mit Finnegan-Schalter 70-240 s) oder dem Cooldown aus dem Pests-Tab-Widget optionaler Wiederholung, bis das Loadouts-Menue geoeffnet wird, und einer HUD-Anzeige fuer letzten Spawn, Cooldown und Durchschnitt; dazu ein grosser PEST-SWAP-Titel mit Sekunden-Countdown und beim Spawn ein PESTS!-Titel mit Anzahl und Plot samt Sound.
- `Dailies`: SkyBlock-Dailies und Cooldown-Aufgaben unter `/xclipsen dailies` verfolgen. Alle Aufgaben sind zuerst aus und werden per Suche aktiviert. Die Uebersicht listet die Aufgaben nach Insel-Gruppen; ein Klick zeigt die Einstellungen der Aufgabe, Haken oder Doppelklick hakt ab, Rechtsklick oeffnet ein Menue. Zeiten werden als `1h 41m`, `101m`, `1:41` oder `2d` eingetippt. Commissions, Fetchur, Puzzler, Fraktions-Quests, Superpairs, Starlyn-Contests, Pest Traps und Honeyhives (immer die am laengsten dauernde Hive) werden automatisch erkannt. Honey Trees melden sich nur, wenn sich Einschmieren fuer den laufenden Starlyn-Contest lohnt: alle Baeume frei, genug Restzeit und das Ziel (Standard Uncommon) noch nicht erreicht. Aufgabenansicht und HUD schaetzen den naechsten gebuendelten Trip und fuer welchen Contest er zaehlt. Dazu kommen optionale Ready-Erinnerungen und ein HUD.
- `Auto Set Spawn`: Im eigenen Garden vor Befehlen wie `/warp hub`, `/hub`, `/is`, `/visit` oder `/lobby` erst `/setspawn` senden und den Befehl nach Hypixels Antwort ausfuehren; bei einer angekuendigten Server-Restart den Spawn sofort und kurz vor der Evakuierung (Sidebar-Countdown) noch einmal setzen, damit `/warp garden` dorthin zurueckfuehrt.
- `Mining Spread`: Auf allen Mining-Inseln (Dwarven Mines mit Glacite Tunnels, Mineshafts, Crystal Hollows, Gold Mine, Deep Caverns) aufzeichnen, welche Nachbarbloecke Mining Spread mit abbaut (JSONL-Log unter `config/Xclipsen/mining-spread/`), den letzten Spread kurz markieren aus der erkannten Spread-Regel die wahrscheinlichsten Nachbarbloecke um das Fadenkreuz einfaerben und optional den naechsten besten Block samt Folgeblock empfehlen.
- `Commissions`: Auf den Mining-Inseln eine HUD-Liste der Commissions mit Prozent und fehlenden Mithril-/Titanium-Bloecken, Highlights (Umrandung oder nur sichtbare Seiten) fuer die benoetigten Bloecke, Titanium-Cluster-Ziele fuer den Next Block Advisor und optionales Auto-Claim im /commissions-Menue.
- `Auto Miner`: Auf den Mining-Inseln (ausser in Glacite Mineshafts) vom Standplatz aus (auf Mithril schleichend die Ader entlang) die gewaehlten Bloecke abbauen (Mehrfachauswahl Mithril, Titanium, Umber, Tungsten, Glacite, Gemstones, Obsidian, Erze sowie eigene Block-IDs), Modus Best (Powder pro Sekunde) oder Fastest mit Variation, menschlicher Kamerafuehrung und Mining-Speed-Uebertrag auf den naechsten Block; Pickaxe Ability (Pickobulus gezielt), Mithril-Gourmand-Modus mit Tasty-Mithril-Zaehler und Don-Expresso-Alarm, Mineshaft-Jagd mit lautem Alarm beim Portal, gemeinsame Failsafes (Spieler in der Naehe stoppt sofort), Status-HUD. Start ueber den Macro Launcher, eine eigene Taste oder `/xclipsen miner start`.
- `CH Scanner`: In den Crystal Hollows die geladenen Chunks nach Strukturen absuchen (pro Tick etwa eine Millisekunde, Bobby-Cache-Chunks ausgenommen) und Funde mit Box durch Waende, Label mit Entfernung, Chatzeile mit Koordinaten und Titel markieren: Kristall-Orte (King, Queen, City, Temple, Bal und die Mines of Divan mit der Hoehe der untersten Goldschicht und dem Anteil durchgegrabener Hardstone-Schicht unter dem Goldfeld), Mob-/NPC-Spots (Corleone, Key Guardian, Xalx, Pete, Odawa), Fairy Grottos und Golden-Dragon-Nest mit Eiern sowie Worm Fishing, jede Gruppe einzeln schaltbar; `/xclipsen chscanner list` listet die Funde.
- `Divan Treasure Macro`: In den Crystal Hollows (mit CH Scanner) per Etherwarp und Laufen in die Mines of Divan, den Schatz des Metal Detectors aus der `TREASURE`-Entfernung eingrenzen, hinwarpen und die Truhe oeffnen, immer wieder; mit allen vier Scavenged-Tools die Keeper besuchen, sie per `/bp` in Rucksaecke legen oder stoppen. Failsafes mit Alarm, Max Runtime, Start ueber den Macro Launcher oder `/xclipsen divan start|stop`; Treasure Display markiert den geloesten Spot auch ohne Makro.
- `Experimentation`: Auto Experiments nach Taunahi-Vorbild auf der eigenen Private Island: Chronomatron-, Ultrasequencer- und Superpairs-Solver sowie ein Tisch-Macro (`/xclipsen experiments start`) mit optionalem Guardian-Pet und Bonus Charges.
- `Mob Killing`: Auf fast allen Inseln die Mobs einer eigenen Liste toeten (`/xclipsen mobkilling`): nach Name oder, bei Mobs ohne Namensschild, nach Typ und Ruestung, mit Prioritaet und eigenem Waffen-Slot je Mob, aus den Mobs in der Naehe gewaehlt oder aus den Vorlagen Hub Ghouls, Zombie Slayer, Rift Vampires, Rift Cruxes und Puff. Der Bot laeuft und warpt zum Mob, den er zuerst erreicht (wer angreift, kommt zuerst), trifft One-Hit-Mobs im Vorbeilaufen, haelt andere am Rand der Reichweite, laesst Mobs anderer Spieler in Ruhe und heilt sich mit einem Item. Auf Wunsch macht er dabei Revenant-Horror-Quests (Vorlage Zombie Slayer): eigener Boss und eigene Minibosse zuerst, die naechste Quest per Anruf bei Maddox. Failsafes mit Alarm, im Rift stilles Ende mit der Rift Time, optionale Pausen, HUD mit Kills und Beute. Start ueber den Macro Launcher, eine eigene Taste oder `/xclipsen mobkilling start`.
- `Auto Fairy Souls`: Auf der aktuellen Insel oder mit `All Islands` auf allen Inseln nacheinander (jede einzeln abschaltbar) zu den Fairy Souls laufen und warpen, die dem gespielten SkyBlock-Profil noch fehlen, und sie anklicken; nach allen Inseln tauscht der Bot sie bei Tia the Fairy im Hub ein. Ohne freigeschalteten `/warp` geht er durch die Portale zwischen den Inseln; wohin beides nicht fuehrt, nennt er und laesst es aus. Was fehlt, kommt aus dem Fairy Souls Guide (`/quests`), den eigenen Funden und einmalig aus den Dateien von SkyHanni und Skyblocker; schon gefundene Souls laesst der Bot aus. Er nimmt eine kurze Runde, auch per `/warp`, kaempft und heilt nicht und macht nach einem Tod oder einem angekuendigten Server-Neustart dort weiter, wo er war (Tode kosten Coins aus der Purse, die Bank ist sicher). Was nicht geht, laesst er mit Grund aus und markiert es danach mit einer Box. Failsafes mit Alarm, optionale Pausen, HUD mit Stand der Insel. Nur Souls mit festem Platz (277 von 295), zu den anderen 18 gibt es am Ende Hinweise im Chat. Start ueber den Macro Launcher, eine eigene Taste oder `/xclipsen fairysouls start`.
- `Macro Launcher`: Mit `B` (in den Minecraft-Steuerungseinstellungen aenderbar) oder `/xclipsen macros` auf SkyBlock das Fenster mit allen Makros oeffnen (auch der Tab `Macros` im Menue): eine Karte je Makro mit dem letzten Lauf (Zeit, Ergebnis und, wo das Makro ihn misst, Profit), Profil, Loadout und Einstellungen, zuerst die, die auf der aktuellen Insel laufen. Ein Klick startet ein Makro; ein ausgeschaltetes laesst sich dort einschalten, und wer gerade nicht starten kann, nennt den Grund. Ein Makro, das durch das Fenster angehalten wurde, steht mit seiner Laufzeit oben und laeuft mit `Continue` weiter. Die letzten 200 Laeufe je Minecraft-Account stehen in `config/Xclipsen/runs`. Kein Start (Launcher, Taste oder Befehl) laeuft, solange ein anderes Makro laeuft. Wie jeder offene Screen stoppt er das Hideonleaf Macro, ausser auf dessen Reise nach Galatea. In den Einstellungen von Auto Experiments und Hideonleaf Macro waehlen `Profile on Start` und `Loadout on Start` ein Profiles-Profil und einen Loadout (Seite 1): Bei jedem Start wird zuerst der Loadout ueber `/loadouts` angelegt, dann startet das Makro und das Profil wird aktiv; scheitert der Loadout, startet das Makro nicht, das Profil bleibt wie es war, und der Chat nennt den Grund. Das Profil bleibt nach dem Stopp aktiv, und solange das Makro laeuft, wechselt der Insel-Auto-Swap von Profiles nicht.
- `Profiles`: Befehls- und Loadout-Keybind-Sets in einem Screen unter `/xclipsen profiles` verwalten; Tasten per Klick und Tastendruck setzen, doppelte Tasten und Befehle sind erlaubt; Profile per Doppelklick aktivieren oder beim Betreten ausgewaehlter Inseln automatisch wechseln.
- `Shard Tracker`: Hideonleaf-Shards und Drops tracken, Session/Total-HUD anzeigen, Profit pro Stunde berechnen und Bazaar-Preise vom Backend aktualisieren.
- `Hideonleaf Macro Profit HUD`: Solange das Hideonleaf-Macro laeuft (und 2 Minuten nach dem Stopp auf Galatea), zeigt ein farbiges HUD Shards, Profit (Live-Bazaar-Preis, Instant Sell oder Sell Offer), Kills, Shards pro Kill, Hunting XP, Hits und Laufzeit, jeweils pro Stunde nur ueber die Laufzeit des Macros. Ersetzt dabei das Shard-Tracker-HUD; Lifetime-Summen pro Account im Mod-Backend (`/api/trackers/hideonleaf-profit`, auf allen Geraeten gleich; lokal nur als Cache in `config/Xclipsen/trackers/`). Schalter `Profit HUD` und `Sell Offer Prices` im Display-Bereich des Hideonleaf-Macro-Moduls.
- `HUD Editor`: HUD-Elemente verschieben, skalieren und zuruecksetzen ueber `/xclipsen hud` oder `/irc hud`.
- `Time Changer`: clientseitige Zeit-Presets wie Day, Noon, Sunset, Night, Midnight, Sunrise und Real Time.
- `Sound Manager`: Jeden Sound des Spiels von 0 bis 200 % einstellen, einzeln, als Gruppe (alle Enderman-Sounds) oder nur bei einer bestimmten Tonhoehe. `/xclipsen sounds` oeffnet die Liste mit den zuletzt gehoerten Sounds; gilt ueberall und auch fuer die Alarme der Mod.
- `Particle Manager`: Von jedem Partikel 0 bis 200 % anzeigen, einzeln oder als Gruppe (Feuer und Rauch, Kampf, Magie), dazu zwei Eintraege fuer Blocksplitter beim Schlagen und beim Abbauen. `/xclipsen particles` oeffnet die Liste mit den zuletzt gesehenen Partikeln; der Lagerfeuerrauch aus Foraging Cleanup ist jetzt hier.
- Sound- und Partikel-Sets: Mit dem Knopf `Set` in beiden Managern lassen sich benannte Sets anlegen (z. B. fuer Dungeons). Ein Set speichert nur, was von `Default` abweicht, und gilt, solange ein Profil aktiv ist, das es unter `Sounds and particles` ausgewaehlt hat.
- `Minigames`: Minigame Hub unter `/xclipsen game` mit neun Versus-Spielen (Tic-Tac-Toe, Connect Four, Ultimate Tic-Tac-Toe, Reversi, Checkers, Battleship, Dots and Boxes, Rock Paper Scissors, Memory) gegen den Computer (Easy, Normal, Hard) oder online per Einladung oder Lobby-Code ueber Servergrenzen hinweg, dazu drei Solo-Spiele (Minesweeper, 2048, Snake) mit Bestwerten pro Account. Online-Matches laufen autoritativ ueber das Mod-Backend (`/api/minigames/v2`) mit Statistiken und Elo; es werden keine Pakete an den Minecraft-Server gesendet. HUD-Zeile `minigame_match` fuer ein laufendes Online-Match.

## Commands

- `/xclipsen` - Settings oeffnen.
- `/xclipsen hud` - HUD-Editor oeffnen.
- `/xclipsen sounds` - Sound Manager mit den zuletzt gehoerten Sounds oeffnen.
- `/xclipsen particles` - Particle Manager mit den zuletzt gesehenen Partikeln oeffnen.
- `/xclipsen macros` - Macro Launcher oeffnen (wie die Taste `B`).
- `/xclipsen mineshaftautowarp warp` - Mineshaft AutoWarp trotzdem warpen lassen, wenn ein Partymitglied gerade einen eigenen Mineshaft hat (wie der Klick auf `[Warp anyway]`).
- `/xclipsen dev macros status` - Zustand des Macro Launchers und aller Makros anzeigen (Dev-Modus erforderlich).
- `/xclipsen experiments start|stop|toggle` - Auto-Experiments-Macro am Experimentation Table starten oder stoppen (Escape stoppt ebenfalls).
- `/xclipsen miner start|stop` - Auto Miner starten oder stoppen (wie der Macro Launcher).
- `/xclipsen dev miner status` - Zustand des Auto Miners anzeigen; `/xclipsen dev miner failsafe status` die Failsafes, `/xclipsen dev miner line show|off|status` die geplante Standlinie der Mithril-Ader im Fadenkreuz, `/xclipsen dev miner debug on|off` das Dig-Log (Dev-Modus erforderlich).
- `/xclipsen mobkilling` - Mob-Liste von Mob Killing oeffnen; `/xclipsen mobkilling start|stop` startet oder stoppt den Bot.
- `/xclipsen dev mobkilling status` - Zustand von Mob Killing anzeigen (Dev-Modus erforderlich).
- `/xclipsen fairysouls start|stop` - Auto Fairy Souls starten oder stoppen (wie der Macro Launcher).
- `/path <npc>` oder `/xclipsen path <npc>` - Zu einem NPC laufen und warpen, auch auf eine andere Insel, und vor ihm stehen bleiben (ohne ihn anzuklicken); kennt gut 600 NPCs, Tab schlaegt Namen vor. `/path stop`, eigene Bewegungstasten oder ein Screen beenden den Weg. Rift-NPCs nur, solange man im Rift ist.
- `/xclipsen dev fairysouls status` - Gefundene Fairy Souls je Insel und Zustand von Auto Fairy Souls anzeigen (Dev-Modus erforderlich).
- `/xclipsen miningspread stats` - Auswertung der aufgezeichneten Mining-Spread-Breaks anzeigen (Anzahl, Durchschnitt, Lage der Treffer, haeufigste Offsets).
- `/xclipsen miningspread reset confirm` - Gelerntes Mining-Spread-Modell loeschen; die Log-Dateien bleiben.
- `/xclipsen visitors` - Visitor-Fortschritt und Hinweise zum Logbuch-Abgleich anzeigen.
- `/xclipsen dev visitors status` - Visitor-Erkennung diagnostizieren (Dev-Modus erforderlich).
- `/xclipsen dailies` - Dailies-Uebersicht oeffnen.
- `/xclipsen changelog` - Release Notes der laufenden Version im Chat anzeigen (kommen sonst einmal pro Verbindung beim SkyBlock-Join; abschaltbar unter System › Status › Release Notes on Join).
- `/xclipsen dev releasenotes status` - Release-Notes-Anzeige diagnostizieren: Version, Abschnitt, Join-Zustand (Dev-Modus erforderlich).
- `/xclipsen dev dailies status` - Dailies-Erkennung diagnostizieren (Dev-Modus erforderlich).
- `/xclipsen dev guirecord start|stop|status` - GUI-Aufnahme starten/stoppen: speichert jede Slot-Aenderung, jeden Klick (Spieler oder Mod), Chat und Feature-Notizen menueuebergreifend als JSON unter `config/Xclipsen/gui-scans/` (Dev-Modus und GUI Scanner erforderlich; alternativ der `Record`-Button neben `Scan GUI`).
- `/xclipsen dev pesttimer status` - Pest-Timer-Zustand diagnostizieren (Dev-Modus erforderlich).
- `/xclipsen dev sven status` - Sven-Solver-Erkennung anzeigen: Boss, Stufe, Wölfe, Punkte und Ziel (Dev-Modus erforderlich).
- `/xclipsen dev [on|off|status]` - Dev-Modus umschalten oder Status anzeigen: an nutzt das Mod-Test-Backend `https://api.test.xclipsen.de` statt Produktion.
- `/irc <nachricht>` oder `/i <nachricht>` - Nachricht ans Backend senden.
- `/irc on|off|status|reload` - Bridge lokal steuern und Status anzeigen.
- Linkcodes werden nicht in den IRC-Chat gesendet: Nachrichten, die wie ein Linkcode aussehen (`link CODE` bzw. `link: CODE`, auch mitten in einer Nachricht, oder ein einzelner 22-Zeichen-Code), blockt die Mod lokal bei `/irc`, `/i`, im IRC-Chatmodus und beim Co-op-Relay und verweist auf `/xclipsen link <code>`.
- `/xclipsen login` - Anmeldung beim Mod-Backend sofort (erneut) versuchen; laeuft sonst automatisch. Meldet dabei alle anderen Installationen dieses Accounts ab; sie melden sich selbst neu an.
- `/xclipsen link` - Anmeldestatus und Discord-Link anzeigen; `/xclipsen link CODE` verbindet weiterhin per Bot-Linkcode (optional).
- `/xclipsen shulkerglow on|off|toggle` - Shulker Glow schnell umschalten.
- `/xclipsen tracker shard [status|toggle|on|off]` - Shard-Tracker anzeigen und steuern.
- `/xclipsen tracker shard reset session|total confirm` - Shard-Daten nach ausdruecklicher Bestaetigung zuruecksetzen.
- `/xclipsen tracker macro reset confirm` - Session des Hideonleaf-Macro-Profit-HUDs zuruecksetzen (Lifetime bleibt).
- `/xclipsen tracker macro reset lifetime confirm` - Lifetime des Hideonleaf-Macro-Profit-HUDs zuruecksetzen, auch im Backend (alle Geraete).
- `/xclipsen tracker experiments reset [lifetime] confirm` - Session bzw. Lifetime des Experiments-Profit-Trackers zuruecksetzen; die Lifetime liegt im Mod-Backend (`/api/trackers/experiments`).
- `/xclipsen dev macroprofit status` - Zaehler, Laufzeit und Preisquelle des Macro-Profit-HUDs anzeigen (Dev-Modus erforderlich).
- `/xclipsen game` - Minigame Hub oder laufendes Match oeffnen.
- `/xclipsen game <spiel>` - Minigame Hub mit ausgewaehltem Spiel oeffnen (z. B. `connectfour`, `2048`).
- `/xclipsen game invite <spieler> <spiel>` - Spieler zu einem Online-Match einladen (Einladung gilt 60 Sekunden).
- `/xclipsen game accept|deny <inviteId>` - Einladung annehmen oder ablehnen; im Chat auch per `[Accept]`/`[Deny]`.
- `/xclipsen game join <code>` - Lobby mit 6-stelligem Code beitreten.
- `/xclipsen game leave [confirm]` - Laufendes Match aufgeben (der Gegner gewinnt); ein Online-Match erst nach Warnung mit `confirm`.
- `/xclipsen game stats [spieler]` - Online-Statistiken (Siege, Niederlagen, Remis, Elo) anzeigen.
- `/xclipsen dev minigame status` - Minigame-Verbindung diagnostizieren (Dev-Modus erforderlich).

## Einrichtung

1. Den Loader `xclipsen-mod-X.Y.Z.jar` aus dem neuesten GitHub-Release (oder `loader/build/libs/`
   nach `./gradlew jar`) zusammen mit Fabric API und Fabric Language Kotlin in den `mods/`-Ordner legen.
2. Minecraft mit Fabric starten. Der Loader laedt die eigentliche Mod (Core) beim Start aus dem
   Mod-Backend, prueft ihre Signatur und startet sie ohne Extra-Neustart.
3. Den Update-Kanal (`stable`, `dev`, `privat`) waehlt man in der ClickGUI unter `System` > `Status`;
   er wirkt ab dem naechsten Start. Details: `docs/loader-plan.md`.
4. `/xclipsen` oeffnen und die gewuenschten Module aktivieren.
5. Optional `config/Xclipsen/config.json` bearbeiten oder `/irc reload` zum Neuladen ausfuehren.

Alle Einstellungen liegen in `config/Xclipsen/config.json` und gelten fuer jeden Minecraft-Account.
Nur accountgebundener Fortschritt (Visitor-Logbuch, angesprochene NPCs, Slayer-RNG-Meter, erledigte Dailies, Minigame-Ergebnisse
gegen den Computer, Solo-Bestwerte und letzte Gegner, letzter Hypixel-Status, verknuepfter Discord-Name) liegt pro Profil-UUID
unter `config/Xclipsen/players/<uuid>.json`.
Unter `config/Xclipsen/backups/` liegen taegliche Sicherungen der letzten sieben Tage, die Dateien vor der
Umstellung auf geteilte Einstellungen (`pre-shared-config`) und unlesbare Dateien (`unreadable-*`).

`./gradlew jar` baut die Core-Mod (`build/libs/xclipsen-mod-core-X.Y.Z-dev.jar`) und den Loader
(`loader/build/libs/xclipsen-mod-X.Y.Z.jar`) und laedt die Core-Mod danach signiert in den Kanal
`privat` hoch, sofern auf dem Rechner Signaturschluessel und Upload-Token liegen
(`~/.config/xclipsen-release/`, nur lab, ionos und netcup). Der Upload geht direkt an das Backend auf ionos
(dort lokal, sonst per SSH-Tunnel). `-PskipUpload` ueberspringt den Upload. Fehlt dem ausgecheckten Commit
etwas aus dem aktuellen `origin/main`, bricht der Upload ab.

## Visitor Helper

Unter `Garden` das Modul `Visitor Helper` aktivieren und danach alle Seiten von `Visitor's Logbook`
oeffnen. Die sichtbaren Eintraege werden automatisch gelesen; `✔` bedeutet freigeschaltet,
`✘` bedeutet noch gesperrt und `?` bedeutet noch unbekannt. Auch freigeschaltete Visitors mit
null bisherigen Besuchen werden abgehakt. Der Fortschritt wird pro Minecraft-Profil-UUID gespeichert.

In den Einstellungen des Moduls lassen sich ESP, Tracer, nur der naechste Tracer, Logbuch-Haken und die Anzeige
noch ungelesener Visitors getrennt einstellen. Ungelesene Eintraege werden standardmaessig
nicht als fehlend behandelt. Bekannte feste NPC-Positionen werden auch ausserhalb der geladenen
Sichtweite angezeigt; NPCs mit variablen Positionen in den Crystal Hollows brauchen eine geladene
Erkennung. NPCs ohne verlaessliche Insel-/Positionsdaten lassen sich nur vor Ort erkennen.
Ein Links- oder Rechtsklick auf einen erkannten Visitor-NPC entfernt dessen ESP und Tracer sofort.
Angesprochene NPCs werden pro Minecraft-Profil-UUID gespeichert und bleiben nach Inselwechseln
oder Neustarts ausgeblendet. Freigeschaltete Logbuch-Eintraege werden ebenfalls ausgeblendet.
Weitere Freischaltanforderungen bleiben im Logbuch sichtbar; ein Klick allein zaehlt nicht als
vollstaendige Freischaltung. Zeigt das Logbuch noch eine unerfuellte `Talk to`-Anforderung,
wird die Markierung beim erneuten Einlesen wieder angezeigt, damit ein nicht gezaehltes Gespraech
wiederholt werden kann.

Die gebuendelten NPC-Daten stammen aus [SkyHanni-REPO](https://github.com/hannibal002/SkyHanni-REPO/blob/0c31cc286f653605bf12f423beb90424eeee31cd/constants/Garden.json).
Die MIT-Lizenz und Herkunft sind im JAR enthalten. Zur Fehlersuche kann der `GUI Scanner` unter
`System` mit aktiviertem Dev-Modus das offene Logbuch ueber `Scan GUI` nach
`config/Xclipsen/gui-scans/` exportieren.

## Backend- und IRC-Modus

Der Fabric-Clientmod nutzt zwei getrennte Server:

- Mod-Feature-Backend: standardmaessig `https://api.xclipsen.de`, per Dev-Modus auf das Test-Backend umschaltbar
- IRC-Server: im IRC-Bridge-Modul konfigurierbar, z. B. dein Xclipsen-Bot-Bridge-Server

Mod-Backend-Zugangsdaten werden getrennt unter `config/Xclipsen/credentials.json` gespeichert und
sind an Backend-Ursprung und Minecraft-Profil-UUID gebunden. Der IRC-Bearer-Token wird dafuer nicht verwendet.

1. In `config/Xclipsen/config.json` setzen:
   - `ircServerBaseUrl = "https://DEIN-BOT-SERVER"` (HTTP ist nur fuer `localhost`, `127.0.0.0/8` und `::1` erlaubt)
   - `backendAuthToken = "dein-irc-shared-secret"` (wird ausschließlich für den IRC-Server verwendet)
2. Ebenfalls in `config/Xclipsen/config.json`:
   - `ircBridgeEnabled = true`
3. Im Bot-Projekt `.env` setzen:
   - `IRC_BRIDGE_ENABLED=true`
   - `IRC_BRIDGE_HOST=0.0.0.0`
   - `IRC_BRIDGE_PORT=8765`
   - `IRC_BRIDGE_AUTH_TOKEN=dein-shared-secret`
   - `IRC_BRIDGE_CHANNEL_ID=dein-discord-kanal`
4. Den bestehenden Bot starten. Der Bot stellt nur den IRC-Server bereit.
5. Das standalone Backend aus `xclipsen-mod-backend` separat starten und `api.xclipsen.de` darauf zeigen lassen.

Mit `/xclipsen dev` kann zwischen dem Produktionsbackend und dem Test-Backend auf netcup unter
`https://api.test.xclipsen.de` (`devBackendBaseUrl`) umgeschaltet werden; Logins, Tracker und Debug-Uploads landen
dann dort. Der Zustand wird in `config/Xclipsen/config.json` gespeichert und gilt fuer alle Mod-Features inklusive
Minigames, nicht aber fuer IRC oder Update-Checks. Ein eigenes Dev-Backend (z. B. lokal) laesst sich in
`devBackendBaseUrl` eintragen; der alte Standard `http://127.0.0.1:8765` wird einmalig auf das Test-Backend umgestellt.

## Discord-Bot

Der Bot braucht mindestens:

- `View Channels`
- `Send Messages`
- `Read Message History`

Und in den Bot-Einstellungen muss `MESSAGE CONTENT INTENT` aktiviert sein, damit Discord-Nachrichten zurueck nach Minecraft gespiegelt werden.
