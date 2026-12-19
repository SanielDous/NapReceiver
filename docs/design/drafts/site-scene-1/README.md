# Entwürfe: erste Grafik der Website (Szene „Handy gesperrt, Ton läuft“)

Vier Entwürfe zu Vorschlag **Nr. 1** aus Issue #207. Sie sollen die Richtung für alle weiteren
Grafiken festlegen, bevor die gezeichnet werden. Nichts davon ist schon auf der Website; dieser
Ordner ist nur zum Ansehen.

Für alle vier gilt:

- Format **16:9** (`viewBox="0 0 960 540"`), auf der Seite 664 × 374 CSS-Pixel (volle Textbreite),
  auf dem Handy etwa 360 × 203. Das Issue nannte 2:1; 16:9 gibt dem Bild auf dem Handy etwas mehr
  Höhe. A und D lassen sich auf 2:1 kürzen, indem das Dach flacher wird.
- Eigene Nachttafel mit runden Ecken, also keine Fassung für hell und dunkel nötig.
- Kein Wort im Bild (B zeigt zur Probe die Ziffern 1 und 2, als Pfade gezeichnet, ohne Schrift).
- Kein Kind, keine Menschen, keine Marken. Kissen und Decke im Kinderbett bleiben (Entscheidung vom
  19.12.).
- Die Kamera steht auf einem **Regal an der Wand gegenüber**, nie am oder über dem Kinderbett (O13).
- Von Hand geschrieben, ohne Schriften, Skripte oder fremde Dateien; 3 bis 7 KB je Datei.
- Die Zeichen sind als `<symbol>` angelegt und tragen dieselben Namen in allen Dateien:
  `camera`, `phone`, `lock`, `sound` (das Bogenpaar des App-Symbols), in D zusätzlich `router`.
- Die PNGs hier sind 720 Pixel breit, gerendert mit Edge (headless), nur damit man sie auf GitHub
  vergleichen kann. Auf die Website kämen die SVGs.

## A: wie die Vorstellungsgrafik

![Entwurf A](variant-a.png)

**Idee:** Das Haus der Vorstellungsgrafik mit zwei Zimmern nebeneinander: links Kinderbett mit
Mobile und die Kamera auf dem Regal, rechts Nachttisch mit gesperrtem Handy am Ladekabel und das
leere Bett; eine gepunktete Linie von der Kamera zum Handy bleibt im Haus.

- **Gut:** Sofort als Teil derselben Familie wie der Store-Eintrag zu erkennen. Erzählt die ganze
  Geschichte (zwei Räume, Verbindung bleibt im Haus, Mond und durchgestrichene Wolke).
- **Schwach:** Das Handy ist auf dem Handy-Bildschirm nur etwa 16 Pixel breit; das Schloss erkennt
  man gerade noch. Viel leere Fläche unter dem Dach. Der Kern („gesperrt, und trotzdem Ton“) ist
  ein kleines Detail in einer großen Szene.
- **Für die anderen Grafiken:** Haus, Kamera, Handy und Bögen lassen sich direkt übernehmen.
  Das Heimnetz (3) und die Internetsperre (11) wären dasselbe Haus mit dem Router dazu; das
  Vorschaubild (19) ist ohnehin aus dieser Familie.

## B: Strichzeichnung mit einer Akzentfarbe

![Entwurf B](variant-b.png)

**Idee:** Dieselbe Szene nur aus Linien, flacher Hintergrund, Bernstein nur für Ton und die
nummerierten Marken 1 (Kamera) und 2 (Handy), die eine HTML-Legende unter dem Bild erklärt.

- **Gut:** Am leichtesten (3 KB), ruhig, wirkt wie ein Schaubild. Zeigt, wie Ziffern im Bild und
  Wörter im HTML zusammenspielen; genau das brauchen der Alarm-Ablauf (4) und das Heimnetz (3).
- **Schwach:** Kühler als die Vorstellungsgrafik, die Szene verliert ihre Wärme (kein Nachtlicht,
  keine Decke). Das Kinderbett liest sich in Linien schnell als Zaun oder Bank. Auf 360 Pixeln
  werden die 4-Pixel-Linien sehr dünn.
- **Für die anderen Grafiken:** Ideal für die Piktogramme (5, 6), die ohne Tafel auf der Seite
  stehen und dort hell und dunkel umschalten müssen: Strichzeichen lassen sich einfach umfärben.
  Für Szenen würde ich sie nicht nehmen.

## C: Nahaufnahme des Nachttischs

![Entwurf C](variant-c.png)

**Idee:** Groß im Bild das Handy am Ladekabel auf dem Nachttisch, dunkler Bildschirm mit Schloss und
Tonpegel, daneben die Tonbögen; das Kinderzimmer erscheint klein in einem runden Ausschnitt, von dem
die gepunktete Linie zum Handy führt; durchs Fenster Mond und durchgestrichene Wolke.

- **Gut:** Sagt die Kernaussage der Tapo-Seite in einem Blick: gesperrt, und der Ton kommt an. Auf
  dem Handy-Bildschirm am besten lesbar (das Handy ist dort noch rund 65 Pixel hoch, Schloss und Pegel klar zu erkennen).
  Der Pegel greift die Benachrichtigung der App auf (Screenshot 4), ohne sie abzubilden.
