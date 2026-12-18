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
- `Safari ESP`: Separate Floor-Drop-, Duplico- und Hideyho-Module mit gemeinsamem Box-/Tracer- oder X-Ray-Glow-Modus.
- `Custom ESP`: Eigene ESP-Regeln fuer Hypixel-Mobs, Namen, Mobs, Spieler, Items, Bloecke, Displays und Skins (NPC-/Mob-Skins aus der Naehe mit Kopf-Vorschau waehlen); Regeln durchsuchen, per Drag & Drop sortieren und in an- und abschaltbare Kategorien einordnen, Inseln im Inselfilter per Tippen auswaehlen.
- `Visitor Helper`: Freigeschaltete Garden-Visitors im Logbuch abhaken und fehlende NPCs auf ihren SkyBlock-Inseln mit ESP und Tracern finden.
- `Pest Timer`: Im eigenen Garden kurz vor dem naechsten moeglichen Pest-Spawn einen Ping spielen, mit eigenem Pest-Cooldown (130-300 s, mit Finnegan-Schalter 70-240 s) oder dem Cooldown aus dem Pests-Tab-Widget optionaler Wiederholung, bis das Loadouts-Menue geoeffnet wird, und einer HUD-Anzeige fuer letzten Spawn, Cooldown und Durchschnitt; dazu ein grosser PEST-SWAP-Titel mit Sekunden-Countdown und beim Spawn ein PESTS!-Titel mit Anzahl und Plot samt Sound.
- `Dailies`: SkyBlock-Dailies und Cooldown-Aufgaben unter `/xclipsen dailies` verfolgen. Alle Aufgaben sind zuerst aus und werden per Suche aktiviert. Die Uebersicht listet die Aufgaben nach Insel-Gruppen; ein Klick zeigt die Einstellungen der Aufgabe, Haken oder Doppelklick hakt ab, Rechtsklick oeffnet ein Menue. Zeiten werden als `1h 41m`, `101m`, `1:41` oder `2d` eingetippt. Commissions, Fetchur, Puzzler, Fraktions-Quests, Superpairs, Starlyn-Contests, Pest Traps und Honeyhives (immer die am laengsten dauernde Hive) werden automatisch erkannt. Honey Trees melden sich nur, wenn sich Einschmieren fuer den laufenden Starlyn-Contest lohnt: alle Baeume frei, genug Restzeit und das Ziel (Standard Uncommon) noch nicht erreicht. Aufgabenansicht und HUD schaetzen den naechsten gebuendelten Trip und fuer welchen Contest er zaehlt. Dazu kommen optionale Ready-Erinnerungen und ein HUD.
- `Auto Set Spawn`: Im eigenen Garden vor Befehlen wie `/warp hub`, `/hub`, `/is`, `/visit` oder `/lobby` erst `/setspawn` senden und den Befehl nach Hypixels Antwort ausfuehren; bei einer angekuendigten Server-Restart den Spawn sofort und kurz vor der Evakuierung (Sidebar-Countdown) noch einmal setzen, damit `/warp garden` dorthin zurueckfuehrt.
- `Mining Spread`: Auf allen Mining-Inseln (Dwarven Mines mit Glacite Tunnels, Mineshafts, Crystal Hollows, Gold Mine, Deep Caverns) aufzeichnen, welche Nachbarbloecke Mining Spread mit abbaut (JSONL-Log unter `config/Xclipsen/mining-spread/`), den letzten Spread kurz markieren aus der erkannten Spread-Regel die wahrscheinlichsten Nachbarbloecke um das Fadenkreuz einfaerben und optional den naechsten besten Block samt Folgeblock empfehlen.
- `Commissions`: Auf den Mining-Inseln eine HUD-Liste der Commissions mit Prozent und fehlenden Mithril-/Titanium-Bloecken, Highlights (Umrandung oder nur sichtbare Seiten) fuer die benoetigten Bloecke, Titanium-Cluster-Ziele fuer den Next Block Advisor und optionales Auto-Claim im /commissions-Menue.
- `Experimentation`: Auto Experiments nach Taunahi-Vorbild auf der eigenen Private Island: Chronomatron-, Ultrasequencer- und Superpairs-Solver sowie ein Tisch-Macro (`/xclipsen experiments start`) mit optionalem Guardian-Pet und Bonus Charges.
- `Profiles`: Befehls- und Loadout-Keybind-Sets in einem Screen unter `/xclipsen profiles` verwalten; Tasten per Klick und Tastendruck setzen, doppelte Tasten und Befehle sind erlaubt; Profile per Doppelklick aktivieren oder beim Betreten ausgewaehlter Inseln automatisch wechseln.
- `Shard Tracker`: Hideonleaf-Shards und Drops tracken, Session/Total-HUD anzeigen, Profit pro Stunde berechnen und Bazaar-Preise vom Backend aktualisieren.
- `Hideonleaf Macro Profit HUD`: Solange das Hideonleaf-Macro laeuft (und 2 Minuten nach dem Stopp auf Galatea), zeigt ein farbiges HUD Shards, Profit (Live-Bazaar-Preis, Instant Sell oder Sell Offer), Kills, Shards pro Kill, Hunting XP, Hits und Laufzeit, jeweils pro Stunde nur ueber die Laufzeit des Macros. Ersetzt dabei das Shard-Tracker-HUD; Lifetime-Summen pro Account im Mod-Backend (`/api/trackers/hideonleaf-profit`, auf allen Geraeten gleich; lokal nur als Cache in `config/Xclipsen/trackers/`). Schalter `Profit HUD` und `Sell Offer Prices` im Display-Bereich des Hideonleaf-Macro-Moduls.
- `Spot Farming`: Bot, der Mobs in selbst markierten Spots auf jeder Insel farmt. Ein Spot hat bis zu 8 Boxen; sie werden im Editor (`Open editor` in den Modul-Einstellungen) per Freecam aufgezogen oder mit `/xclipsen spotfarm pos1|pos2` gesetzt. Mob-Regeln matchen Name, Typ, Ruestung oder Hypixel-Gruppe, lassen sich aus Custom ESP uebernehmen und gibt es als Vorlagen fuer die Hub-Ghouls (`Hub Graveyard Ghouls`, `Hub Crypt` mit fertigem Spot). Wege laufen ueber die gemeinsame Pfadsuche, auf Wunsch mit AOTV-/Etherwarp-Abkuerzungen (`Teleport Shortcuts` ab `Teleport From`, mit Mana-Reserve); Zielen und Klicken sind menschenaehnlich (CPS-Bereich, Look Speed, Variation), dazu zufaellige Pausen. Mobs, die an einem Treffer sterben, trifft der Bot im Vorbeilaufen und dreht sich sofort zum naechsten; Mobs, die den ersten Treffer ueberleben (z. B. Golden Ghoul), haelt er am Rand der Reichweite (pro Regel automatisch erkannt). Kills durch Cleave neben dem Ziel zaehlen mit. Ohne Ziel laeuft er zwischen den Stellen, an denen zuletzt Mobs erschienen oder starben (`Patrol When Idle`, an; aus = stehen und warten; hiess frueher `Look Around`). Steht der Bot auf einer anderen Insel oder wird er weggeschickt, warpt er zur Insel des Spots zurueck (`Auto Warp to Spot Island`, an); stehen zu viele Spieler zu lange im Spot, wechselt er die Lobby (`Lobby Hop When Crowded`, aus; auf dem Hub ueber `/warp home`). Failsafes stoppen den Bot bei fremden Teleports oder Drehungen, einem Waffenwechsel, vollem Inventar, einem Server-Menue, dem Tod, einem Kick oder einem Spieler in der Naehe, wahlweise mit Alert-Sound; dazu ein normaler Stopp nach Max Runtime oder Kill-Limit. Das Profit-HUD zeigt Kills pro Mob, Coins, Drops und Profit pro Stunde; Summen pro Account in `config/Xclipsen/loot/<uuid>.spotfarm.json`. `Show Area, Target, Path` zeichnet Boxen, Ziel und Route. Am Ende des Tabs `Combat` laesst sich einstellen, dass der Bot Revenant-Horror-Quests farmt (`Revenant Slayer`, aus; `Quest Tier` I-V fuer eine neue Quest): den eigenen Boss (erkannt am Namensschild `<Name>'s SLAYER BOSS`) und eigene Minibosse kaempft er zuerst und verfolgt sie bis 64 Bloecke vom Spot, fremde Bosse und Minibosse ruehrt er nie an; beim T5-Boss weicht er TNT-Kreisen und Thermonuclear aus. Danach wartet er auf Auto-Slayer oder startet die naechste Quest selbst ueber `/call maddox` (sonst `/call slayer`), den `[OPEN MENU]`-Link und Maddox' Menues mit dem Tier der gerade beendeten Quest (dafuer werden Abiphone, Maddox-Kontakt und Cookie Buff gebraucht). `Miniboss Weapon` waehlt den Hotbar-Slot fuer Minibosse; beim Boss misst der Bot den Schaden beider Waffen und nimmt die staerkere. Unter `Minimum Purse` (plus Quest-Kosten) startet er keine Quest; die Kosten erscheinen im Profit-HUD. Zwei gescheiterte Quests hintereinander stoppen den Bot mit Alarm; Pausen, Max Runtime, Kill-Limit und Lobby-Hop warten, solange der eigene Boss lebt. Start und Stopp per Keybind (Kategorie Xclipsen, ungebunden) oder `/xclipsen spotfarm start|stop`.
- `HUD Editor`: HUD-Elemente verschieben, skalieren und zuruecksetzen ueber `/xclipsen hud` oder `/irc hud`.
- `Time Changer`: clientseitige Zeit-Presets wie Day, Noon, Sunset, Night, Midnight, Sunrise und Real Time.
- `Minigames`: Minigame Hub unter `/xclipsen game` mit neun Versus-Spielen (Tic-Tac-Toe, Connect Four, Ultimate Tic-Tac-Toe, Reversi, Checkers, Battleship, Dots and Boxes, Rock Paper Scissors, Memory) gegen den Computer (Easy, Normal, Hard) oder online per Einladung oder Lobby-Code ueber Servergrenzen hinweg, dazu drei Solo-Spiele (Minesweeper, 2048, Snake) mit Bestwerten pro Account. Online-Matches laufen autoritativ ueber das Mod-Backend (`/api/minigames/v2`) mit Statistiken und Elo; es werden keine Pakete an den Minecraft-Server gesendet. HUD-Zeile `minigame_match` fuer ein laufendes Online-Match.

