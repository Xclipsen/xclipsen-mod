# Partikel-Kosmetik: Plan

Stand 2027-01-01, aus der Grilling-Session mit la. Gebaut wird ab 2027-01-03, 14:30. Der erste bewegte Entwurf liegt in
`docs/drafts/particle-wings-2027-01-01.html`, der bessere zweite in `docs/drafts/particle-wings-seraph.html` (beide im
Browser öffnen).

**Maßstab ist der zweite Entwurf** (Seraph, Phönix, Abgrund, Frost: Gelenke, einzelne Federn in Lagen, fließende Energie).
la dazu: Die Richtung ist „not bad", aber es sieht nach viel FPS-Last aus. Er hat 3334 Partikel; im Spiel muss dieselbe
Wirkung mit rund 1000 entstehen (Schritt 1).

## Ziel

Flügel am Spieler, die sich bewegen und ganz aus Partikeln bestehen. Danach Halo, Aura und Spur im selben System. Reine
Optik: nichts geht an Hypixel, kein Einfluss auf Bewegung, Trefferbox oder Eingaben.

## Entscheidungen von la

| Thema | Entscheidung |
|---|---|
| Entwurf | Der Agent entwirft die Flügel. Kein Editor für Formen |
| Formen | Engel, Phönix, Drache, Fee, Energie. Galaxie wurde nicht gewählt |
| Aussehen | Die ersten Formen sind **noch nicht schön genug**. Neue Entwürfe: groß und mächtig, viel Leben, fein und edel, düster. la sieht sie bewegt, bevor sie in die Mod kommen |
| Bewegung | Kräftiger als im ersten Entwurf, auch im Stehen und Laufen große Schläge (Werte im zweiten Entwurf, von la noch nicht eigens bestätigt) |
| Ich-Sicht | Die Flügel selbst sind unsichtbar. Sie verlieren kleine Partikel, die in der Welt bleiben und die man beim schnellen Umdrehen sieht. Nah an der Kamera und am Fadenkreuz blenden sie aus, ein Regler geht bis ganz aus |
| Wo | Wirklich überall, auch in Dungeons, Kuudra und im Kampf |
| Umhang, Elytra, Rüstung | Alles bleibt sichtbar, Überschneidungen sind in Ordnung |
| Einstellen | Farbvorlagen, eigener Verlauf aus drei Farben, Regenbogen, Größe, Dichte, Schlagstärke, Tempo |
| Wer sieht sie | Alle Nutzer der Mod, über unser Backend. Geteilt wird **immer**, ohne Schalter zum Abschalten |
| Kombinieren | Je eins von jedem zugleich: Flügel, Halo, Aura, Spur. Gemeinsame Farbe oder je eigene, eine gemeinsame Obergrenze |
| FPS | So wenig wie möglich, am besten nicht messbar, und trotzdem schön. Wie ausgedünnt wird, entscheidet der Agent |
| Reihenfolge | Erst schöne Flügel, dann im Spiel, Menü, andere Nutzer, dann Halo, Aura, Spur |

## Technik

Festgelegt vom Agenten, nicht von la.

- **Eigenes Zeichnen, keine Minecraft-Partikel.** Minecraft begrenzt jede Partikelgruppe auf 16.384 und dünnt sie ab
  12.288 aus (`ParticleGroup`); Kosmetik würde Spielpartikel verdrängen. Gezeichnet wird über
  `LevelRenderEvents.COLLECT_SUBMITS` und `XclipsenGeometryBuffers`, in einem Aufruf je Render-Typ.
- **Folge:** Der Particle Manager dünnt die Kosmetik nicht aus, sie hat ihre eigene Dichte.
- **Neuer Render-Typ:** leuchtende (additive) Quadrate **mit** Tiefentest, ohne in den Tiefenpuffer zu schreiben. Die
  vorhandenen Typen in `XclipsenRenderLayers` zeichnen durch Wände und passen nicht. Düstere Flügel brauchen zusätzlich
  einen normal deckenden Typ, weil additives Zeichnen nicht abdunkeln kann.