- **Schwach:** Das Handy ist im Verhältnis zum Nachttisch übergroß (gewollt, aber bemerkbar).
  „Bleibt im Haus“ ist hier weniger deutlich als in A und D; nur die Wolke vor dem Fenster sagt es.
  Der runde Ausschnitt ist eine neue Bildidee, die in keiner anderen Grafik vorkommt.
- **Für die anderen Grafiken:** Kamera, Handy, Schloss und Bögen sind dieselben Symbole wie in A
  und D, nur größer. Die Nahaufnahme passt zu den Zeichen von 5 und 6 („Was du brauchst“, Schritte)
  und zum Handy mit Glocke im Alarm-Ablauf (4).

## D: aufgeschnittenes Haus mit Router

![Entwurf D](variant-d.png)

**Idee:** Ein Haus mit zwei Stockwerken, aufgeschnitten wie ein Puppenhaus: oben Kinderzimmer und
Elternzimmer, unten der Router; die gepunktete Linie geht von der Kamera über den Router zum Handy,
und nichts führt hinaus.

- **Gut:** Ehrlichstes Bild der Technik: Der Ton läuft über das WLAN zu Hause, nicht direkt. Führt
  ohne Bruch zu den Diagrammen Heimnetz (3) und Internetsperre (11), wo der Router ohnehin die
  Hauptrolle hat.
- **Schwach:** Am vollsten und auf dem Handy am kleinsten: das Handy ist dort etwa 13 Pixel breit,
  das Schloss kaum zu erkennen. Für die Tapo-Seite erzählt es mehr, als die Seite an der Stelle
  braucht (der Router ist dort kein Thema).
- **Für die anderen Grafiken:** Liefert das Router-Symbol. Für 3 und 11 würde ich genau dieses
  Haus nehmen, dort mit den Ziffern aus B.

## Wie die Zeichen weiterleben

| Grafik (Nr. in #207) | Was sie aus diesen Entwürfen nimmt |
|---|---|
| 3 Heimnetz ohne Cloud | Haus aus A oder D, `camera`, `router`, `phone`, Ziffern wie in B, Wolke durchgestrichen |
| 4 Ablauf des Alarms | `camera`, `phone` (Schloss durch Glocke ersetzt, rot nur dort), Ziffern wie in B |
| 5 Was du brauchst | `camera`, `router`, `phone` einzeln, als Striche wie in B, damit sie hell und dunkel umschalten |
| 6 Schritte als Streifen | dieselben Striche wie 5, dazu Schlüssel, Stecknadel, Glocke |
| 11 Internetsperre mit Uhrzeit | Haus aus D, Router in der Wand, Sperrbalken, Uhr |
| 19 Vorschaubild 1200 × 630 | Vorstellungsgrafik; später je Seite auch dieses Bild |

## Empfehlung

**C für Nr. 1, mit den gefüllten Zeichen aus A, C und D als gemeinsamer Bildsprache.**
C zeigt das, worum es auf der Tapo-Seite geht, am direktesten und ist als einziger Entwurf auf dem
Handy wirklich gut lesbar. Die Szenen und Diagramme (3, 4, 11) würde ich im Stil von A und D
zeichnen (Haus, Nachtblau, Flächen), mit den Ziffern-Marken aus B; die kleinen Piktogramme (5, 6)
als Striche wie B. Wenn dir C zu weit von der Vorstellungsgrafik weg ist, ist A die sichere Wahl.

## So säße das Bild auf der Seite

Tapo-Seite (`de/tapo-ton-bei-gesperrtem-handy.html`, `tapo-sound-with-phone-locked.html`), direkt
nach dem Einleitungsabsatz unter der Überschrift und vor der Sprungzeile. Auf der Startseite nach
dem Einleitungsabsatz, vor den drei Kacheln. Als erstes Bild der Seite ohne `loading="lazy"`.
Die Datei wäre `site/img/scene-locked.svg`.

```html
<figure class="scene">
  <img src="../img/scene-locked.svg" width="664" height="374"
    alt="Zeichnung: Auf dem Nachttisch steht ein gesperrtes Handy am Ladekabel und spielt den Ton aus dem Kinderzimmer. Dort steht die Kamera auf einem Regal, abseits vom Kinderbett. Die Verbindung bleibt im Haus.">
  <figcaption>Das Handy ist gesperrt, der Ton aus dem Kinderzimmer läuft weiter. Die Verbindung
    bleibt in deinem Heimnetz.</figcaption>
</figure>
```

Englisch:

```html
<figure class="scene">
  <img src="img/scene-locked.svg" width="664" height="374"
    alt="Drawing: a locked phone stands on its charger on the nightstand and plays the sound from the child's room. There the camera stands on a shelf, away from the cot. The connection stays inside the home.">
  <figcaption>The phone is locked, and the sound from the child's room keeps playing. The
    connection stays in your home network.</figcaption>
</figure>
```

Dazu im CSS: `.scene img { max-width: 100%; height: auto; }` und ein Abstand wie bei den Karten.
Die Alt-Texte passen zu C; für A, B und D wäre der erste Satz „Zeichnung: Im Kinderzimmer steht eine
Kamera auf einem Regal, abseits vom Kinderbett. Im Zimmer nebenan steht ein gesperrtes Handy …“
(bei D: „… über den Router im Erdgeschoss …“).
