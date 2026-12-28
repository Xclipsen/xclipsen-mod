# Xclipsen Loader – Plan

Status: Design abgestimmt mit la (2026-12-08), umgesetzt in PR #28 (Mod) und im Backend-Branch `feat/mod-loader`. Abweichungen und Stand: Abschnitt „Umsetzung“ am Ende.

## Ziel

Nutzer installieren einmal den Loader. Jede neue Mod-Version ist beim nächsten Start aktiv, ohne JAR-Tausch in `mods/` und ohne Extra-Neustart. Zugriffskontrolle ist kein Ziel.

## Fakten aus der Recherche (Fabric Loader 0.20.1)

- Fabric hat keinen offiziellen Weg, eine Mod aus einem Cache im selben Start nachzuladen. Die Mod-Liste wird eingefroren, bevor irgendein Mod-Code läuft. Der früheste Hook ist ein LanguageAdapter, danach kommt `preLaunch`.
- `fabric.addMods` wird nur während der Discovery gelesen und wirkt nur als JVM-Argument.
- Essential Loader injiziert per Reflection in `FabricLoaderImpl` (`mods`, `modMap`, `entrypointStorage`) und registriert Mixins über `Mixins.addConfiguration`. Das ist fragil bei Loader-Updates.
- Die Mod hat einen Mixin-Config, keinen Access Widener und ein jar-in-jar (`hypixel-mod-api`).
- Der Updater in der verteilten 1.2.0 akzeptiert nur ein GitHub-`latest`-Asset, das alle diese Bedingungen erfüllt:
  - Dateiname `xclipsen-mod-X.Y.Z.jar` mit sha256-Digest
  - Mod-ID `xclipsen_mod`
  - Version > 1.2.0
  - `environment: client`
  - `depends.minecraft == 26.3`

  Er löscht danach die alte JAR (unter Windows über ein `.cmd`).

## Architektur

- **Loader:** Gradle-Subprojekt `loader/` in diesem Repo, reines Java ohne Kotlin, Version zentral in `gradle.properties`.
  - Er übernimmt Mod-ID `xclipsen_mod`, Name „Xclipsen Mod“ und den Dateinamen `xclipsen-mod-X.Y.Z.jar`.
  - `hypixel-mod-api` liegt als jar-in-jar im Loader.
  - Er deklariert die Abhängigkeiten, die die Core-Mod braucht.
- **Core-Mod:** die bisherige Mod, neue Mod-ID `xclipsen_mod_core`.
  - Config-Pfade (`config/Xclipsen/...`) bleiben unverändert.
  - Alle `getModContainer("xclipsen_mod")`-Stellen werden angepasst.
- **Injektion:** Essential-artig per Reflection: JAR auf den Classpath, Mod-Container registrieren, Entrypoints und Mixin-Config eintragen.
  - Fallback, wenn die Interna nicht passen: Die JAR wird nach `mods/` kopiert und der Loader meldet „Neustart nötig“.
- **Konflikt:** Liegt eine direkte Core- oder alte Mod-JAR in `mods/`, läuft sie in diesem Start. Danach räumt der Loader sie weg und gibt einen Chat-Hinweis. Ab dem nächsten Start läuft alles über den Loader.

## Startablauf

1. `config/Xclipsen/loader.json` lesen. Sie enthält den Kanal und den Schalter „Updates aus“.
2. Mit „Updates aus“: die gecachte Version starten.
3. Sonst das Manifest des Kanals abrufen (Timeout ~3 s).
4. Gibt es eine neuere Version: Download, höchstens ~15 s warten.
   - Dauert es länger, startet die gecachte Version. Der Download läuft im Hintergrund weiter und wirkt beim nächsten Start.
5. Signatur und SHA-256 prüfen, dann die JAR im Cache ablegen.
6. Offline oder bei einem Fehler: die gecachte Version starten. Ohne Cache startet nur der Loader mit einem Hinweis.
7. Kein Fenster während des Wartens: Fortschritt und Fehler stehen im Log, danach kommt ein Chat-Hinweis wie „Updated to X“.

**Versionsregel:** Versionen gehen nur aufwärts, und zwar innerhalb eines Kanals. Nach einem Kanalwechsel ist einmal ein Rückschritt auf die Version des neuen Kanals erlaubt.

