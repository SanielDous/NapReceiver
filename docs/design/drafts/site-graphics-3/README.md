# Entwürfe für die „Vielleicht“-Vorschläge (Issue #207)

Entwürfe für die neun Vorschläge, deren Empfehlung im Issue „vielleicht“ war: 8, 10, 12, 13, 14, 15,
16, 17 und 18. Nichts davon ist auf der Website. Alle Zeichnungen nutzen die gemeinsamen Zeichen aus
`docs/design/glyphs.svg`. Szenen haben die gefüllte Nachttafel im Format 16:9. Piktogramme sind
Strichzeichnungen und schalten mit `prefers-color-scheme` selbst zwischen hell und dunkel um. Ziffern
sind nur Pfade, im SVG steht kein Wort. Alle SVGs bestehen die SVG-Prüfung von
`.github/site/check_site.py` (`check_svg`): Titel vorhanden, kein Skript, kein Verweis nach draußen,
kein Text, höchstens 8 KB (die größte Datei hat 5 KB).

**So liest du die Vorschaubilder:** links die deutsche Seite in 720 px Breite, hell. Rechts die
englische Seite in 390 px Breite (Handy), dunkel. Gezeigt wird jeweils der Abschnitt der echten
Seite mit dem eingesetzten Entwurf. Was dafür an CSS dazukäme, steht in `drafts.css`.

## 8. Schritt 4: die Stream-Adresse erklärt

![Vorschau 8](p8-preview.png)

- **Wo:** Anleitung, Schritt 4, im Kasten „Tapo C110“, über dem Absatz mit der Adresse.
- **Art:** HTML und CSS, keine Bilddatei. Die Adresse bleibt Text und lässt sich kopieren. Unter jedem
  Teil steht eine Klammer mit Ziffer, darunter die Legende.
- **Legende DE:** 1 Adresse deiner Kamera (aus Schritt 3). 2 Port, bleibt so. 3 `stream1` = hohe
  Qualität; `stream2` = niedrige, für den Hintergrund.
- **Legende EN:** 1 your camera's address (from step 3). 2 port, leave it as it is. 3 `stream1` = high
  quality; `stream2` = low, for the background.
- **Alt:** keiner nötig, alles ist Text.
- **Schwächen:** Der Absatz darunter nennt die Adresse noch einmal. Beim Einbauen würde ich ihn
  kürzen: „Zeigt die Suche die Kamera nicht, gib die Adresse von Hand als ‚Stream-Adresse (RTSP)‘
  ein, als ‚Stream-Adresse für den Hintergrund‘ dieselbe mit `stream2`.“ Auf dem Handy ist die
  Adresse fast so breit wie der Kasten; bei einer längeren Kameraadresse müsste man seitlich wischen.
- **Empfehlung: nehmen, mit Änderung** (den Absatz darunter kürzen). Klein, hilft genau dort, wo die
  Suche scheitert.

## 10. Schritt 6: App-Bild des Alarms

![Vorschau 10](p10-preview.png)

- **Wo:** Anleitung, Schritt 6 „Den Alarm testen“, nach dem Absatz.
- **Art:** die vorhandene Datei `img/<Sprache>/app-alarm.png` (Store-Screenshot 2, auf ein Drittel
  verkleinert, wie auf der Startseite). Keine neue Datei.
- **Bildunterschrift DE:** „So sieht der Alarm aus.“ **EN:** „This is what the alarm looks like.“
- **Alt DE:** „Der Alarmbildschirm: ‚Alarm. Die Verbindung zur Kamera ist fehlgeschlagen‘, darunter
  der Knopf ‚Alarm bestätigen‘.“ **Alt EN:** „The alarm screen: ‘Alarm. The connection to the camera
  failed’, with the button ‘Acknowledge alarm’ below.“ (wie auf der Startseite)
- **Schwächen:** Dasselbe Bild steht schon auf der Startseite. Die Anleitung wird etwas länger.
- **Empfehlung: nehmen.** Kostet nichts, und man erkennt den Alarm, bevor man ihn testet.

