**Raumlicht Vorschau**: Test-App für das Redesign ([#17](https://code.soerface.de/raumlicht/raumlicht/issues/17)), gebaut aus dem Branch `clanker/redesign-overview`. Sie wird nicht nach `main` übernommen, bevor Anselm und Sören sie getestet und zugestimmt haben.

**Installieren:** `raumlicht-vorschau.apk`. Das ist eine eigene App (violettes Icon mit TEST-Band) und läuft neben Raumlicht und Raumlicht Dev, mit eigenen Räumen und Einstellungen. Räume mitnehmen: in der alten App unter Einstellungen eine Sicherung exportieren und hier importieren.

**Neu**
- Leiste unten: Räume, 2D, 3D, Einstellungen
- 2D und 3D sind gleich gebaut: Malen, Effekte und Szenen oben, Karte darunter immer gleich groß. Richtung, Mittelpunkt, Werkzeug und Blick merkt sich jeder Bereich für sich
- Streifen finden: mehrere ankreuzen und zusammen hinzufügen, „Nicht dabei?“ zeigt alle anderen Wege
- Scannen: ein Ablauf für 2D und 3D (Ausrichten, Aufnehmen, Prüfen), Auswahl am Anfang, Knöpfe fest unten, Kamerabild immer gleich groß. „Welcher Streifen ist wo?“ sieht genauso aus
- Raumseite: Streifen, Karten, alle Tests und Raum löschen an einer Stelle. Fehlt ein neuer Streifen in der Karte, steht es dort
- Mini-Player über der Leiste in Räume und Einstellungen
- Einstellungen mit Diagnose
- Aus `main` dabei: „Auf WLED speichern“ (GIF) unter Effekte und alle Korrekturen für den WLED-AP

**Seit 0.1.202**
- 2D-Scan: Abbrechen beim zweiten Blick beendet ihn sauber, bevor etwas anderes die Streifen ansteuert
- Raumseite: „Verbinden“ öffnet den Raum im zuletzt benutzten Bereich, nicht mehr immer in 2D
- USB: Ein zweites, neues WLED am Kabel öffnet „Streifen finden“ auch dann, wenn schon ein USB-Streifen eingerichtet ist
- Räume: Hat ein Raum nur eine 3D-Karte, zeigt „2D“ sie von vorn, statt gleich einen Scan zu starten
- Zoom und Blick bleiben beim Drehen des Handys erhalten

**Noch offen**
- Alle Seiten sind umgebaut. Offen sind eure Rückmeldungen aus dem Test (Testliste in [#17](https://code.soerface.de/raumlicht/raumlicht/issues/17#issuecomment-505))

**Getestet:** Unit-Tests in der CI. Auf einem Handy, im Emulator oder an echten Streifen ist diese Fassung noch nicht gelaufen.