## Kanäle

| Kanal | Zugriff | Inhalt |
|---|---|---|
| `privat` | UUID-Allowlist (la), geprüft per Mojang-Join (`sessionserver` join → Backend `hasJoined`); das Access-Token verlässt den PC nicht | jeder `./gradlew jar`-Build |
| `dev` | öffentlich, opt-in | beförderte Builds |
| `stable` | Standard | beförderte Release-Builds |

- Die Builds heißen `X.Y.Z-dev.N`; N zählt das Backend hoch.
- Ein Release-Build hat die Version `X.Y.Z` und geht denselben Weg: `privat` → `dev` → `stable`.
- **Befördern** verschiebt nur den Kanal-Zeiger auf dieselbe signierte JAR (gleiche Bytes).
- Den Kanal wählt man in der ClickGUI (Kategorie `SYSTEM`); die Wahl wird in `loader.json` geschrieben und wirkt beim nächsten Start.

## Sicherheit

- Jede JAR trägt eine Ed25519-Signatur. Der Public Key ist im Loader fest eingebaut.
- Der private Schlüssel und das Backend-Upload-Token liegen auf lab, ionos und netcup unter `~/.config/xclipsen-release/` (chmod 600), nie im Repo, Log oder Chat.
- Fehlen die Dateien, überspringt die Upload-Task den Schritt mit einem Hinweis.
- Der Loader sendet nur die MC-Version, die Loader-Version und den Kanal, bei `privat` zusätzlich die Join-Prüfung.

## Backend (`xclipsen-mod-backend`)

- **Endpunkte:**
  - Manifest pro Kanal und MC-Version
  - Download
  - Upload (Token, nur in `privat`)
  - Befördern
  - Join-Challenge und Join-Prüfung für `privat`
- **Admin-Webseite** (z. B. `/admin/releases`, Login per Admin-Token): zeigt die Builds je Kanal, hat Befördern-Buttons und eine Changelog-Notiz.
- **Speicher:** im Volume `./data`.
- **Aufbewahrung:** `privat` 10, `dev` 5, `stable` alle. Ein Build, auf den ein Kanal zeigt, wird nie gelöscht. Die ionos-Disk ist knapp, das im Blick behalten.
- Die Manifest-Angabe zur gewünschten Loader-Version und zur Loader-Download-URL dient dem Loader-Update (siehe unten).

## GitHub und Release-Prozess

- Das GitHub-`latest`-Release ist nur noch der Loader. Damit steigen 1.2.0-Nutzer über ihren bestehenden Updater automatisch um.
- Core-Mod-Versionen bekommen nur noch einen Git-Tag und einen `CHANGELOG.md`-Eintrag, aber kein GitHub-Release-Asset.

## Updater und Loader-Updates

- `ModUpdateChecker` wird in der Core-Mod deaktiviert, wenn sie über den Loader läuft.
- Die Core-Mod liest die gewünschte Loader-Version aus dem Manifest. Bei Bedarf ersetzt sie die Loader-JAR in `mods/`, mit der bestehenden Updater-Logik einschließlich Windows-`.cmd`. Das wirkt beim nächsten Start.

## Dev-Workflow

- Die Gradle-Task `copyPrismMods` entfällt.
- Nach jedem erfolgreichen `./gradlew jar` lädt eine Task den Build automatisch signiert in den Kanal `privat` hoch. Seit 2026-12-28 bauen Threads zum Prüfen mit `-PskipUpload` und laden nur hoch, was la ausprobieren soll (`AGENTS.md`).
- **AGENTS.md:** la hat zugestimmt, diese Änderungen im Umsetzungs-PR vorzunehmen:
  - Die copyPrismMods-Regel wird durch „nach `./gradlew jar` automatisch Upload in `privat`“ ersetzt.
  - Ein neuer Abschnitt zu Loader, Kanälen, Signatur und Secrets kommt dazu.
  - Der Hinweis zu `./gradlew build` (PrismLauncher-JARs) wird angepasst.

## Umsetzung (2026-12-08)

Basis ist `release/26.3` (v1.4.5). Loader `2.0.0`, Core `1.5.0`.