## 12. Uhrzeit-Seite: die drei Wege im Vergleich

![Vorschau 12](p12-preview.png)

- **Wo:** Uhrzeit-Seite, am Ende von „Warum die Uhr falsch geht“, nach dem letzten Absatz.
- **Art:** drei Kacheln (die vorhandene Klasse `states`). Jede hat ein Piktogramm und zwei Zeilen und
  verlinkt zu ihrem Abschnitt. Die Reihenfolge folgt der Seite: der empfohlene Weg zuerst.
  - Piktogramme: Uhr (`p12-time`), offenes Schloss (`p12-unblock`), Router mit Uhr
    (`p12-time-server`).
- **Kacheln DE:**
  - „Nur die Uhrzeit durchlassen: Einmal einrichten; die Uhr stimmt, auch nach einem Stromausfall.
    Empfohlen.“
  - „Kurz entsperren: Einfach, aber nach jedem Stromausfall wieder nötig.“
  - „FRITZ!Box als Zeitserver: Nur für Kameras mit einem Feld für den Zeitserver; nicht die Tapo
    C110.“
- **Kacheln EN:**
  - „Let only the time through: Set up once; the time stays right, also after a power cut.
    Recommended.“
  - „Unblock briefly: Simple, but needed again after every power cut.“
  - „The FRITZ!Box as a time server: Only for cameras with a field for the time server; not the
    Tapo C110.“
- **Alt:** leer, die Wörter stehen daneben.
- **Schwächen:**
  - Es sind eher Bausteine für die Seite als eine Grafik.
  - Die Sprungzeile oben nennt dieselben Abschnitte.
  - Das offene Schloss steht für das Entsperren der Kamera im Router. Auf den anderen Seiten heißt
    das Schloss „Handy gesperrt“; hier tragen die Wörter die Bedeutung.
  - Router und Uhr sind in 48 px klein.
- **Empfehlung: nehmen.** Die Kacheln sagen auf einen Blick, welcher Weg nach einem Stromausfall
  hält. Das ist die eigentliche Entscheidung der Seite.

## 13. Nur zu Hause

<img src="only-at-home-720.png" width="720" alt="Entwurf 13 in 720 px"> <img src="only-at-home-360.png" width="360" alt="Entwurf 13 in 360 px">

![Vorschau 13](p13-preview.png)

- **Wo:** „Babyphone ohne Cloud“, unter „Die ehrlichen Grenzen“, vor der Liste. Der erste Punkt der
  Liste ist „Nur zu Hause“.
- **Was sie zeigt:** das Haus aus Nr. 3 mit Kamera, Router und gesperrtem Handy, das den Ton spielt
  (1). Die Ringe des WLANs gehen vom Router aus und enden an der Hauswand. Draußen steht ein zweites
  gesperrtes Handy mit roter Glocke und Vibrationsstrichen (2). Es gibt keine Wolke.
- **Legende DE:** 1 In Reichweite deines WLANs: Das Handy spielt den Ton. 2 Außerhalb, ohne eigenes
  VPN: Nach der Wartezeit schlägt das Handy Alarm.
- **Legende EN:** 1 In reach of your Wi-Fi: the phone plays the sound. 2 Out of reach, without a VPN
  of your own: after the waiting time the phone sounds the alarm.
- **Alt DE:** „Zeichnung: Im Haus spielt das Handy den Ton. Außerhalb der Reichweite des WLANs
  schlägt es nach der Wartezeit Alarm.“
- **Alt EN:** „Drawing: inside the home the phone plays the sound. Out of reach of the Wi-Fi it sounds
  the alarm after the waiting time.“
- **Schwächen:**
  - Wo das WLAN endet, ist in jedem Haus anders; die Hauswand als Grenze stimmt nur ungefähr.
  - Die Ringe sind in 360 px nur noch zu ahnen; dort tragen die Marken die Aussage.
  - Das VPN steht nur in der Legende, wie gewünscht nicht im Vordergrund.
  - Die Seite hat mit Nr. 3 schon ein Schaubild, das aber weiter oben unter „So funktioniert es“.
  - Bild 4 der Startseite zeigt denselben Alarm.