## Commands

- `/xclipsen` - Settings oeffnen.
- `/xclipsen hud` - HUD-Editor oeffnen.
- `/xclipsen experiments start|stop|toggle` - Auto-Experiments-Macro am Experimentation Table starten oder stoppen (Escape stoppt ebenfalls).
- `/xclipsen miningspread stats` - Auswertung der aufgezeichneten Mining-Spread-Breaks anzeigen (Anzahl, Durchschnitt, Lage der Treffer, haeufigste Offsets).
- `/xclipsen miningspread reset confirm` - Gelerntes Mining-Spread-Modell loeschen; die Log-Dateien bleiben.
- `/xclipsen visitors` - Visitor-Fortschritt und Hinweise zum Logbuch-Abgleich anzeigen.
- `/xclipsen dev visitors status` - Visitor-Erkennung diagnostizieren (Dev-Modus erforderlich).
- `/xclipsen dailies` - Dailies-Uebersicht oeffnen.
- `/xclipsen dev dailies status` - Dailies-Erkennung diagnostizieren (Dev-Modus erforderlich).
- `/xclipsen dev guirecord start|stop|status` - GUI-Aufnahme starten/stoppen: speichert jede Slot-Aenderung, jeden Klick (Spieler oder Mod), Chat und Feature-Notizen menueuebergreifend als JSON unter `config/Xclipsen/gui-scans/` (Dev-Modus und GUI Scanner erforderlich; alternativ der `Record`-Button neben `Scan GUI`).
- `/xclipsen dev pesttimer status` - Pest-Timer-Zustand diagnostizieren (Dev-Modus erforderlich).
- `/xclipsen dev [on|off|status]` - Lokales Mod-Backend umschalten oder Status anzeigen.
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
- `/xclipsen spotfarm start|stop` - Spot-Farming-Bot starten oder stoppen.
- `/xclipsen spotfarm spot [list|select <name>|new <name>]` - Aktiven Spot der Insel anzeigen, alle Spots auflisten, einen auswaehlen oder neu anlegen.
- `/xclipsen spotfarm spot delete <name> confirm` - Spot mit allen Boxen loeschen (ohne `confirm` nur Warnung).
- `/xclipsen spotfarm pos1|pos2` - Ecke der ausgewaehlten Box auf den anvisierten Block setzen (sonst auf die Fussposition des Spielers).
- `/xclipsen spotfarm box add|select <nr>|remove <nr>` - Boxen des aktiven Spots verwalten.
- `/xclipsen spotfarm editspot <spot> <nr>` - Box in der Freecam neu aufziehen; die Nummer nach der letzten Box legt eine neue an (Tab: Luftmodus, Linksklick/Rechtsklick: Ecken, Enter: speichern, Escape: abbrechen).
- `/xclipsen spotfarm preset graveyard|crypt` - Ghoul-Regeln fuer den Hub anlegen; `crypt` legt dazu den Spot `Hub Crypt` an und aktiviert ihn.
- `/xclipsen spotfarm stats reset session` - Spot-Farming-Session zuruecksetzen; `stats reset spot|lifetime confirm` setzt nach Warnung die Summen des Spots bzw. alle Summen zurueck.
- `/xclipsen dev spotfarm status` - Zustand, Ziel, laufenden Weg, Warp oder Lobby-Hop, die Failsafe-Waechter mit letztem Ausloeser und die gescannten Mobs mit Match-Grund anzeigen (Dev-Modus erforderlich).
- `/xclipsen dev spotfarm slayer status` - Slayer-Quest (Sidebar, Ende, letzte Chatzeile), eigenen Boss mit Namensschildern, eigene und fremde Minibosse, Waffenmessung, TNT-Markierungen und den Neustart-Schritt anzeigen (Dev-Modus erforderlich).
- `/xclipsen dev freecam status` - Zustand der Freecam-Box-Auswahl anzeigen (Dev-Modus erforderlich).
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
(`~/.config/xclipsen-release/`, nur lab und ionos). Der Upload geht direkt an das Backend auf ionos
(dort lokal, von lab per SSH-Tunnel). `-PskipUpload` ueberspringt den Upload.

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

- Mod-Feature-Backend: standardmaessig `https://api.xclipsen.de`, per Dev-Modus lokal umschaltbar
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

Mit `/xclipsen dev` kann zwischen dem Produktionsbackend und dem lokalen Mod-Backend unter
`http://127.0.0.1:8765` umgeschaltet werden. Der Zustand wird in `config/Xclipsen/config.json`
gespeichert und gilt fuer alle Mod-Features inklusive Minigames, nicht aber fuer IRC oder Update-Checks.

## Discord-Bot

Der Bot braucht mindestens:

- `View Channels`
- `Send Messages`
- `Read Message History`

Und in den Bot-Einstellungen muss `MESSAGE CONTENT INTENT` aktiviert sein, damit Discord-Nachrichten zurueck nach Minecraft gespiegelt werden.
