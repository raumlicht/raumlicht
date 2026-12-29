**Raumlicht Vorschau**: Test-App für das Redesign ([#17](https://code.soerface.de/raumlicht/raumlicht/issues/17)), gebaut aus dem Branch `clanker/redesign-overview`. Sie wird nicht nach `main` übernommen, bevor Anselm und Sören sie getestet und zugestimmt haben.

**Installieren:** `raumlicht-vorschau.apk`. Das ist eine eigene App (violettes Icon mit TEST-Band) und läuft neben Raumlicht und Raumlicht Dev, mit eigenen Räumen und Einstellungen. Räume mitnehmen: in der alten App unter Einstellungen eine Sicherung exportieren und hier importieren.

**Schon neu**
- Leiste unten: Räume, 2D, 3D, Einstellungen
- 2D und 3D sind gleich gebaut: Malen, Effekte und Szenen oben, Karte darunter immer gleich groß
- Richtung, Mittelpunkt, Werkzeug und Blick merkt sich jeder Bereich für sich
- Räume und Raumseite (Streifen, Karten, Testen, Raum löschen)
- Mini-Player über der Leiste in Räume und Einstellungen
- Aus `main` dabei: „Auf WLED speichern“ (GIF) unter Effekte und alle Korrekturen für den WLED-AP

**Sieht noch alt aus**
- Streifen finden (noch ohne Mehrfachauswahl)
- Scannen in 2D und 3D, mit alten Begriffen wie „Kalibrieren“
- „Mehr“ unter Testen öffnet noch die alte LED-Test-Seite
- Einstellungen: Diagnose fehlt noch

**Getestet:** Unit-Tests in der CI. Auf einem Handy oder an echten Streifen ist diese Fassung noch nicht gelaufen.