- **Empfehlung: nehmen.** Die ehrlichste Grenze der App wird hier auf einen Blick klar. Das Bild
  passt zu Nr. 3 und Nr. 4: gleiches Haus, gleiche Glocke.

## 14. Im Alltag: Piktogramme vor den neun Punkten

![Vorschau 14](p14-preview.png)

- **Wo:** Startseite unter „Im Alltag“, je ein Zeichen vor jedem Punkt.
- **Die Zeichen:** Mond, Stoppuhr, Akku, vibrierendes Handy, Note, Lautsprecher mit einem kleinen
  Tonbogen, Glocke, zwei Handys, Kamera mit „1“.
  - Für „Vor jedem Start“ habe ich statt des Warndreiecks aus dem Issue einen leisen Lautsprecher
    gezeichnet. Ein Warndreieck sähe nach Alarm aus.
- **Alt:** leer, schmückend.
- **Schwächen:**
  - Neun Zeichen machen den Abschnitt bunter, aber nicht kürzer. Die fetten Stichwörter leisten das
    Überfliegen schon.
  - „Zwei Handys“ und „Kamera mit 1“ erklären sich nicht von selbst.
  - Die Glocke ist dieselbe wie Schritt 6 der Anleitung.
  - Im Dunkeln wirken die Zeichen neben dem hellen Text recht kräftig.
- **Empfehlung: lassen.** Mehr Wirkung hätte es, den Abschnitt in zwei Gruppen zu teilen („Nachts“
  und „Grenzen“).

## 15. Im Alltag: App-Bild im Vollbild

![Vorschau 15](p15-preview.png)

- **Wo:** Startseite unter „Im Alltag“, nach dem Punkt „Nachts“. In der Vorschau steht das Bild nach
  diesem Punkt; beim Einbauen würde die Liste dort geteilt.
- **Art:** Store-Screenshot 3 (1920 × 1080), mit derselben Rechnung wie die anderen App-Bilder auf
  ein Drittel verkleinert (640 × 360, Mittel aus 3 × 3), weder beschnitten noch beschriftet (R5a).
  - Als PNG wäre das Bild 136 KB groß und damit über dem Rahmen von 100 KB.
  - Mit 256 Farben wäre es 40 KB groß, aber der Lichtschein bekäme Stufen, wie schon bei Screenshot 1.
  - Deshalb ist es ein JPEG mit Qualität 90 und 29 KB (`app-fullscreen-<de, en>.jpg`).
- **Bildunterschrift DE:** „Quer gehalten füllt das Bild den Bildschirm.“ **EN:** „Turned sideways,
  the picture fills the screen.“
- **Alt DE:** „Die App im Vollbild, quer: das Kamerabild des Kinderzimmers bei Nacht, darüber
  ‚Verbunden, Ton kommt an‘ und der Tonpegel.“
- **Alt EN:** „The app in full screen, landscape: the camera picture of the nursery at night, with
  ‘Connected, receiving sound’ and the sound level above it.“
- **Schwächen:**
  - `app_pictures.py` müsste ein Querformat und JPEG lernen.
  - Die Prüfung kann JPEG-Pixel nicht vergleichen, sie hat keinen JPEG-Decoder. Sie könnte nur Größe
    und Maße prüfen; ein veraltetes Bild fiele also nicht mehr auf.
  - Das Bild ist groß und schön, sagt aber nur eine Sache.
- **Empfehlung: nehmen, mit Änderung:** als JPEG und mit dem Abstrich bei der Prüfung. Ohne diese
  Änderung lassen.

## 16. Was die App nicht tut: drei durchgestrichene Zeichen

![Vorschau 16](p16-preview.png)

- **Wo:** Startseite unter „Was die App tut und was nicht“, vor den drei Punkten. In der Vorschau
  stehen die Zeichen in der Liste, ohne Bild 3.
- **Die Zeichen** (wie im Issue): Aufnahmepunkt, Mikrofon (Gegensprechen) und Weltkugel (von
  unterwegs), jeweils durchgestrichen.
