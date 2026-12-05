# Lunar Cosmetics

Das Modul ist in allen Welten und auf allen Servern verfuegbar. Es zeigt die
ausgewaehlten Cosmetics lokal auf dem eigenen Spieler. Die Auswahl und die
Animations-FPS werden mit der bestehenden Konfiguration pro Minecraft-Profil-UUID
gespeichert.

## Verwendung

1. `/xclipsen` oeffnen und unter `MODULES` das Modul `Lunar Cosmetics` einschalten.
2. Per Rechtsklick die Einstellungen oeffnen und `Import Lunar ZIP` auswaehlen.
3. Einen oder mehrere kompatible Shizo-Lunar-ZIPs in das Minecraft-Fenster ziehen.
   Diese ZIPs enthalten `shizo-addon.json` sowie Dateien unter `lunar/`.
4. Nach dem Import `Open Wardrobe` oder `/xclipsen cosmetics` oeffnen. Mit Suche,
   Kategorien und Seitenbuttons Cosmetics auswaehlen. Pro Kategorie ist ein
   Cosmetic aktiv; erneutes Anklicken legt es ab. `Unequip all` leert das Outfit.
5. Falls ein Pack Varianten enthaelt, die entsprechende Kategorie auswaehlen und
   ueber `Variant` wechseln. `Animation FPS` steuert die Abtastrate der Knochenpose
   zwischen 10 und 60 FPS; der Standard ist 30 FPS.

Der Import wird sofort aktiv. Fuer einen neuen Mod-JAR muss Minecraft neu gestartet
werden. Die Cosmetics-Dateien sind separat zu importieren; die Mod liefert keine
Lunar-Modelle oder -Texturen mit. Shizo und dessen Basis-Pack sind nicht erforderlich.

## Technische Integration

- Eigenstaendiger Import unter `<gameDir>/xclipsen-cosmetics/local/<catalog-sha256>/`.
  Datei- und Kataloggroessen, Pfade, doppelte IDs und SHA-256-Pruefsummen werden
  vor Aktivierung geprueft; vorhandene Imports werden beim Laden erneut verifiziert.
- Geometrie, OBJ-Dreiecke, klassische Capes, PNG/lossless VP8L-WebP, animierte
  Texturstreifen, Gecko-Controller und skriptgesteuerte Pets nutzen den aus Shizo
  adaptierten Renderer. Es gilt der Funktionsumfang der kompatiblen Shizo-Exports.
- Lesen, Entpacken, Pruefen und Modell-/Textur-Decoding laufen im Hintergrund.
  Der Renderer verwendet hoechstens vier laufende Ladevorgaenge, 256 Ressourcen
  und 256 MiB Texturbudget. Uploads werden pro Client-Tick auf vier Frames und
  ein Zeitbudget von 2 ms begrenzt; ein einzelner Upload kann dieses Budget
  ueberschreiten. Unbenutzte Ressourcen werden nach fuenf Sekunden freigegeben.
- Konfiguration: `lunarCosmeticsModuleEnabled` (Standard `false`),
  `lunarCosmeticsAnimationFps`, `lunarCosmeticsSelections` und
  `lunarCosmeticsVariants`. Die vorhandene Profiltrennung und Config-Migration
  bleiben bestehen.
- Keine Mod-Backend-Aufrufe und keine zusaetzlichen Server-Pakete. Online-Sync und
  die Darstellung fremder Lunar-Client-Outfits sind nicht Teil dieses lokalen Moduls.
- Diagnose: `/xclipsen dev cosmetics status` mit aktivem Entwicklungsmodus.
- Disconnect, Weltwechsel, Modul-Deaktivierung und Client-Ende geben
  Render-Ressourcen frei. Ausgewaehlte IDs bleiben auch ohne geladenes Pack erhalten.

## Herkunft und Verifikation

Die Lunar-Engine, der Keyframe-Compiler, die Wearable-Geometrie, der Cube-Compiler
und der VP8L-Decoder wurden aus `ImJoyler/shizo-1.21.11` adaptiert,
Commit `cf5f06a9`. Die urspruengliche Shizo-Lizenz liegt im JAR unter
`META-INF/licenses/shizo.txt`; der Port aendert die Lizenz dieser Komponenten nicht.
Import, Modul-Lifecycle, Profilkonfiguration und native Screens wurden fuer Xclipsen
neu integriert.

Mit Java 25: `./gradlew jar`, danach `./gradlew copyPrismMods`. Die automatische
Installation verwendet die autorisierte Prism-Instanz `26.1.2 Normal fuer clippy`.
Minecraft und automatisierte Laufzeittests wurden nicht gestartet.

Das bereitgestellte `shizo-lunar-002.zip` wurde in dieser Instanz separat installiert:
437 Cosmetics (298 Pets, 117 Wings, 19 Effects, 3 Arms), 1.311 verifizierte Dateien.
Das Original-ZIP bleibt unveraendert.

Manuell zu pruefen: ZIP-Import, Vorschau und F5 mit Steve/Alex, Cape/OBJ/Wings/Pets,
Bewegung und Schwimmen/Schleichen/Elytra, FPS-Einstellung, Profilwechsel,
Disconnect/Weltwechsel sowie Suche, Tastaturbedienung und kleine GUI-Groessen.
