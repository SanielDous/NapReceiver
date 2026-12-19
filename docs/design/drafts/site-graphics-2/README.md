# Entwürfe: die nächsten Grafiken der Website

**Überarbeitet nach dem Kommentar vom 19.12.** (Heimnetz, Zeichen für den wiederholten
Verbindungsversuch, Pfeil im ersten Schritt, Zeichen für die feste Adresse), und noch einmal nach
dem Kommentar in PR #212 (Pfeil, Schloss statt Anhänger). Gebaut für die Website werden sie in PR #212.

Entwürfe zu den übrigen Vorschlägen mit Empfehlung „machen“ aus Issue #207: **3, 4, 5, 6, 7, 11
und 19**. Nr. 1 und 2 sind mit PR #210 auf dem Weg auf die Website. Hier ist nichts eingebaut;
dieser Ordner ist zum Ansehen und Entscheiden, jede Grafik kommt danach in einem eigenen kleinen PR.

Gezeichnet in den Stilen vom 19.12.: Schaubilder gefüllt im Hausstil (Nachtblau, Haus wie in der
Vorstellungsgrafik) mit Ziffern-Marken in Bernstein, die eine HTML-Legende erklärt; kleine
Piktogramme als Striche; 16:9. Kamera, Handy, Schloss, Tonbögen und Router sind die Zeichen aus
`docs/design/glyphs.svg` (PR #210), unverändert kopiert. Neu hinzugekommen sind die Uhr (Nr. 11) und
die Ziffern-Marken 1 bis 4 (gezeichnete Ziffern, keine Schrift). Beide kämen beim Einbau mit in
`glyphs.svg`.

Die PNGs hier sind 720 Pixel breit und mit Edge (headless) gerendert, nur zum Ansehen auf GitHub.
Auf die Website kämen die SVGs.

## 3 Heimnetz: Die Cloud bleibt draußen

![Heimnetz](home-network.png)

- **Wo:** „Babyphone ohne Cloud“ unter „So funktioniert es“ / „How it works“, vor der Liste.
  Zweite Stelle: Startseite unter „Was die App tut und was nicht“ / „What the app does and what it
  does not“, nach dem ersten Absatz.
- **Legende DE:** 1 Kamera: bietet den Stream in deinem Heimnetz an. 2 Dein WLAN: Bild und Ton
  laufen hier durch, unverschlüsselt. 3 Handy mit NapReceiver: spielt ab und überwacht die
  Verbindung. 4 Die Kamera selbst hält über deinen Router Verbindung zu ihrem Hersteller; dort
  kannst du sie kappen.
- **Legende EN:** 1 Camera: offers the stream on your home network. 2 Your Wi-Fi: picture and
  sound pass through here, unencrypted. 3 Phone with NapReceiver: plays the stream and watches the
  connection. 4 The camera itself keeps a connection to its maker through your router; you can cut
  it there.
- **Überarbeitet:** Die zweite, durchgestrichene Wolke ist weg. Die Linie der Kamera zu ihrem
  Hersteller läuft jetzt durch den Router hinaus, und direkt hinter dem Router zeigt das
  Sperrzeichen aus Nr. 11, dass man sie dort kappen kann (4). Der Mond ist nach links gewandert.
- **Alt DE:** „Schaubild: Bild und Ton gehen von der Kamera über das WLAN zum Handy und bleiben im
  Haus. Vom Handy führt keine Verbindung nach draußen. Die Kamera hat über den Router eine eigene
  Verbindung zu ihrem Hersteller, die sich im Router kappen lässt.“
- **Alt EN:** “Diagram: picture and sound go from the camera through the Wi-Fi to the phone and stay
  inside the home. No connection leads from the phone to the outside. The camera has its own
  connection to its maker through the router, which can be cut there.”
- **Schwächen:** Die gestrichelte Linie 4 ist bewusst dünn; auf dem Handy (360 Pixel) ist sie nur
  noch zu ahnen, die Marke 4 und das Sperrzeichen tragen dort die Aussage. Ohne Legende könnte man
  das Sperrzeichen als „ist schon gesperrt“ lesen; die Legende sagt „kannst du kappen“. Die WLAN-Bögen
  über dem Router sind weggefallen, weil dort jetzt die Linie zum Hersteller läuft. Seit PR #206 nennt
  die Seite unter „Nur zu Hause“ auch die VPN-App; das Bild zeigt sie nicht, und das soll so bleiben
  (die VPN-App steht nicht im Vordergrund).
- **Größe:** 5,5 KB.

## 4 Ablauf, wenn die Verbindung wegbleibt

![Alarm](alarm-sequence.png)

- **Wo:** Startseite unter „So funktioniert der Alarm“ / „How the alarm works“, nach dem ersten
  Absatz, vor der Liste „Wann / Wie laut / Wie lange“.
- **Legende DE:** 1 Die Verbindung zur Kamera reißt ab. 2 Die App verbindet sich selbst neu.
  3 Nach der Wartezeit (voreingestellt 30 Sekunden) schlägt das Handy Alarm: Alarmton und Vibration.
  4 Kommt die Verbindung vorher zurück, verstummt der Ton (einstellbar); sonst läuft der Alarm, bis du ihn
  bestätigst.
- **Legende EN:** 1 The connection to the camera drops. 2 The app reconnects by itself. 3 After the
  waiting time (30 seconds by default) the phone sounds an alarm: alarm tone and vibration. 4 If
  the connection comes back first, the sound stops (adjustable); otherwise the alarm runs until you acknowledge
  it.
- **Alt DE:** „Ablauf in vier Schritten: Die Verbindung zur Kamera reißt ab, die App verbindet sich
  neu, nach der Wartezeit schlägt das Handy Alarm, und der Alarm endet, wenn die Verbindung zurück
  ist oder du ihn bestätigst.“
- **Alt EN:** “Four steps: the connection to the camera drops, the app reconnects, after the waiting
  time the phone sounds an alarm, and the alarm ends when the connection is back or you acknowledge
  it.”
- **Überarbeitet:** Das Zeichen für den wiederholten Verbindungsversuch ist neu konstruiert: zwei
  Bögen desselben Kreises (Mitte 370/196, Radius 34), jede Pfeilspitze liegt mit ihrer Achse auf der
  Tangente am Ende ihres Bogens.
- **Schwächen:** Station 4 ist die schwächste: Der Haken und der gedrückte Knopf stehen
  übereinander, aber dass es zwei verschiedene Ausgänge sind, sagt erst die Legende. Der Knopf ist
  ohne Finger gezeichnet (keine Menschen); die Bögen um ihn sollen „gedrückt“ heißen. Rot (`#E5534B`)
  steht nur an Glocke und Vibration. Kein Kinderbett im Bild (O13): Der Alarm meldet eine verlorene
  Verbindung, nichts über das Kind.
- **Größe:** 5,6 KB.

## 5 Was du brauchst · 6 Die sechs Schritte

![Piktogramme, oben auf heller, unten auf dunkler Seite](pictograms.png)

Oben die drei Zeichen von Nr. 5 (Kamera am Stromnetz, WLAN, Handy), darunter die sechs von Nr. 6
(einrichten und aktualisieren, Stream mit Passwort, feste Adresse, Kamera in der App, aufstellen,
Alarm testen). Obere Hälfte: helle Seite, untere: dunkle Seite.

- **Wo:** Nr. 5 in der Anleitung unter „Was du brauchst“ / „What you need“ über der Preistabelle,
  und auf der Tapo-Seite unter „Was du brauchst“; je ein Zeichen über einem Wort im HTML („Kamera
  am Stromnetz“, „WLAN zu Hause“, „Android-Handy“ / “Mains-powered camera”, “Wi-Fi at home”,
  “Android phone”). Nr. 6 in der Anleitung unter „Einrichtung in sechs Schritten“ / „Set it up in
  six steps“ als Streifen vor den Schritten, jedes Zeichen ein Link auf seinen Schritt (die
  Sprungmarken `#schritt-…` / `#step-…` gibt es schon); auf dem Handy zwei Reihen zu drei.
- **Alt:** leer (`alt=""`), weil das Wort bzw. der Linktext direkt darunter steht.
- **Technik:** ohne eigene Tafel; jede Datei schaltet mit `prefers-color-scheme` selbst um
  (Striche `#1A237E` auf hell, `#C5CAE9` auf dunkel; der Ton in `#B26A00` bzw. `#FFD180`). Dafür
  braucht die SVG ein `<style>`; die Prüfung aus PR #210 lässt das zu, solange es nichts lädt.
  Je 0,5 bis 0,6 KB.
- **Überarbeitet (2. Runde, nach dem Kommentar in #212):** Der Pfeil im ersten Zeichen der zweiten
  Reihe ist jetzt wie das übliche Aktualisieren-Zeichen gebaut: ein Bogen von 290° eines Kreises,
  oben rechts offen, am Ende ein gefülltes Dreieck, dessen Grundlinie mittig am Bogenende quer zur
  Tangente steht (Breite 2,6, Länge 2,2 Strichstärken); die Kamera ist dafür etwas kleiner. Die
  Pfeilspitzen in Nr. 4 haben dieselben Maße. Die feste Adresse zeigt jetzt den Router mit einem
  geschlossenen Vorhängeschloss daneben (das gemeinsame Schloss als Strich); Anhänger, Adressfeld
  und Anker sind verworfen.
- **Schwächen:** Die Seite folgt dem System, ein `<img>` auch: Beides schaltet gemeinsam um, es sei
  denn, ein Browser setzt das Farbschema der Seite anders als das des Systems (selten). Der
  Schlüssel (Schritt 2) und das Schloss am Router (Schritt 3) sind die abstraktesten Zeichen; das
  Schloss heißt hier „fest“, in den Schaubildern „Handy gesperrt“, die Legende trennt das. Die Kamera mit Tonbögen (Schritt 5) zeigt bewusst
  kein Kinderbett (Vorschlag 9: lassen).

## 7 Schritt 4: App-Bild „Kamera einrichten“

| Englisch | Deutsch |
|---|---|
| ![Set up camera](app-setup-en.png) | ![Kamera einrichten](app-setup-de.png) |

- **Wo:** Anleitung, Schritt 4 „Kamera in NapReceiver hinzufügen“ / „Add the camera in
  NapReceiver“, neben dem Punkt „Tippe auf ‚Kameras im Netz suchen‘ …“; 180 CSS-Pixel breit.
- **Was es ist:** Store-Screenshot 6 der Sprache, wie die App-Bilder aus PR #210 auf ein Drittel
  verkleinert (360 × 640, volle Farbe, 25 bzw. 27 KB), nicht beschnitten, nicht beschriftet. Beim
  Einbau kommt es als vierte Zeile in `PICTURES` von `.github/site/app_pictures.py`; dann prüft die
  Pipeline auch dieses Bild.
- **Alt DE:** „Die Seite ‚Kamera einrichten‘ der App, Schritt ‚Finden‘: Unter ‚Bisher gefunden‘
  steht eine Kamera mit ihrer Adresse zur Auswahl, darunter ‚Sucht weiter …‘.“
- **Alt EN:** “The ‘Set up camera’ screen of the app, step ‘Find’: under ‘Found so far’ one camera
  with its address is listed to pick, below it ‘Still searching…’.”
- **Schwächen:** Das Bild zeigt die laufende Suche, nicht den Knopf „Kameras im Netz suchen“, den
  der Text nennt. Die Unterschrift sollte deshalb sagen, was nach dem Tippen kommt („So sieht die
  Suche aus“), damit Bild und Text dieselbe Stelle meinen. Die gefundene Kamera heißt „IPC, HD
  Camera“ mit der Beispieladresse 192.0.2.10 (Test-Kamera, keine Haushaltsdaten).

## 11 Internetsperre: Nur die Uhrzeit darf hinaus

![Sperre mit Ausnahme](router-time-exception.png)

- **Wo:** Seite zur Uhrzeit unter „Empfohlen: sperren, aber die Uhrzeit durchlassen“ /
  „Recommended: block it, but let the time through“, nach dem ersten Absatz, vor der Liste. Zweite
  Stelle: Anleitung unter „Optional: der Kamera das Internet sperren“ / „Optional: block the
  camera's internet access“, nach dem ersten Absatz.
- **Legende DE:** 1 Das Internet der Kamera: gesperrt. 2 Die Uhrzeit: erlaubt, als Ausnahme die
  Netzwerkanwendung „NTP“ (UDP-Port 123). 3 Bild und Ton zum Handy: bleiben, sie brauchen kein
  Internet.
- **Legende EN:** 1 The camera's internet access: blocked. 2 The time: allowed, with the network
  application “NTP” (UDP port 123) as the exception. 3 Picture and sound to the phone: unchanged,
  they need no internet.
- **Alt DE:** „Schaubild: Der Router sperrt der Kamera das Internet und lässt nur die Abfrage der
  Uhrzeit durch. Die Verbindung von der Kamera zum Handy im Haus bleibt.“
- **Alt EN:** “Diagram: the router blocks the camera's internet access and lets only the time
  request through. The connection from the camera to the phone inside the home stays.”
- **Schwächen:** Im Bild steht keine Portnummer und keine Zahl von Regeln, nur in der Legende; so
  passt es auch zu anderen Routern. Der Router sitzt in der Hauswand, auf dem Handy ist das kaum
  noch zu sehen. Das Sperrzeichen (Kreis mit Strich) ist ein bekanntes Verbotszeichen, aber in Weiß
  statt Rot, weil Rot dem Alarm gehört. Die Uhr ist ein neues Zeichen.
- **Größe:** 5,9 KB.

## 19 Vorschaubild für geteilte Links (`og:image`)

| Englisch | Deutsch |
|---|---|
| ![og:image en](og-en.jpg) | ![og:image de](og-de.jpg) |

- **Wo:** im Kopf aller Seiten der jeweiligen Sprache (`og:image` mit `og:image:width` 1200,
  `og:image:height` 630, `og:image:alt`; `twitter:card` wird `summary_large_image`).
- **Was es ist:** die Vorstellungsgrafik des Play-Eintrags, um 1,15 vergrößert auf 1200 × 630.
  Name, Zeile und Haus bleiben in der Mitte (etwa 1000 × 520), die manche Dienste stehen lassen. Die
  Schrift ist dieselbe wie in der Vorstellungsgrafik: Pfade aus `feature-graphic-<Sprache>.svg`,
  die `feature_graphic.py` mit Roboto erzeugt hat. Hier konnte das Skript selbst nicht laufen
  (Roboto ist auf diesem Rechner nicht installiert); deshalb sind die Pfade aus den vorhandenen SVGs
  übernommen, nichts ist neu gesetzt oder geraten. Beim Einbau bekommt `feature_graphic.py` das
  zweite Format, und die Pipeline prüft wie bei der Vorstellungsgrafik, dass das Bild noch das
  Rendering seiner Quelle ist.
- **Format:** JPEG, Qualität 90: 43 KB. Als PNG in voller Farbe sind es 238 KB (über dem Ziel von
  150 KB). Mit 256 Farben wären es 103 KB, aber der Schein des Nachtlichts bekommt dann sichtbare
  Ringe. Das JPEG ist in 100 % nicht vom Original zu unterscheiden.
- **Alt DE:** „NapReceiver, Babyphone ohne Cloud. Zeichnung: ein Kinderbett in einem Haus bei Nacht,
  draußen der Mond und eine durchgestrichene Wolke.“
- **Alt EN:** “NapReceiver, baby monitor, no cloud. Drawing: a cot inside a house at night, the moon
  and a crossed-out cloud outside.”
- **Schwächen:** Als Vergrößerung wirkt es etwas leer an den Rändern. Ein eigenes Bild je Seite
  (etwa die Szene aus Nr. 1 für die Tapo-Seite) wäre möglich, aber dann bräuchte jedes einen Text im
  Bild.

## Was beim Einbau dazukommt

- Uhr und Ziffern-Marken in `docs/design/glyphs.svg`, damit die Prüfung auch sie vergleicht.
- Je Grafik `width`/`height`, `loading="lazy"` (alle stehen unterhalb des ersten Bildschirms), eine
  `<figure>` mit Legende als nummerierte Liste (`<ol>`) und `lastmod` der Seiten.
- Für Nr. 19 der neue Teil in `feature_graphic.py` und die Prüfung in `.github/workflows/store.yml`
  oder `site.yml`.