- **Form:** Jede Form wird einmal als Punktliste erzeugt (Ort, Farbwert, Größe, Gelenk) und liegt in flachen Arrays.
  Je Bild bewegen sich nur wenige Gelenke, die Punkte folgen ihnen. Im Zeichnen keine Allokationen.
- **Bewegung:** Zustand aus Geschwindigkeit, Bodenkontakt, Schleichen und Drehung des Körpers, weich überblendet. Die
  Logik ist frei von Minecraft und hat Unit-Tests.
- **Verlorene Partikel:** fester Ringpuffer in Weltkoordinaten, höchstens 150 je Träger. Die Spur nutzt ihn später mit.
- **Sitz:** am Rücken, mit der Körperdrehung und der Neigung beim Schleichen, Schwimmen und Gleiten. Als Mob
  (Mob Model) sitzt die Kosmetik nach Größe des Modells.
- **Unsichtbare Spieler** tragen nie sichtbare Kosmetik. Sonst verriete sie, wo jemand steht.
- **Modul:** „Cosmetics" in `VISUALS`, mit eigener Seite (Auswahl, Farben, Regler, bewegte Vorschau). Die Seite folgt dem
  neuen Menüstil und wird mit dem Thread des UI-Umbaus abgestimmt. Einstellungen gelten für alle Konten.
- Die alte Lunar-Kosmetik liegt nur auf `backup/lunar-cosmetics` und wird nicht verwendet.

### Andere Nutzer

Vorlage ist Mob Model (`POST /api/mob-model`, `GET /api/mob-models`, Anmeldung mit dem Mod-Zugang).

- Übertragen werden nur Form, Farben, Größe, Dichte, Schlagstärke und Tempo. Keine Position, kein Server, keine Insel.
- Anders als Mob Model wird nach **UUID** zugeordnet, nicht nach Namen.
- Das Backend prüft jedes Feld gegen feste Listen und Grenzen, die Mod noch einmal beim Empfang. Unbekannte Formen
  einer neueren Version werden übersprungen.
- Hochladen nur bei Änderung und beim Start. Abholen alle 30 s, mit Versionsnummer, damit ohne Änderung fast nichts
  übertragen wird. Alles außerhalb des Client-Threads.
- Backend zuerst ausliefern, dann die Mod.

## Emotes

Am 2027-01-01 von la ergänzt, Entwurf in `docs/drafts/emotes.html`: Griddy, Floss, Dab, Salto, Winken.

**Entscheidungen von la**
- Mit Ellbogen und Knien, nicht steif wie in Minecraft.
- Start über ein Auswahlrad: Taste halten, mit der Maus wählen, loslassen. Die Kamera wechselt in die Außenansicht und
  danach zurück.
- Griddy, Floss und Winken laufen beim Gehen weiter, Dab und Salto enden dann. Angriff oder Treffer beenden jedes Emote.
- Alle Mod-Nutzer sehen sie. Gebaut werden sie nach den Flügeln im Spiel.

**Technik (vom Agenten)**
- Nur die gezeichnete Figur ändert sich. Position, Blickrichtung, Trefferbox und Eingaben bleiben unberührt, an Hypixel
  geht nichts. Auch der Salto hebt nur das Bild an.
- Die Posen sind reine Funktionen der Zeit mit weichem Ein- und Ausblenden, ohne Minecraft und mit Unit-Tests.
- Minecrafts Arme und Beine bestehen aus einem Stück. Während eines Emotes zeichnet die Mod sie geteilt, mit dem echten
  Skin samt zweiter Schicht. Rüstung, Gegenstände in der Hand und Umhang müssen folgen. Das ist der aufwendigste Teil und
  wird zuerst ausprobiert. Ohne Emote bleibt das normale Modell.
- Flügel und andere Kosmetik hängen am bewegten Körper und machen mit.
- Mit Mob Model als Mob gibt es keine Emotes.
- Emotes brauchen einen schnelleren Weg als die Kosmetik: Abholen alle 30 s ist zu langsam. Vor dem Backend-PR wird
  geklärt, ob die vorhandene Verbindung der Minigames taugt. Übertragen werden nur Emote, Start und Ende.

