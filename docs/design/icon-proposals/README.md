# App-Icon-Vorschläge (Issue #77)

Fünf Entwürfe, die die bisherigen drei Empfangsbalken mit einem Babyphone-Motiv
verbinden. Alle sind als Adaptive Icon angelegt (108 × 108, Hintergrund-Ebene +
Vordergrund, Wichtiges im mittleren Kreis von 66 dp) und bestehen nur aus
Kreisen, Rechtecken und Pfaden, lassen sich also direkt in ein Android
VectorDrawable übertragen. Jede SVG enthält zusätzlich eine ausgeblendete,
einfarbige Ebene `monochrome` für die Themed Icons ab Android 13.

![Übersicht](overview.png)

Die Übersicht zeigt jeden Vorschlag als Quadrat mit Safe-Zone, mit Kreis- und
Squircle-Maske, einfarbig und in 48 px neben dem aktuellen Icon.

| Nr. | Name | Idee | Schwäche |
|-----|------|------|----------|
| 01 | Mond & Balken | Die bekannten Balken steigen neben einer Mondsichel auf: das heutige Icon, nur eindeutig „Nacht“. | Sagt „Schlaf“, aber nicht ausdrücklich „Baby“; die Balken werden klein. |
| 02 | Kinderwagen | Das Verdeck eines Kinderwagens besteht aus Funkwellen, das Baby „sendet“. | Am detailreichsten; klein erinnert der Umriss entfernt an einen Einkaufswagen, und aus den Balken werden Wellen. |
| 03 | Schlafgesicht | Ein schlafendes Babygesicht mit geschlossenen Augen, daneben zwei Funkwellen. | Das Gesicht dominiert, die Verbindung zu den Balken ist nur noch die Welle. |
| 04 | Wellenmond | Eine Mondsichel, in deren Innenseite Funkwellen liegen: Nacht und Empfang in einer Form. | Ohne Kinder-Motiv; die Wellen sind klein und verschwimmen bei 48 px etwas. |
| 05 | Teddy mit Balken | Ein Teddykopf, aus dessen Gesicht die drei Balken ausgeschnitten sind. | Kann auch als „Statistik-Bär“ gelesen werden; der Teddy hat kein Gesicht. |

Farben: Hintergrund `#1A237E` und Balken `#E8EAF6` wie im aktuellen Icon,
dazu ein warmes Mondlicht `#FFD180` (bzw. `#D7B899` für den Teddy).
Alles ist selbst aus Grundformen gezeichnet.