- **Alt:** leer.
- **Warum es nicht funktioniert:**
  - Die drei Punkte der Seite sind andere als die drei Zeichen: (1) richtet die Kamera nicht ein,
    (2) erkennt kein Weinen, (3) nimmt nicht auf, kein Gegensprechen, nur Heimnetz. Das Mikrofon
    steht neben „erkennt kein Weinen“, der Aufnahmepunkt neben „richtet die Kamera nicht ein“.
  - Ein durchgestrichenes Mikrofon liest man als „stumm“. Das ist das Gegenteil dessen, was die App
    tut.
  - An der Stelle steht seit #212 schon Bild 3; das Issue riet davon ab, beides dort zu zeigen.
- **Empfehlung: lassen.**

## 17. Welche Kameras funktionieren: drei Gruppen mit Zeichen

![Vorschau 17](p17-preview.png)

- **Wo:** Startseite unter „Welche Kameras funktionieren“, vor den drei Gruppen.
- **Die Zeichen:** Haken, Fragezeichen, Kreuz, jeweils im Kreis (`p17-*`). Die Bedeutung hängt nicht
  an der Farbe, und das Wort steht daneben (O11). Der Haken gehört hier zur Kamera, nicht zum Kind
  (O13).
- **Alt:** leer.
- **Schwächen:**
  - Das Kreuz im Kreis kann man auch als „Schließen“ lesen; das Wort daneben klärt es.
  - Keine Produktbilder der Kameras: das wäre fremdes Material.
  - Statt der Kacheln aus dem Issue habe ich die Liste behalten; Kacheln wären bei diesen
    Textmengen zu ungleich hoch.
- **Empfehlung: nehmen.** Kleiner Eingriff, und man sieht sofort, welche Gruppe man sucht.

## 18. Play-Plakette von Google

- **Nicht gezeichnet.** Die Plakette ist Googles eigenes Bild mit eigenen Vorgaben zu Größe, Abstand
  und Wortlaut. Ein Nachbau wäre eine Nachahmung, und vor dem Start wäre sie irreführend: Die Seite
  sagt „noch nicht erhältlich“.
- **Wo:** Startseite unter „So bekommst du die App“, sobald die App erhältlich ist. Dann kommt die
  offizielle Datei als lokale Kopie je Sprache auf die Seite (W4), als Link zum Store-Eintrag. Der
  `alt`-Text gibt den Wortlaut der Plakette wieder.
- **Empfehlung: zum Start nehmen,** als eigener kleiner PR nach Googles Vorgaben.

## Alle neuen Piktogramme

![Piktogramme, oben hell, unten dunkel, je 128 px](pictograms.png)

Oben hell, unten dunkel, je 128 px. Die Reihenfolge ist:

- 12: Uhr, offenes Schloss, Router mit Uhr
- 14: Mond, Stoppuhr, Akku, vibrierendes Handy, Note, Lautsprecher, Glocke, zwei Handys, Kamera mit 1
- 16: Aufnahme, Mikrofon, Weltkugel (durchgestrichen)
- 17: Haken, Fragezeichen, Kreuz

## Zum Abhaken

- [ ] 8 Stream-Adresse erklärt (HTML), mit gekürztem Absatz. Empfehlung: nehmen, mit Änderung
- [ ] 10 App-Bild des Alarms in Schritt 6. Empfehlung: nehmen
- [ ] 12 Drei Wege zur Uhrzeit als Kacheln. Empfehlung: nehmen
- [ ] 13 Nur zu Hause (Ohne Cloud, ehrliche Grenzen). Empfehlung: nehmen
- [ ] 14 Piktogramme unter „Im Alltag“. Empfehlung: lassen
- [ ] 15 App-Bild im Vollbild, als JPEG. Empfehlung: nehmen, mit Änderung
- [ ] 16 Durchgestrichene Zeichen. Empfehlung: lassen
- [ ] 17 Zeichen vor den Kameragruppen. Empfehlung: nehmen
- [ ] 18 Play-Plakette. Empfehlung: zum Start, eigener PR