## FPS-Budget

Zielwerte, noch nicht gemessen:

| Fall | Partikel | Zeit je Bild auf dem Client-Thread |
|---|---|---|
| Ich-Sicht, nur eigene Kosmetik | höchstens 150 | unter 0,05 ms |
| Außenansicht, eigene Flügel normal | rund 1000 | unter 0,2 ms |
| Alles zusammen, viele Träger | Obergrenze 6000 | unter 0,5 ms |

- Eigene Flügel bleiben voll. Fremde: bis 12 Blöcke voll, bis 24 halb, bis 48 ein Viertel, danach gar nicht. Ist die
  Obergrenze erreicht, werden die entferntesten zuerst dünner.
- Außerhalb des Blickfelds wird nichts berechnet. Ist alles aus, kostet das Modul nichts.
- Ein Schalter blendet fremde Kosmetik ganz aus.

**Messweg**
1. Zeitmesser im Modul, abrufbar über `/xclipsen dev cosmetics status`: Mittel und 99. Perzentil, Zahl der Partikel und Träger.
2. Der Befehl `/xclipsen dev cosmetics bench` zeichnet 1, 10 und 30 gedachte Träger und schaltet abwechselnd an und aus.
   So entsteht ein Vergleich der ganzen Bildzeit an derselben Stelle.
3. Auf dem Server läuft nur Software-Rendering: dort zählt die CPU-Zeit. Die Grafikkarte misst la mit Schritt 2 im Spiel.

Wird ein Zielwert verfehlt, wird zuerst die Partikelzahl gesenkt und die Größe angepasst. Reicht das nicht, rechnet ein
Shader auf der Grafikkarte die Bewegung.

## Schritte

Jeder Schritt ist ein eigener PR, der nächste beginnt nach dem Merge.

1. **Schöne Flügel entwerfen.** Neue bewegte Entwürfe im Chat, la wählt und verbessert in Runden. Kein Mod-Code. Fertig,
   wenn la die Formen freigibt. Ausgangspunkt ist der zweite Entwurf. Zuerst eine sparsame Fassung mit rund 1000
   Partikeln neben der vollen zeigen: weniger, dafür größere Partikel in der Flügelfläche, volle Dichte nur an Vorderkante
   und Federspitzen. Danach Drache, Fee und Energie in derselben Qualität. Das weiche Leuchten des Entwurfs ist ein
   Nachbearbeiten des ganzen Bildes; im Spiel kommt es aus einer weichen Partikel-Textur, ohne zusätzlichen Bilddurchlauf.
2. **Flügel im Spiel, nur bei la.** Render-Typ, Formen, Bewegung, verlorene Partikel, Ich-Sicht, Messbefehle, einfacher
   Schalter. Danach ein Build in `privat` und eine Messung auf la's PC.
3. **Emotes, nur bei la.** Geteiltes Modell, fünf Emotes, Auswahlrad, Kamerawechsel. Danach ein Build in `privat`.
4. **Menü.** Eigene Seite mit Vorschau, Farben und Reglern, dazu Screenshot-Tests.
5. **Andere Nutzer**, für Flügel und Emotes. Erst Backend-PR und Auslieferung, dann Mod-PR mit Ausdünnen und Schalter für fremde Kosmetik.
6. **Halo**, **Aura**, **Spur**, je ein PR, vorher je ein bewegter Entwurf für la.

## Im Spiel zu prüfen

- Sitz bei Schleichen, Schwimmen, Gleiten, Reiten, mit Umhang, Elytra und Rüstung
- Zusammen mit Sodium und, falls la einen nutzt, einem Shader-Paket
- Ich-Sicht beim schnellen Drehen: schön, ohne zu stören
- Emotes mit Rüstung, zweiter Skin-Schicht, schlanken Armen und Gegenstand in der Hand
- Zwei Mod-Nutzer nebeneinander, Lobbywechsel, unsichtbare Spieler