**Einstieg:** Der Loader deklariert einen LanguageAdapter (`xclipsen_loader`). Fabric instanziiert ihn in
`FabricLoaderImpl.freeze()` → `setupLanguageAdapters()`, also nach der Mod-Auflösung, aber vor `setupMods()`
(Entrypoints) und vor `FabricMixinBootstrap.init()` (Mixin-Configs). Dort ersetzt `CoreInjector` die Liste
`FabricLoaderImpl.mods` durch eine Kopie mit dem Core-Container (die alte Liste wird gerade iteriert),
trägt ihn in `modMap` ein und legt die JAR auf den Classpath. Entrypoints und Mixin-Config des Cores laufen
danach über Fabrics normalen Weg. Der Kandidat entsteht über `ModCandidateImpl.createPlain` (package-private,
per Reflection), die Metadaten über `ModMetadataParser.parseMetadata`. Die `depends` des Cores prüft der Loader
selbst, weil Fabrics Resolver ihn nie sieht.

**Abweichungen vom Design:**
- Dev-Versionen heißen `X.Y.Z-dev.<UTC-Datum>.<UTC-Zeit>` (z. B. `1.5.0-dev.20261208.131734`) statt eines
  vom Backend gezählten N. So baut Gradle offline und ohne Rückfrage beim Backend; die Reihenfolge stimmt trotzdem.
- `privat` nutzt den vorhandenen Mod-Backend-Login (Mojang-Join über `/api/auth/minecraft/*`, gespeichert in
  `config/Xclipsen/credentials.json`). Der Loader liest diesen Login, statt selbst einen Join zu machen; ohne
  Login nutzt der Start `dev` und zeigt einen Hinweis.
- Loader-Updates: Die Core-Mod nutzt den bestehenden `ModUpdateChecker` weiter. Er vergleicht GitHub `latest`
  mit der installierten `xclipsen_mod` (= dem Loader) und tauscht die Loader-JAR aus. Ein Manifest-Feld dafür
  ist nicht nötig.
- Cache: `.xclipsen/loader/` im Spielordner (`state.json`, `cache/<mc>/<version>.jar`); `loader.json` liegt wie
  geplant in `config/Xclipsen/`. Die ClickGUI schreibt Kanal und „Check for Updates“ dorthin.
- Für Tests zeigt `-Dxclipsen.loader.backend=<url>` den Loader auf ein anderes Backend; die Signaturprüfung
  gegen den eingebauten Schlüssel bleibt.

**Getestet (ionos, headless, produktionsnaher Knot-Start mit Fabric API und FLK aus `mods/`):**
Download und Injektion aus `dev`, Mixin-Config des Cores aktiv, Core-Entrypoint läuft; zweiter Start ohne
Download; offline aus dem Cache; `privat` ohne Login → `dev`; `privat` mit Login und neuerem Build;
Kanalwechsel zurück auf `dev` (ein Schritt zurück); „Updates aus“; manipulierte Cache-JAR wird verworfen;
Core-JAR direkt in `mods/` läuft einmal und wird danach entfernt; alte `xclipsen-mod-1.4.5.jar` neben dem Loader
wird entfernt.

**Noch manuell zu testen:**
- Umstieg über den Updater der 1.4.5 (GitHub `latest` = Loader 2.0.0), Linux und Windows.
- Windows: Aufräumskript für gesperrte JARs, Fallback-Kopie nach `mods/`.
- Chat-Hinweis „Updated to X“ und die neue Zeile „Update Channel“ in der ClickGUI (SYSTEM > Status).

**Upload:** nginx begrenzt öffentliche Requests auf 1 MiB, die Core-JAR hat ~4,5 MB. `uploadPrivateBuild` lädt
deshalb direkt zum Backend auf ionos hoch: auf ionos an `127.0.0.1:8765`, sonst über `ssh -L` zum SSH-Host `ionos`
(`-PreleaseUploadSshHost`, `-PreleaseUploadUrl` zum Überschreiben). nginx bleibt unverändert.

**Rollout:** Backend ist seit 2026-12-08 live (Backend-PR #8, Env-Variablen gesetzt, privat-Allowlist: DrPP).
Offen: einen Core-Release `1.5.0` (`./gradlew jar -Prelease`) hochladen und bis `stable` befördern, erst dann den
Loader `v2.0.0` als GitHub `latest` veröffentlichen.
