# Zadur für Android

Ein natives Android-Schreibprogramm für lange Texte (Romane, Sachbücher, Manuskripte) mit vollständigem, verzweigbarem Verlauf, Experimenten, Meilensteinen, Wiki, Zeitleiste, Schreibstatistik, Feedback-Postfach, Ed25519-Signatur, RFC-3161-Zeitstempeln, Backups und eigenständigem Export – portiert aus dem offenen [Zadur / Stet](https://github.com/BooneyNoobington/stet)-Projekt.

## Highlights der Android-Portierung

- **Natives Material 3 & adaptives Smartphone-/Tablet-Layout (Kotlin & Jetpack Compose)**:
  - Warmes literarisches Papier-Design (Hell-, Dunkel- und Systemmodus) passend zum Zadur-Editor.
  - **Bücherregal-Startseite**: Bücher mit eigenem Titelbild oder generierter Titelseite (FNV-1a-Farbton + roter Zadur-Cursor, identisch zu macOS/iOS) auf Regalböden.
  - **Adaptiver Arbeitsbereich**: Auf Tablets und im Querformat (`>= 840 dp`) Inhaltsverzeichnis und Editor nebeneinander; auf Smartphones flüssiger Wechsel zwischen Inhaltsverzeichnis und ablenkungsfreiem Schreibbereich.
- **Original CodeMirror-6-Schreibeditor (`editor/`)**:
  - Typografische Anführungszeichen (`»…«`, `„…“`, `“…”`), Live-Preview, CriticMarkup-Kommentare & TODOs, Wiki-Unterstreichungen und Schreibmaschinen-/Fokus-Unterstützung.
  - Native Material-3-Formatierungs- & Rechtschreibleiste direkt über der Tastatur (*Kursiv*, *Fett*, *Zitat*, *Kommentar* / lang drücken für *TODO*, Wiki-Schnellzugriff bzw. *Ins Wiki*, Wortvorschläge).
- **Vollständige Git-Historie auf dem Gerät (Eclipse JGit)**:
  - Volle `.crea`- und `.stet`-Kompatibilität mit Zadur für macOS, iPad/iPhone und Windows (UTF-8-Markdown mit LF, `manuscript.yaml` inklusive unbekannter Schlüssel, `Crea-` & `Stet-` Trailer, `refs/crea/snapshots/*`, `refs/notes/crea-stamps`).
  - **HTTPS-Abgleich mit TOFU-Zertifikatsprüfung**: Funktioniert mit Gitea, GitHub, GitLab und selbstgehosteten Servern (inkl. selbstsignierter Zertifikate); Zugangsdaten verschlüsselt im Android Keystore (`EncryptedSharedPreferences`).
  - **Stilles Abgleichen & 3-Wege-Zusammenführung im Speicher**: Bei Konflikten klärt die Konfliktansicht stelle für stelle (*Dieses Gerät*, *Server*, *Beide behalten*, *Selbst formulieren*), ohne die Dateien vorher anzufassen.
- **Alles für lange Texte an Bord**:
  - **Wiki & Notizen** (`Figuren`, `Orte`, `Begriffe`, `Notizen`, Aliase, *Nicht gemeint*, Fakten, `[[Links]]`, *Kommt vor in*).
  - **Kommentare, TODOs & Feedback-Postfach** (inkl. direktem Import kommentierter `.docx`-Dateien und automatischem Einsetzen in die passenden Textstellen).
  - **Verlauf & Schnappschüsse** mit Wort-für-Wort-Vergleich und Wiederherstellen.
  - **Experimente & Meilensteine** (anlegen, wechseln, zurücklegen, ganz oder szenenweise übernehmen).
  - **Schreibstatistik & Zeitleiste** (Tages- & Buchziel, Serie, Diagramme, Rückblenden-Erkennung).
  - **Rechtschreibprüfung** (Android-Wörterbuch + Wiki-Namen samt Genitiv + Buch-Wörterliste + deutsche Apostroph-Hinweise + buchweite Prüfung).
  - **Signatur, RFC-3161-Zeitstempel & Urheber-Nachweise** (Ed25519-Geräteschlüssel im SSH-Format, DigiCert & Sectigo, eigenständig prüfbare Nachweis-ZIPs mit `Beleg.txt` und `LIESMICH.txt`).
  - **Backups (`.crea.zip`), Kopien (*Sichern unter …*) und Export ohne Zusatzprogramme** in 5 Formate: `PDF – Buch (13,5 × 21 cm)`, `PDF – Manuskript (A4)`, `ePUB 3`, `Word (.docx)` (mit Word-Kommentaren) und `Markdown`.

## Projektstruktur

- `zadur-core/` – Plattformunabhängige Kotlin/JVM-Kernbibliothek (`.crea`-Format, YAML, Typografie, CriticMarkup, Wiki, Zeitleiste, Statistik, 3-Wege-Merge, Word-Diff, PassageFinder, JGit-Engine, Ed25519/SSH/RFC-3161-Krypto, Backups, Markdown/EPUB/Word-Export + JUnit-5-Tests)
- `app/` – Native Android-App (Kotlin, Jetpack Compose, Material 3, WebView-CodeMirror-Brücke, Android-Keystore, nativer `PdfDocument`-Buchsatz, Android-Rechtschreibprüfung, SAF/FileProvider-Integration)
- `editor/` – Gemeinsamer CodeMirror-6-Editor (TypeScript/esbuild), gebaut nach `app/src/main/assets/editor/`

## Bauen & Testen

```powershell
# Optional: CodeMirror-6-Editor neu bauen
cd editor
npm install
npm run build
Copy-Item -Recurse -Force dist\* ..\app\src\main\assets\editor\
cd ..

# Kernbibliothek testen und Debug-APK bauen
.\gradlew.bat :zadur-core:test :app:assembleDebug
```

Die fertige Debug-APK liegt unter `app/build/outputs/apk/debug/app-debug.apk`.

## Lizenz

GNU General Public License v3.0 oder neuer – siehe [LICENSE](LICENSE) und [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
