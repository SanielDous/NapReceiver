# NapReceiver: Babyphone-App für Android (Spezifikation)

Stand: 12.12.2026 (Entwurf)

**Für neue Leser:** Die Abschnitte 1 bis 14 sind die eigentliche Spezifikation. Abschnitt 16 fasst die Erkenntnisse aus der Vorarbeit zusammen, Abschnitt 19 nennt die Quellen. Die Abschnitte 15, 17 und 18 (Ausgangslage, angrenzende Vorhaben, Arbeitsstand) werden außerhalb des Repositorys geführt. Offene Fragen und nächste Schritte stehen in den Issues.

## 1. Ziel

Eine schlanke Android-App, die den RTSP-Stream einer IP-Kamera im lokalen Netz abspielt und sich wie ein Babyphone verhält:

- Bei geöffneter App: Video und Ton.
- Bei geschlossener App oder gesperrtem Bildschirm: nur Ton, dauerhaft im Hintergrund.
- Ein Ausfall der Verbindung wird nie zu unbemerkter Stille, sondern löst einen Alarm aus.

Die App ist ein reines Empfangsgerät für eine RTSP-Kamera mit den Funktionen, die ein gewöhnliches Babyphone auch hat. Sie steuert keine Kamera, wertet nichts aus und hängt von keinem weiteren Dienst ab.

Der dritte Punkt ist der Grund, die App selbst zu bauen. Er hat bei allen Abwägungen Vorrang vor Komfort und Funktionsumfang.

## 2. Nicht-Ziele (Version 1)

- Keine Schrei- oder Bewegungserkennung, weder in der App noch vorerst außerhalb. Ein dafür angedachter eigener Dienst, etwa mit Home Assistant, ist verschoben.
- Kein Gegensprechen, keine Aufnahme, keine Kamerasteuerung. Dafür bleibt die App des Kameraherstellers.
- Kein Zugriff von außerhalb des Heimnetzes, keine Cloud, kein Konto.
- Keine Werbung und keine Bezahllogik in Version 1 (M4). Veröffentlicht wird sie aber, und zwar nur über Google Play (E8, Abschnitt 12.3).
- Keine gleichzeitige Wiedergabe mehrerer Kameras. Das Datenmodell und die Einstellungen kennen aber von Anfang an mehrere Kameras.

## 3. Rahmenbedingungen

| Punkt | Festlegung |
|---|---|
| Kamera | Tapo C110, RTSP auf Port 554, `stream1` (hoch) und `stream2` (niedrig) |
| Formate der Kamera | Video H.264, Audio G.711 A-law (PCMA, 8 kHz, mono) |
| Netz | Nur lokales WLAN. Die Kamera hat keinen Internetzugang (nur NTP). |
| go2rtc | Optional. Die App muss ohne go2rtc direkt an der Kamera funktionieren. |
| Verbindungslimit | Die Kamera erlaubt nur wenige gleichzeitige RTSP-Verbindungen. Die App hält höchstens eine Verbindung offen. |
| Geräte | Android-Handys als Empfänger; Referenzgeräte siehe Abschnitt 4 |

## 4. Technische Grundentscheidungen

1. **Sprache und UI:** Kotlin, Jetpack Compose, eine Activity.
2. **Player:** AndroidX Media3 (ExoPlayer) mit dem RTSP-Modul.
3. **Kapselung:** Der Player liegt hinter einer eigenen Schnittstelle (`StreamPlayer`). So bleibt libVLC als Ersatz möglich, falls ein Format oder eine Kamera mit Media3 nicht läuft.
4. **Hintergrundbetrieb:** Ein `MediaSessionService` als Foreground-Service vom Typ `mediaPlayback` besitzt den Player. Die Activity verbindet sich nur mit ihm und zeigt das Bild an.
5. **Transport:** RTP immer über TCP (interleaved). UDP ist nicht wählbar (E23).
6. **Android-Versionen:** Unterstützt und automatisch getestet werden immer die letzten drei Hauptversionen, derzeit Android 15, 16 und 17 (API 35, 36, 37). Die Ziel-API ist die jeweils aktuelle. Die technische Mindestversion liegt bei Android 13 (API 33): Dort ist die App installierbar und soll laufen, wird aber nicht automatisch geprüft. Mit jeder neuen Android-Version rückt die Matrix nach.
7. **Referenzgeräte:** Zwei Pixel 10 mit Android 17. Pixel-Geräte beenden Hintergrund-Apps vergleichsweise zurückhaltend. Die Hersteller-Hinweise (O9) lassen sich daran nicht prüfen und brauchen Rückmeldungen fremder Nutzer.

## 5. Funktionale Anforderungen

### 5.1 Stream-Konfiguration

- **F1** Der Nutzer legt eine Kamera an mit: Name, Haupt-URL (RTSP), Benutzername, Passwort. **Kamera-Seite (Entscheidung vom 12.12.2026, Issue #93):** Die Seite folgt dem Weg, der am wenigsten Tipparbeit braucht: zuerst „Kameras im Netz suchen“ (5.8), dann Benutzername und Passwort, dann „Kamera nach ihren Streams fragen“ (F37), erst danach unter der Überschrift „Von Hand“ Name, Stream-Adresse und Stream-Adresse für den Hintergrund; es folgen „Verbindung testen“, die Einstellungen der Kamera (S6) und „Speichern“. Wer die Suche nutzt, muss keinen Pfad von Hand ergänzen. Die Frage nach den Streams braucht die Adresse der Kamera: Die Suche trägt sie ein, sonst wird sie unter „Von Hand“ getippt; solange keine Adresse eingetragen ist, ist der Knopf gesperrt und ein Satz sagt, woher die Adresse kommt. Nach der Suche sagt ein Satz, dass die Adresse eingetragen ist und jetzt Benutzername, Passwort und die Frage nach den Streams folgen; nach der Auswahl der Streams sagt ein Satz, dass die Adressen unten eingetragen sind. Das Passwortfeld hat einen Augen-Knopf („Passwort anzeigen“ / „Passwort verbergen“), der nur die Darstellung umschaltet; das Passwort steht weiterhin nicht im gespeicherten Zustand der Seite (F4), und beim Neuaufbau der Seite ist es wieder verborgen. „Zurück“ steht oben links als Pfeil, wie in den Einstellungen und der Einrichtung. Hat der Nutzer etwas geändert und nicht gespeichert, fragen der Pfeil und die Zurück-Taste von Android „Änderungen verwerfen?“ mit „Verwerfen“ und „Weiter bearbeiten“; ohne Änderung geht es ohne Frage zurück. Als Änderung zählt, was sich am Gespeicherten ändern würde; steht eine Adresse wieder so da wie beim Öffnen, gelten auch die Kennung nach F38 und „Im Hintergrund nur Audio anfordern“ wieder wie gespeichert (das Ergebnis des Tests gehört zu genau diesen Adressen, F10b), sodass eine zurückgenommene Eingabe keine Änderung ist. Läuft die Überwachung, lassen sich die Felder wie bisher bearbeiten, aber nicht speichern; die Frage sagt dann, dass sich die Änderung erst nach dem Beenden der Überwachung speichern lässt, etwa über die Benachrichtigung. Ertönt ein Alarm, während die Kamera-Seite offen ist, steht oben unter dem Titel der rote Knopf „Alarm bestätigen“ der Startseite, und eine offene Tastatur schließt sich, damit er zu sehen ist; niemand muss die Seite und seine Eingaben dafür verlassen. Hat eine gefundene Kamera keinen Namen, trägt die Suche ihr Modell ein, sonst „Kamera“; der Name lässt sich unter „Von Hand“ ändern. Solange ein Alarm ertönt, steht nichts vor diesem Knopf: Die Fragen der Seite („Änderungen verwerfen?“, „Kamera löschen?“), die Suche nach Kameras und die Liste der Streams schließen sich und öffnen sich erst nach dem Bestätigen wieder; die Eingaben bleiben, und der nächste Weg hinaus fragt wieder. Ein Tipp auf die Erinnerung nach einem Neustart (14.3), der die Überwachung starten soll, verlässt die Seite auf demselben Weg wie der Pfeil (Issue #93): Ohne Änderung geht es gleich auf die Startseite; mit ungespeicherten Änderungen kommt erst die Frage „Änderungen verwerfen?“, mit dem Satz, dass die Überwachung nach den üblichen Prüfungen startet, sobald die Seite mit Speichern oder Verwerfen verlassen wird, und dass Löschen nichts startet. „Weiter bearbeiten“ lässt Seite und Eingaben stehen; der Start wartet, bis die Seite mit Speichern, Verwerfen oder ohne Änderung verlassen wird, und läuft dann wie ein Tipp auf die Erinnerung auf der Startseite, mit den Prüfungen vor dem Start. Nach „Kamera löschen“ startet nichts: Die Kamera, die der Tipp meinte, ist weg. Der wartende Start gilt nur für diesen Besuch der Seite und wird nicht gespeichert; endet der Prozess vorher, startet nichts, und der Satz verspricht nichts darüber hinaus. Solange ein Alarm ertönt, öffnet ein Tipp keine Frage und startet nichts, und ein wartender Start entfällt: Ein Start würde den Alarm nach F41 beenden, bevor ihn jemand bestätigt hat. Nach dem Bestätigen steht der Startknopf bereit. Hat der Tipp nichts zu starten (die Überwachung läuft schon, oder es ist keine startbare Kamera gespeichert), bleibt die Kamera-Seite, wie sie ist. Weitere Wege, auf denen die App von selbst von der Kamera-Seite weg wechselt, gibt es nicht: Ein Alarm lässt sie offen, der Hinweis nach F42 wartet, bis die Startseite gezeigt wird, und eine Einstellungsdatei wird nur auf der Seite der Einstellungen eingelesen.
- **F2** Optional gibt es eine zweite URL für den Hintergrundbetrieb (z. B. `stream2` oder ein reiner Audio-Stream aus go2rtc). Ist sie leer, wird die Haupt-URL verwendet.
- **F3** Ein Knopf „Verbindung testen" zeigt an, ob die Verbindung klappt und welche Spuren und Formate der Stream liefert. Scheitert der Test, nennt der Text den Grund und was zu tun ist; die kurzen Ursachen von Karte und Alarmbildschirm bleiben davon unberührt. Gründe: Die Kamera lehnt die Anmeldung ab (RTSP 401; der Text weist auf das Konto der Kamera selbst hin, bei Tapo das „Kamerakonto“); sie kennt den Pfad nicht (RTSP 404; der Text nennt den Knopf „Kamera nach ihren Streams fragen“, wo er auf demselben Bildschirm steht, sonst die Kamera-Seite; nur wenn die Kamera das so beantwortet, andere Kameras antworten auf einen falschen Pfad anders, dann gilt der nächste Grund); sie antwortet, aber der Stream lässt sich nicht lesen (der Text nennt Pfad oder anderen Stream); sie antwortet nicht (eingeschaltet, selbes WLAN, Adresse?), und ist das Handy dabei in keinem WLAN und an keinem Netzwerkkabel (geprüft wie bei der Suche, F36), nennt der Text das fehlende WLAN; der Test läuft auch ohne erkanntes WLAN, weil die Überwachung auch über einen Hotspot oder ein VPN läuft; die Berechtigung für das lokale Netz fehlt (N5a). Ein Stream ohne Ton sagt, dass das Mikrofon der Kamera in der App des Herstellers einzuschalten oder ein anderer Stream zu wählen ist. Die technische Zeile des Players steht nicht im Ergebnis, sondern hinter „Details“ und im Diagnose-Log, ohne Zugangsdaten (F4). TalkBack liest das Ergebnis vor, sobald es erscheint (O11). Speichern oder Testen mit einem fehlerhaften Feld scrollt zum ersten fehlerhaften Feld, und neben dem Knopf steht „Bitte prüfe die rot markierten Felder oben.“
- **F4** Zugangsdaten werden verschlüsselt gespeichert (Android Keystore). Die App schreibt sie nicht ins Log und entfernt sie aus allem, was Kamera und Player ins Log schreiben, soweit sie sie erkennt (Einzelheiten und Grenzen unter N4). Eine Adresse, in der hinter dem Host noch ein `@` steht, gilt als ungültig und wird weder gespeichert noch aus einer Datei eingelesen: Meist ist das ein Passwort mit `/`, `?` oder `#`, das in die Adresse getippt wurde und sonst als Name des Hosts in Fehlermeldungen landen würde. Ein solches Passwort gehört in das Feld für das Passwort; ein `@` im Pfad wird als `%40` geschrieben.

### 5.2 Vordergrund (App sichtbar)

- **F5** Video und Ton der Haupt-URL werden mit möglichst geringer Verzögerung abgespielt.
- **F6** Zoomen und Verschieben per Geste (digital). Zwei Finger vergrößern bis fünffach, ein Finger verschiebt das vergrößerte Bild, soweit es seine Fläche noch füllt. Ein Doppeltipper vergrößert mit einer Hand auf die getippte Stelle, der nächste oder der Knopf „Ganzes Bild" zeigt wieder alles (F8). Das Bild wird dafür in eine TextureView gezeichnet, weil sie sich wie jede andere Ansicht skalieren und beschneiden lässt. Das kostet im Vordergrund mehr Strom als eine SurfaceView; wie viel, ist nicht gemessen. Im Hintergrund ändert sich nichts.
- **F7** Der Bildschirm bleibt an, solange das Video sichtbar ist.
- **F8a Bild-in-Bild (Soll für Version 1):** Das Video läuft als kleines Fenster über anderen Apps weiter. Der Ton läuft dabei wie im Vordergrund. Für den Watchdog und die Spurauswahl zählt Bild-in-Bild als Vordergrund. Passt es nicht in Version 1, rückt es in die nächste, ohne dass sich an der Architektur etwas ändert.
- **F8** Die Oberfläche ist dunkel und nachts mit einer Hand bedienbar. Sichtbar sind: Verbindungsstatus, Tonpegel, Stummschalter, Start/Stopp der Überwachung. **Startseite (Entscheidung vom 12.12.2026, Issue #93):** Oben stehen die Knöpfe „Kamera“, „Einstellungen“ und „Debug“ in einer Zeile, die bei großer Schrift umbricht. Darunter steht klein der Name der Kamera und darunter der Zustand als größte Zeile des Bildschirms; die Gründe, warum man die Kamera nicht hört (Medienlautstärke null mit „Lauter stellen“, Anruf, stumm), folgen direkt darunter, dann Tonpegel und Bild. „Überwachung ist aus“ steht in gedämpfter Schrift auf einer eigenen grauen Fläche und sieht so nie aus wie eine laufende Überwachung; „Verbindet …“ und „Verbunden, Ton kommt an“ stehen in normaler Schrift ohne Fläche; Ausfall, Alarm und die Zustände, in denen man die Kamera nicht hört, stehen in Warnfarbe (8.1, Medienkarte). Ertönt ein Alarm, nachdem die Überwachung geendet hat (F41), steht auch „Überwachung ist aus“ in Warnfarbe, ebenso ohne graue Fläche, solange der Hinweis nach F42 oder die Meldung eines gescheiterten Starts nicht weggeklickt ist; im Querformat kann dieser Hinweis außer Sicht sein. Der Tonpegel ist ein Balken mit der Überschrift „Ton von der Kamera“, ohne Zahl (F30). TalkBack liest zuerst den Zustand, eine Überschrift, dann den Namen der Kamera und die Gründe darunter, dann den Rest (O11). Stummschalten, Beenden mit Rückfrage und „Alarm bestätigen“ stehen unverändert unten (F11). **Alarm auf anderen Bildschirmen:** Ertönt ein Alarm, während die Einstellungen, der Debug-Bildschirm oder die Einrichtung (O8) offen sind, wechselt die App auf die Startseite mit dem Knopf „Alarm bestätigen“. Eine dort offene Frage (etwa „Alle Einstellungen zurücksetzen?“) schließt sich, ohne etwas zu ändern; ein Fenster zur Auswahl einer Datei oder eines Alarmtons, das erst danach antwortet, führt nicht zurück. Das gilt, solange der Alarm ertönt, nicht nur in dem Moment, in dem er beginnt: Einstellungen, Debug-Bildschirm und Einrichtung werden dann nie gezeigt, auch nicht auf dem Weg von der Kamera-Seite zurück in die Einrichtung, und die Knöpfe „Einstellungen“ und „Debug“ der Startseite sind gesperrt, bis der Alarm bestätigt ist. Auch die Prüfungen vor dem Start schließen sich und öffnen sich während eines Alarms nicht. Auf dem Debug-Bildschirm getippte Werte gehen beim Wechsel verloren. Nach dem Alarm bleibt die App auf der Startseite; zurück geht es nur von Hand. Die Kamera-Seite bleibt dagegen offen und zeigt selbst „Alarm bestätigen“ (F1).

### 5.3 Hintergrund (App geschlossen oder Bildschirm gesperrt)

- **F9** Der Ton läuft weiter, solange die Überwachung eingeschaltet ist.
- **F10** Die App fordert im Hintergrund nur die Audiospur an (RTSP-SETUP nur für Audio), damit die Kamera kein Video sendet. Rückfall, falls das nicht geht: Video wird empfangen, aber nicht dekodiert.
- **F10a Ergebnis des Gerätetests (Tapo C110, 08.12.2026):** Die Kamera bestätigt ein SETUP nur für die Audiospur, sendet danach aber keine Daten. Ein nachträgliches Ab- oder Zuschalten einer Spur in der laufenden Sitzung lehnt sie mit „400 Bad Request" ab. Reines Audio direkt von dieser Kamera ist damit nicht möglich. Es gilt der Rückfall: Im Hintergrund bleiben beide Spuren angefordert, das Video wird nicht angezeigt. Die Ausnahme sind Kameras, die den Test aus F10b bestanden haben. Um Daten und Akku zu sparen, wechselt die App im Hintergrund auf die Hintergrund-URL (F2, bei der Tapo `stream2`). Sind beide Adressen gleich, bleibt die Verbindung beim Moduswechsel unverändert und der Ton läuft ohne Lücke weiter; das gilt nicht mit eingeschaltetem „Im Hintergrund nur Audio anfordern" (F10b). Ein reiner Audio-Stream bleibt über go2rtc möglich.
- **F10b Voreinstellung und Kameratest (Entscheidung vom 10.12.2026, Issue #9):** Weil nicht jede Kamera reines Audio liefert, ist die Anforderung nur der Audiospur in der Voreinstellung aus. Beim Einschalten prüft die App mit einem kurzen Test, ob die ausgewählte Kamera dabei Ton sendet, und schaltet die Einstellung nur dann ein. Der Test läuft nur, solange keine Überwachung läuft; während der Überwachung ist die Einstellung gesperrt, mit einem Hinweis warum. Das Ergebnis gilt für die Kamera und wird mit ihr gespeichert (S6). Beim Einschalten nennt die App die Grenze: Ändert die Kamera später ihr Verhalten, etwa nach einem Firmware-Update, wiederholt die App den Test nicht von selbst. Kommt im Hintergrund dann kein Ton, meldet der Watchdog das als Ausfall. Der Test fordert nur die Audiospur an und gilt als bestanden, wenn danach drei Sekunden lang Ton läuft. Er prüft die Adresse, die im Hintergrund verwendet wird, auch bei einer noch nicht gespeicherten Kamera; wird eine Adresse geändert, ist die Einstellung wieder aus. Die Spurauswahl wechselt nur zusammen mit einer neuen Verbindung, weil Kameras eine Änderung in der laufenden Sitzung ablehnen (F10a). Mit der Einstellung ist deshalb jeder Wechsel zwischen Vorder- und Hintergrund eine neue Verbindung, auch bei gleichen Adressen, mit der Tonlücke aus F13. Umgesetzt mit Issue #27.
- **F10c Kein Dekodieren im Hintergrund (Entscheidung vom 10.12.2026, Issue #17):** Wird das Bild nicht gebraucht, weil die App nicht sichtbar ist, dekodiert sie das Video nicht. Das beginnt zusammen mit dem Wechsel auf den Hintergrund-Stream, also 10 Sekunden nach dem Verlassen der App. Die Videospur bleibt angefordert, weil manche Kameras bei reiner Audio-Anforderung nichts senden (F10a); die Videodaten werden ungelesen verworfen. Bei Kameras mit bestandenem Test aus F10b wird sie im Hintergrund gar nicht erst angefordert. Das ist keine Einstellung; die einzige Ausnahme ist F11a. Beim Öffnen der App wird der Decoder neu angelegt. Am Testgerät war das Bild dabei sofort wieder da (Abschnitt 8.1). Nicht am Gerät geprüft ist der Fall gleicher Adressen für Vorder- und Hintergrund: Dort setzt der Decoder in der laufenden Sitzung wieder ein, und es ist offen, ob der Ton dabei kurz aussetzt (F13).
- **F11** Eine dauerhafte Benachrichtigung zeigt Status, Tonpegel und die Aktionen „Stumm schalten" und „Beenden". Der Tonpegel ist ein Balken mit fünf Stufen ab −60 dBFS; er zeigt den lautesten Wert der letzten 5 Sekunden und wird nur neu geschrieben, wenn er sich ändert. Stummschalten und Beenden fragen in der Benachrichtigung nach, bevor sie wirken (Abschnitt 8.1, Medienkarte). Wo Android statt der Medienkarte die einfache Benachrichtigung zeigt, hat sie denselben Titel wie die Karte (den kurzen Zustand, nie ein festes „Überwachung läuft“) und darunter dieselben Angaben. Ihr Knopf „Beenden“ fragt wie die Karte: Der Text wird zu „Überwachung beenden? Tippe auf „Bestätigen“.“, die Knöpfe zu „Abbrechen“ (an der Stelle von „Beenden“) und „Bestätigen“; ohne Antwort nach 5 Sekunden ist alles wie vorher. Während des Alarms und der Sperre von 8 Sekunden danach hat sie keinen Knopf; bestätigt wird der Alarm über seine eigene Benachrichtigung. Der Knopf „Beenden“ in der App selbst fragt ebenfalls nach (Entscheidung vom 12.12.2026, Issue #93): „Überwachung beenden?“ mit „Danach hörst du die Kamera nicht mehr, und es gibt keinen Alarm.“ und den Knöpfen „Beenden“ und „Weiter überwachen“. Er ist umrandet wie „Stumm schalten“, nicht gefüllt, und steht mit mehr Abstand daneben. Während eines Alarms bleibt der rote Knopf „Alarm bestätigen“ der auffälligste; „Beenden“ steht weiter darunter und fragt genauso. Beginnt ein Alarm, während die Frage offen ist, schließt sie sich, damit sie den Knopf zum Bestätigen nicht verdeckt; endet die Überwachung auf anderem Weg, schließt sie sich ebenfalls.
- **F11a Bild in der Benachrichtigung (später, Issue #17):** Auf Wunsch holt die App im Hintergrund etwa einmal pro Minute ein einzelnes Bild und zeigt es in der Benachrichtigung. Dafür wird der Decoder kurz eingeschaltet, als Ausnahme von F10c. Das Einschalten darf den Ton nicht unterbrechen; wie das sichergestellt wird, ist beim Entwurf zu klären. Die Funktion ist in der Voreinstellung aus. Beim Einschalten weist die App darauf hin, dass das Bild dann auch auf dem Sperrbildschirm zu sehen ist.
- **F12** Die Überwachung endet nur durch eine bewusste Aktion des Nutzers, nicht durch Wischen der App aus der Übersicht.

### 5.4 Wechsel zwischen den Modi

- **F13** Beim Wechsel darf der Ton höchstens 2 Sekunden aussetzen.
- **F14** Während des Wechsels löst der Watchdog keinen Alarm aus.
- **F15** Es wird nie eine zweite Verbindung geöffnet, bevor die erste geschlossen ist (Verbindungslimit der Kamera).

### 5.5 Wiederverbindung

- **F16** Bei jedem Fehler verbindet sich die App selbstständig neu. Wartezeiten: 1, 2, 4, 8 Sekunden, danach alle 10 Sekunden ohne Ende. Der Aufbau der TCP-Verbindung zur Kamera gibt nach 5 Sekunden ohne Antwort auf und zählt dann als gescheiterter Versuch. Ohne diese Grenze wartet er bei einer Adresse, die Pakete wortlos verschluckt, so lange, wie das System es zulässt (unter Linux rund zwei Minuten), und zwar im Wiedergabe-Thread des Players: Jedes Beenden und der nächste Versuch warteten dahinter, auch wenn die Kamera längst wieder da war. Hat der Name der Kamera mehrere Adressen (etwa IPv6 und IPv4, RTSP aber nur auf einer), versucht die App alle in der Reihenfolge des Systems, wie es Android ohne Grenze auch tut. Die 5 Sekunden gelten für den ganzen Versuch, damit er im Zeitfenster bleibt, das der Watchdog einem Versuch gibt: Jede Adresse bekommt einen gleichen Teil der verbleibenden Zeit, mindestens 1 Sekunde, und eine Adresse, die sofort ablehnt, lässt ihre Zeit den übrigen. Läuft die Grenze ab, ist das kein Fehler des Players, sondern ein Versuch ohne Antwort: Die Ursache heißt „Die Kamera antwortet nicht“, gleich ob zuerst die Grenze oder die Erkennungszeit abläuft.
- **F17** Wechselt das WLAN oder kommt es zurück, wird sofort ein neuer Versuch gestartet.
- **F18** Nach erfolgreicher Wiederverbindung läuft die Überwachung ohne Zutun weiter.
- **F18a** Schlägt der Verbindungsaufbau wiederholt fehl, obwohl die Kamera im Netz erreichbar ist, zeigt die App den Hinweis „Möglicherweise sind zu viele Geräte mit der Kamera verbunden". Eine eigene Erkennung des Limits gibt es nicht. Der Wortlaut wird nach P10 überprüft.

### 5.6 Watchdog und Alarm

Der Watchdog läuft im Service und bewertet laufend den Zustand.

**Zustände**

| Zustand | Bedeutung |
|---|---|
| Aus | Überwachung ist ausgeschaltet |
| Verbindet | Erster Verbindungsaufbau bis zum ersten Ton, oder Moduswechsel (in der App „Verbindet …“) |
| Verbunden | Audiodaten kommen an (beim ersten Mal in einem Lauf: dekodierter Ton kam an, F22a) |
| Unterbrochen | Keine Audiodaten, Wiederverbindung läuft, Schonfrist läuft |
| Alarm | Schonfrist abgelaufen, Nutzer wird geweckt |

**Auslöser für „Unterbrochen"**

- **F19** Der Watchdog stützt sich auf zwei Signale:
  - **Datenfluss:** Seit 5 Sekunden sind auf der Verbindung keine Daten angekommen. Das gilt für jedes Format. Gemessen wird mit dem Verkehrszähler der App (8.1, P9); er zählt jedes Byte, auch die Antwort einer Adresse, die die Verbindung ablehnt. Als Daten des Streams zählen die Bytes deshalb nur, solange der Versuch seine Sitzung hat: ab dem Moment, in dem der Player die Spuren kennt, bis zum nächsten Versuch, zu einem Fehler des Players oder zum Ende des Streams. Schließt die Kamera die Verbindung, meldet Media3 keinen Fehler, sondern das Ende des Streams; auch das beendet die Sitzung. Die Spuren erfährt er (Media3 1.11.1) aus der Antwort auf DESCRIBE, also vor SETUP und PLAY. Vorher zählten auch abgelehnte Versuche und fremder Verkehr der App; zwei Ablehnungen im passenden Abstand ließen den Zustand auf „Verbunden“ springen, ohne dass Ton kam, und nach einem Ausfall hielt solcher Verkehr bei Formaten ohne Dauersendung den Alarm auf. Bekannte Grenze: Eine Kamera, die DESCRIBE beantwortet und dann hängt, gilt bis zum Fehler des Players als Sitzung, und in dieser Zeit zählt jedes empfangene Byte der App, auch fremdes; ebenso eine Verbindung, die nach dem Start der Wiedergabe hängt, ohne geschlossen zu werden. Für durchgehend sendende Formate ändert das nichts, weil dort der Audiofortschritt entscheidet.
  - **Audiofortschritt:** Bei durchgehend sendenden Formaten (G.711, also PCMA und PCMU) zusätzlich: Seit 5 Sekunden sind keine dekodierten Audiodaten angekommen.
- **F19a** Bei Formaten, die bei Stille nichts senden können (z. B. Opus oder AAC mit Sprechpausen-Unterdrückung), prüft die App den Datenfluss und stellt der Kamera regelmäßig eine RTSP-Rückfrage. Bleibt die Antwort aus, gilt die Verbindung als unterbrochen. Das gilt für eine Verbindung, die schon steht. Das erste „Verbunden" eines Laufs verlangt auch bei diesen Formaten dekodierten Ton (F22a), denn zum Datenfluss zählen auch die Antworten der Kamera auf die Anmeldung.
- **F20** Der Player meldet einen Fehler.
- **F21** Das WLAN ist getrennt. Es gibt keine Sonderbehandlung für das Verlassen des WLAN: Wer mit dem Handy außer Reichweite geht, bekommt nach der Schonfrist denselben Alarm wie bei jedem anderen Ausfall.

**Alarm**

- **F22** Dauert „Unterbrochen" länger als die Schonfrist (Standard 30 Sekunden, einstellbar 10 bis 120), wechselt der Zustand zu „Alarm".
- **F22a** Kam seit dem Start der Überwachung noch nie eine Verbindung zustande, gibt es keinen Alarm. Bei falschen Zugangsdaten, fehlender Audiospur oder fehlender Netz-Berechtigung endet die Überwachung sofort, sonst nach der Schonfrist (gerechnet ab dem Start). In beiden Fällen meldet die App deutlich, dass die Überwachung nicht gestartet ist, auch wenn sie nicht im Vordergrund ist. Deutlich heißt hier: die Benachrichtigung „Die Überwachung läuft nicht“ mit „<Ursache>. Die Überwachung wurde nicht gestartet. Tippe, um die App zu öffnen.“ und der Hinweis auf der Startseite der App, der die Ursache ebenfalls nennt, bis er geschlossen oder die Überwachung neu gestartet wird. Die Benachrichtigung erscheint im Kanal der Alarme oben auf dem Bildschirm, ohne eigenen Ton; sie bleibt, bis sie angetippt oder weggewischt wird, und ein Tipp öffnet die App. Es gibt bewusst keinen Ton und keine Vibration: Wer die Überwachung gestartet hat, steht womöglich noch im Zimmer des Kindes. Treten dieselben Fehler auf, nachdem der Stream schon lief, sind sie ein normaler Ausfall mit Alarm.
  - **Wann eine Verbindung zustande kam (Issue #102):** Erst wenn dekodierter Ton ankam, bei jedem Format. Antworten der Kamera auf die Anmeldung, Bild ohne Ton oder sonst empfangene Daten genügen nicht; bis dahin heißt es „Verbindet …“, nie „Verbunden". Kommt der erste Ton erst nach der Erkennungszeit, gilt wie nach einem Ausfall F22b. Antwortet die Kamera, sendet aber bis zum Ende der Schonfrist keinen Ton, endet die Überwachung ohne Alarm mit „Die Kamera sendet keinen Ton“; kam gar nichts von ihr, wie bisher mit der Ursache des Fehlers (etwa „Die Kamera antwortet nicht“). „Geantwortet“ heißt dabei: Die Beschreibung des Streams ist angekommen, die Antwort auf DESCRIBE (F19, Datenfluss). Eine Kamera, die die Verbindung annimmt und OPTIONS beantwortet, aber nie DESCRIBE, endet deshalb mit „Die Kamera antwortet nicht“. Eine Wiederaufnahme nach dem Tod des Prozesses (F41) ist kein Start in diesem Sinn: Der Stream lief schon, und sie kehrt wie nach jedem Ausfall zurück.
- **F22b** Nach einem Ausfall gilt die Verbindung erst wieder als „Verbunden", wenn 3 Sekunden lang durchgehend Ton ankam. Einzelne Pakete setzen die Schonfrist nicht zurück. Läuft beim Ablauf der Schonfrist gerade eine solche Erholung, wartet der Alarm deren Ausgang ab.
- **F22c** Ein Moduswechsel, der nicht innerhalb der Erkennungszeit wieder Ton liefert, wird zu „Unterbrochen", gerechnet ab Beginn des Wechsels. Moduswechsel während „Unterbrochen" oder „Alarm" setzen die Schonfrist nicht zurück.
- **F23** Der Alarm spielt einen lauten Ton über den Alarm-Kanal des Geräts, unabhängig von der Medienlautstärke, und vibriert. Er durchbricht „Nicht stören". Der Alarm ertönt immer über den Lautsprecher des Handys, auch wenn Kopfhörer oder ein Bluetooth-Gerät verbunden sind, und zusätzlich über das verbundene Gerät.
- **F24** Der Alarm zeigt eine Vollbild-Benachrichtigung mit der Ursache (z. B. „Kamera nicht erreichbar seit 45 s"). Der Alarmbildschirm nennt die Dauer in Minuten und Sekunden („Seit 12 min 34 s“, ab einer Stunde „Seit 1 h 5 min“). Der Knopf „Alarm bestätigen“ steht fest am unteren Rand und scrollt nie weg; der übrige Inhalt scrollt darüber, damit der Knopf auch im Querformat und mit großer Schrift erreichbar bleibt. Die Meldung „Verbindung ist wieder da“ nennt die Dauer auf dieselbe Weise („Die Verbindung war 1 min 5 s unterbrochen.“), in der Benachrichtigung und in der App.
- **F25** Der Alarm läuft, bis der Nutzer ihn bestätigt. Kommt die Verbindung vorher zurück, verstummt der Ton, die Benachrichtigung „Die Verbindung war X unterbrochen." bleibt stehen, die Dauer wie auf dem Alarmbildschirm (F24), also etwa „42 s“ oder „1 min 5 s“. Ist das Verstummen abgeschaltet (E1), erscheint der Text in der Alarm-Benachrichtigung, die ihren Knopf zum Bestätigen behält; nach dem Bestätigen bleibt er als gewöhnliche Benachrichtigung stehen. Beginnt vorher ein neuer Ausfall, nennt die Alarm-Benachrichtigung wieder dessen Ursache, und kommt die Verbindung danach zurück, sagt sie das wieder. Ein Moduswechsel (F10) ist dabei kein Ausfall und lässt die Benachrichtigung, wie sie ist. Beim Alarm einer Unterbrechung (F41) behält die Benachrichtigung ihren Grund; der Text kommt erst nach dem Bestätigen.
- **F26** Nach dem Bestätigen laufen die Verbindungsversuche weiter. Bleibt die Verbindung weg, wiederholt sich der Alarm nach 5 Minuten.

**Ende des Prozesses (Issue #81)**

Oberfläche und Service laufen im selben Prozess. Stirbt er während der Überwachung, durch einen Absturz irgendwo in der App oder weil Android ihn beendet, kann sich der Alarm nicht selbst auslösen.

- **F41 Wiederaufnahme:** Solange die Überwachung läuft, bittet der Service Android, ihn nach dem Tod des Prozesses neu zu starten (`START_STICKY`, bei jedem Befehl während der Überwachung; danach wie bisher nicht). Android startet ihn ohne Befehl neu oder übergibt einen Befehl (Bestätigen, Stumm) noch einmal, der beim Tod nicht fertig war; beides führt zur Prüfung des Merkers aus 14.3, der alte Befehl selbst wird nicht ausgeführt. Das gilt auch für die Knöpfe der einfachen Benachrichtigung (Beenden, Bestätigen, Abbrechen, F11): Ein solcher Befehl, den Android nach dem Tod noch einmal übergibt, beendet nichts; die Überwachung wird wieder aufgenommen. Eine ordentlich beendete Überwachung findet dabei nichts wieder aufzunehmen. Lief die Überwachung in diesem Start des Handys und hat sie niemand in der App beendet, nimmt der Service sie für dieselbe gespeicherte Kamera mit den gespeicherten Einstellungen wieder auf.
  - **Lücke:** Der Zeitpunkt des Todes ist nach einem bekannten Absturz dessen Zeitpunkt (F43), sonst der späteste mögliche: letztes Lebenszeichen (N7) plus 5 Sekunden Abstand plus 1 Sekunde Spielraum. So kommt nie ein Alarm für eine Lücke, die nicht länger als die Zeit bis zum Alarm gewesen sein kann. Die Lücke ist dafür bis zu 6 Sekunden zu kurz, und wenn das letzte Lebenszeichen vor dem Tod nicht mehr gespeichert wurde, bis zu etwa 11 Sekunden.
  - **Ausfall beim Tod:** Lief beim Tod schon ein Ausfall, behält er seine Uhr. Der Service speichert dazu Beginn, Zeitpunkt der Erkennung und Ursache eines Ausfalls im Merker, wenn er beginnt oder seine Ursache wechselt, und löscht sie, sobald die Verbindung wieder steht (selten, deshalb sofort geschrieben). Nach dem Neustart läuft die Schonfrist ab der Erkennung des alten Ausfalls weiter und wird nicht verlängert; war der Alarm schon fällig (auch ein bestätigter), ertönt er sofort wieder, als gewöhnlicher Alarm mit der Ursache dieses Ausfalls. Die Alarm-Benachrichtigung des toten Prozesses wird beim Neustart entfernt. Der Alarm der Unterbrechung bleibt einer über einen weiteren Tod hinweg: Lief seine Lücke noch, oder hatte ihn niemand bestätigt (im Merker vermerkt, auch wenn die Verbindung schon wieder stand), ertönt er nach dem Neustart sofort wieder und endet nur durch Bestätigen. Stirbt der Prozess beim Wiederaufnehmen, bevor er einmal gelauscht hat, läuft die Lücke vom letzten Lebenszeichen des Laufs weiter, der zuletzt gelauscht hat; ein Absturz dabei zählt, verkürzt die Lücke aber nicht.
  - **Stumm:** Eine Stummschaltung gilt nach dem Neustart nicht mehr; die Überwachung läuft hörbar weiter. Das ist die sichere Seite.
  - **Alarm:** Die Lücke zählt wie ein Ausfall, der zu diesem Zeitpunkt begann. Ist sie schon länger als Erkennungszeit und Schonfrist zusammen, ertönt sofort der Alarm „Überwachung war unterbrochen" mit „Eine Zeit lang wurde nichts überwacht. Sieh nach deinem Kind." Er verstummt nicht mit der Wiederverbindung, auch nicht über einen weiteren Ausfall hinweg, sondern nur durch Bestätigen. Solange er läuft, nennen App, Alarmbildschirm, Benachrichtigung und Medienkarte diesen Grund, auch wenn die Verbindung wieder steht; der Alarmbildschirm zählt dabei keine Sekunden und verspricht keine Wiederverbindung. War die Lücke kürzer, heißt es ruhig „Überwachung wird nach einer Unterbrechung fortgesetzt", ohne Rot. Kommt die Verbindung dann nicht rechtzeitig, ist das ein gewöhnlicher Ausfall: Alarm nach der Schonfrist ab der Erkennung (Zeitpunkt des Todes plus Erkennungszeit, oder die eines Ausfalls, der beim Tod schon lief), mit der Ursache von jetzt und den gewöhnlichen Regeln. Auch während des Alarms der Unterbrechung ersetzt eine Ursache von jetzt (etwa „Keine Netzwerkverbindung") die Unterbrechung; nach dem Bestätigen gilt nur noch die Ursache von jetzt. Kommt keine Verbindung zustande, ist das nie ein gescheiterter Start (F22a).
  - **Meldung:** Erst wenn die Verbindung wieder steht, erscheint „Die Überwachung war etwa N s (oder min) unterbrochen und läuft wieder", gemessen vom Beginn der Lücke (oder des Ausfalls, der beim Tod schon lief) bis der Ton wieder da ist, auch als Hinweis in der App (F25); bei einem bekannten Absturz mit „Die App war nach einem Fehler beendet" (Kanal „Überwachung fortgesetzt", normale Wichtigkeit, abschaltbar; ohne Ton, solange der Alarm läuft).
  - **Neustart des Handys:** Er ist kein Tod des Prozesses. Erkannt an der Zahl der Starts des Handys (`Settings.Global.BOOT_COUNT`), sonst an der Uhr seit dem Start, die zurückspringt. Er bleibt Sache von 14.3.
  - **Schleife:** Ein Tod zählt als „in Folge", wenn der Lauf davor kürzer als 3 Minuten lebte, gleich wie lange Android bis zum Neustart wartete. Die Zählung steht auf dem Speicher, bevor der Service irgendetwas versucht; stirbt er schon beim Wiederaufnehmen, vor dem ersten Lebenszeichen, zählt das als Tod in Folge. Nach dem dritten Absturz in Folge (mit Notiz nach F43) oder dem sechsten Tod in Folge ohne Absturz (Android hat den Prozess beendet und wartet selbst jedes Mal länger) nimmt der Service die Überwachung nicht mehr auf. Ein Lauf, der länger lebt, setzt die Zählung zurück; ein Start durch den Nutzer ebenso.
  - **Ende ohne Wiederaufnahme:** Nach einer solchen Schleife oder ohne gespeicherte Kamera ertönt der echte Alarm „Überwachung beendet" (Alarm-Kanal, wie F23, ohne Stream), bis der Nutzer ihn bestätigt. Schon mit dem Alarm erscheint, ohne eigenen Ton, die Benachrichtigung „Überwachung unerwartet beendet"; sie bleibt nach dem Bestätigen. Ein Tipp darauf startet die Überwachung auf dem Weg des Startknopfs, mit den Prüfungen vor dem Start. Wegwischen der App beendet diesen Alarm nicht. Stirbt der Prozess während dieses Alarms, startet Android den Service wieder (`START_STICKY` bis zum Bestätigen), und er ertönt erneut; nach einem Absturz klingelt dann auch die Benachrichtigung von Anfang an selbst. Bestätigen beendet das und wird im Merker vermerkt: Ein zweites Bestätigen oder ein erneut übergebener Befehl findet danach nichts mehr zu tun.
  - **Ohne Service:** Lässt Android den Service nicht in den Vordergrund, klingelt die Benachrichtigung selbst wie ein Wecker: Kanal „Überwachung unerwartet beendet" (hohe Wichtigkeit, Ton als Alarm), wiederholt bis sie gesehen wird, mit dem Alarmbildschirm über der Sperre, soweit Android das erlaubt. Der Alarmbildschirm sagt dabei, was zu tun ist (nach dem Kind sehen und die Überwachung wieder starten), denn ein Tipp auf ihn startet nichts. Bestätigen dort nimmt die Benachrichtigung weg. Öffnen der App macht sie still und führt zum Startbildschirm mit dem Hinweis (F42), außer vom Kamerabildschirm, damit keine Eingabe verloren geht; erst wenn der Startbildschirm den Hinweis zeigt, verschwindet sie. Ertönt ein Alarm des Service, folgt der Alarmbildschirm diesem, gleich in welcher Reihenfolge die beiden Vollbild-Meldungen kommen. Der Ton ist der Alarmton des Handys, nicht der in der App gewählte (F23): Den Ton eines Kanals legt Android beim Anlegen fest, und ohne laufenden Service spielt niemand den gewählten Ton.
  - **Grenzen (Abschnitt 7):** In der Lücke selbst gibt es keinen Alarm. Android startet frühestens nach etwa einer Sekunde neu; nach wiederholten Abstürzen erst nach 30 Minuten und mehr. Stürzt der neu gestartete Service ab, bevor er im Vordergrund ist, versucht Android es nicht erneut. Nach „Beenden erzwingen" und bei hart beendenden Energiesparfunktionen mancher Hersteller startet nichts neu.
- **F42 Hinweis beim Öffnen:** Wird die App geöffnet, während der Merker eine Überwachung aus diesem Start des Handys als laufend zeigt, aber nichts läuft (kein Neustart durch Android, etwa nach „Beenden erzwingen" oder „Aktive Apps → Beenden", oder er wurde abgelehnt), zeigt der Startbildschirm „Die Überwachung läuft nicht mehr. Sie wurde nicht in der App beendet." Der Hinweis bleibt, bis der Nutzer ihn mit „OK" bestätigt oder die Überwachung startet; erst dann wird der Merker gelöscht. Nimmt Android die Überwachung währenddessen wieder auf, verschwindet er. Ein Beenden durch den Nutzer in der App (Knopf, Medienkarte, Benachrichtigung) und ein gescheiterter Start (F22a) löschen den Merker und führen nie zu diesem Hinweis, zur Wiederaufnahme oder zu einer Meldung.
- **F43 Letzter Absturz:** Das Diagnose-Log liegt im Arbeitsspeicher und stirbt mit dem Prozess. Bei einem Absturz schreibt die App deshalb eine Zeile in eine kleine Datei der App: Klasse der Ausnahme und erste Stelle im eigenen Code, nie den Text der Meldung, der eine Adresse oder Zugangsdaten enthalten könnte, dazu Zeitpunkt und Zahl der Starts des Handys (beim Einrichten gelesen, damit der sterbende Thread nur noch schreibt). Die Behandlung durch Android läuft danach unverändert weiter, auch wenn das Schreiben scheitert. Der wieder gestartete Service schreibt die Zeile ins Log und löscht sie. Öffnet jemand die App, ohne dass ein Neustart folgte, schreibt auch sie die Zeile einmal ins Log, lässt sie aber für einen späteren Neustart stehen. Sie verlässt das Handy nur mit dem Log (N4).

**Weitere Warnungen**

- **F27** Beim Start der Überwachung warnt die App, wenn die Medienlautstärke unter einem Mindestwert liegt oder der Ton auf ein Bluetooth-Gerät umgeleitet ist. Steht die Medienlautstärke während der Überwachung auf null (oder ist sie stumm), ist das ein eigener Hör-Zustand neben „stumm“ und dem Anruf: Die Startseite sagt in Fehlerfarbe „Die Medienlautstärke des Handys ist null. Du hörst die Kamera nicht.“, dazu, ob ein Geräusch vibriert (F33a), und bietet „Lauter stellen“ wie die Prüfung vor dem Start (auf den Mindestwert der Warnung, bei abgeschalteter Warnung auf deren Standard). Medienkarte, Benachrichtigung und Startseite sagen es im Zustand: „Verbunden, Lautstärke null“ (8.1, Medienkarte). Gelesen wird die Lautstärke wie bei der Prüfung vor dem Start, also für den Ausgang, auf den der Ton gerade geht (bei verbundenem Kopfhörer oder Bluetooth-Gerät dessen Lautstärke); der Service fragt sie jede Sekunde ab und folgt so den Lautstärketasten und einem Wechsel des Ausgangs. Stumm und Anruf haben Vorrang, weil die App sie selbst gesetzt hat. **Alarmlautstärke:** Steht die Alarmlautstärke des Handys auf null, warnt die Prüfung vor dem Start „Die Alarmlautstärke ist aus“ („Geht die Verbindung zur Kamera verloren, vibriert das Handy nur. Das weckt dich vielleicht nicht.“). Liegt sie unter der Hälfte ihres Maximums, warnt sie „Die Alarmlautstärke ist niedrig“ („Geht die Verbindung zur Kamera verloren, ist der Alarm leise. Das weckt dich vielleicht nicht.“; Entscheidung vom 12.12.2026, Issue #93). Die Grenze von 50 % ist fest. Die Warnung „niedrig“ lässt sich in den Einstellungen abschalten („Warnen, wenn die Alarmlautstärke niedrig ist“, Gruppe „Warnungen vor dem Start“, Standard an, 14.2), für alle, die die Alarmlautstärke mit Absicht leise halten; die Warnung „aus“ bei null kommt immer. Ist „Alarm immer in voller Lautstärke“ an (14.2), entfällt die Warnung „niedrig“: Die App stellt die Alarmlautstärke dann für jeden Alarmton selbst aufs Maximum (Alarm bei Verbindungsverlust, Alarm nach nicht fortgesetzter Überwachung F41, Probealarm der Einrichtung O8). Ausnahmen, in denen nichts hochgestellt wird: Lässt Android den Dienst nach F41 nicht in den Vordergrund, klingelt nur die Benachrichtigung in der eingestellten Alarmlautstärke, und der Warnton der Akkuwarnung (F28) ist kein Alarm. Die Warnung „aus“ bleibt auch mit der Einstellung, weil ein Handy das Hochstellen ablehnen kann; ihr Satz lautet dann „Geht die Verbindung zur Kamera verloren, stellt die App die Alarmlautstärke auf das Maximum. Lässt das Handy das nicht zu, vibriert es nur. Das weckt dich vielleicht nicht.“ Lässt das Handy Apps die Lautstärke gar nicht ändern (Android meldet eine feste Lautstärke), gilt die Ausnahme nicht, denn nichts kann die Alarmlautstärke heben: Unter der Hälfte und bei null steht dann „Die Alarmlautstärke lässt sich nicht erhöhen“ mit dem Satz, dass dieses Handy Apps die Lautstärke nicht ändern lässt, ohne „Lauter stellen“. Sonst bieten beide Warnungen „Lauter stellen“, das die Alarmlautstärke auf 70 % ihres Maximums stellt, also über die Grenze; darunter steht, dass das die Alarmlautstärke des Handys dauerhaft ändert, auch für den Wecker. Dieselbe Regel und dieselben Zeilen gelten im Schritt Probealarm der Einrichtung (O8).
- **F28** Sinkt der Akku des Handys unter 15 % und es hängt nicht am Ladegerät, gibt es eine Warnung mit Ton. Der Service spielt dafür selbst einen kurzen Ton in Alarmlautstärke, ohne Schleife, ohne Vibration und ohne Vollbild; die Warnung ist kein Alarm. Dazu kommen eine Benachrichtigung, eine Zeile in der App und ein Kurzhinweis in der dauerhaften Benachrichtigung. Die Warnung kommt einmal beim Unterschreiten der Grenze. Ab 5 % wiederholt sich der Ton im Abstand der Alarmwiederholung, bis das Handy am Ladegerät hängt. „Am Ladegerät" heißt eingesteckt, auch wenn der Stand noch nicht steigt. Einstecken beendet die Warnung; eine neue kommt erst, wenn der Stand 3 Punkte über der Grenze war oder das Handy am Ladegerät hing. Die Prüfung läuft alle 30 Sekunden.
- **F29** Beim Start prüft die App, ob sie von der Akkuoptimierung ausgenommen ist, und führt sonst zur passenden Einstellung.
- **F29a Hinweis bei langer Stille (Entscheidung vom 10.12.2026, Issue #16):** Kam seit einer einstellbaren Dauer (Standard 30 Minuten) kein Geräusch von der Kamera, zeigt die App einen Hinweis in der App und in der Benachrichtigung, etwa „Seit 30 min ist es bei der Kamera still. Ist ihr Mikrofon an?“. Medienkarte und Benachrichtigung haben nur eine Zeile und zeigen die Kurzform „seit 30 min still“, damit der Pegel daneben Platz behält. Der Hinweis ist kein Alarm: kein Ton, keine Vibration, kein Vollbild. Er verschwindet mit dem nächsten Geräusch. Er lässt sich abschalten. Zweck: Ein Privatmodus der Kamera, ein stummgeschaltetes oder defektes Mikrofon lassen sich am Datenstrom nicht erkennen (Abschnitt 8.1), weil die Verbindung normal weiterläuft. Der Hinweis gilt für jede Kamera. „Geräusch" heißt: Der Pegel liegt über einer Schwelle, die deutlich über dem Ruhewert der Kamera liegt. Die Zeit zählt nur, solange die Verbindung steht. Eine herstellerspezifische Abfrage des Privatmodus wird nicht gebaut.

### 5.7 Ton

- **F30** Eine Pegelanzeige (RMS in dBFS) ist in der App und in der Benachrichtigung sichtbar. Sie zeigt nachts auf einen Blick, dass Ton ankommt. Auf der Startseite ist sie ein Balken unter der Überschrift „Ton von der Kamera“, ohne Zahl (Entscheidung vom 12.12.2026, Issue #93); die Zahl in dBFS zeigt nur der Debug-Bildschirm.
- **F31** Optionale Rauschsperre: Ton unter einer einstellbaren Schwelle wird stummgeschaltet. Der Watchdog arbeitet davon unabhängig auf den Rohdaten.
- **F32** Optionale Verstärkung, da das Mikrofon der Kamera leise ist.
- **F33** Die Überwachung endet nie durch andere Töne. Spielt eine andere App Ton ab (Musik, Video), läuft der Babyphone-Ton standardmäßig hörbar mit. Das Verhalten ist in den Grundeinstellungen mit einem Tipp umschaltbar und zusätzlich direkt aus der Benachrichtigung erreichbar. Bei einem Anruf wird er pausiert und danach von selbst fortgesetzt. Als Anruf gilt jeder Zustand, in dem das Handy klingelt oder telefoniert, auch über eine andere App. Tippt der Nutzer während der Pause auf „Ton einschalten“, schaltet die App den Ton für diesen Anruf ein. Android selbst kann Medienton während eines Telefonats stumm halten; ob er dann hörbar ist, ist am Gerät zu prüfen. Deshalb verspricht die App es nicht: Der Zustand heißt dann „Verbunden, Anruf: Ton eingeschaltet“, nicht „Ton kommt an“, und die App vibriert bei Geräusch je nach Einstellung weiter. Watchdog und Alarm hängen nie davon ab.
- **F33a** Solange der Babyphone-Ton pausiert oder von anderem Ton überdeckt sein kann, meldet die App Geräusche über der Rauschsperren-Schwelle zusätzlich per Vibration. Das gilt besonders während eines Anrufs. Stand der Umsetzung: Die Vibration kommt je nach Einstellung immer, nie oder wenn der Ton aus ist (während eines Anrufs, wenn der Nutzer stumm geschaltet hat, bei Medienlautstärke null), bei Pegeln ab −40 dBFS (erste Annahme, am Gerät zu prüfen) und höchstens alle 4 Sekunden; hält das Geräusch an, nach drei Vibrationen nur noch einmal pro Minute, bis es 10 Sekunden still war. Nicht während eines Alarms. Nicht erkannt wird, wenn der Ton aus anderen Gründen nicht zu hören ist (eigener Lautstärkeregler an Kopfhörer oder Lautsprecher, sehr leise statt null, „Nicht stören“ ohne Medien). Offen: Die Schwelle der Rauschsperre wird noch nicht verwendet, und eine Pause, die sehr lange dauert, wird nicht eigens gemeldet.

### 5.8 Kamerasuche im Netz

Ziel: Eine Kamera wird ohne Kenntnis ihrer Adresse gefunden. Der Nutzer wählt sie aus einer Liste und gibt nur noch Benutzername und Passwort ein.

- **F34 Suche per ONVIF:** Die App sendet eine WS-Discovery-Anfrage (UDP-Multicast an 239.255.255.250, Port 3702) und listet alle Geräte, die antworten, mit Name, Hersteller, Modell und Adresse. Das funktioniert ohne Anmeldung. Als Adresse eines Geräts gilt die, von der seine Antwort kam, und nur innerhalb des eigenen Netzes; was ein Gerät über seine Adresse behauptet, wird nicht geglaubt.
- **F35 Suche per Port-Probe:** Parallel prüft die App alle Adressen des eigenen Subnetzes auf offene RTSP-Ports (554, 8554) und bestätigt Treffer mit einer RTSP-OPTIONS-Anfrage. Das findet auch Kameras ohne ONVIF und funktioniert, wenn Multicast blockiert ist. Bei Netzen größer als /24 wird nur das eigene /24 durchsucht.
- **F36 Richtige Schnittstelle:** Die Suche läuft über die WLAN-Schnittstelle (oder ein Netzwerkkabel) und nie über die Mobilfunkverbindung. Die Suche im eigenen Hotspot-Netz ist ein möglicher späterer Ausbau.
- **F37 Stream-Adresse ermitteln:** Nach der Anmeldung fragt die App die Stream-Adressen per ONVIF ab (`GetProfiles`, `GetStreamUri`). Ohne ONVIF probiert sie die Pfade der Hersteller-Vorlagen (O6) mit RTSP `DESCRIBE` durch (Tapo, Reolink, Hikvision, Dahua), und zwar am RTSP-Port der eingetragenen Adresse und über eine einzige Verbindung. Dabei gilt: Anmeldung nur als Digest, ein Server, der das Passwort selbst verlangt (Basic), wird nicht gefragt; ohne Passwort wird nicht gefragt; nach der ersten abgelehnten oder unbeantworteten Anmeldung hört die App auf, damit kein Konto gesperrt wird; ein Server, der jeden Pfad annimmt, zählt als „nichts gefunden“. Der Nutzer sieht die gefundenen Streams und wählt Haupt- und Hintergrund-Stream. Die Anmeldung geht nur an die Adresse der Kamera im eigenen Netz; aus den Antworten der Kamera werden nur Port und Pfad übernommen. Das Passwort wird nicht im Klartext gesendet, sondern als Digest (WS-Security bei ONVIF, RTSP-Digest bei den Vorlagen).
- **F38 Wiedererkennen:** Die App speichert zu jeder Kamera ein Merkmal, das die Adresse überdauert (ONVIF-Gerätekennung). Schlägt die Verbindung fehl, weil sich die Adresse geändert hat, sucht die App die Kamera selbst neu und verbindet sich. Der Nutzer muss nach einem Netzwechsel nichts eingeben. Im Einzelnen: Die Kennung kommt aus der Kamerasuche; bei einer von Hand angelegten Kamera fragt der Service die Kamera nach der ersten Verbindung direkt danach, ohne andere Geräte zu fragen. Nach drei Fehlversuchen in Folge prüft der Service zuerst, ob an der alten Adresse noch ein RTSP-Dienst antwortet; dann ist die Kamera nicht umgezogen. Sonst stellt er eine ONVIF-Suchanfrage (3 Sekunden). Die Abstände zwischen den Anfragen wachsen (15, 30, 60 Sekunden, danach 5 Minuten); keine Anfrage, wenn die Kamera antwortet und die Anmeldung ablehnt, oder wenn das Handy in keinem Heimnetz ist. Antwortet die Kennung von genau einer Adresse im eigenen Netz, versucht er es dort. Melden sich mehrere Adressen mit der Kennung, glaubt er keiner. Erst wenn von der neuen Adresse Ton kommt, speichert er sie und meldet den Umzug mit alter und neuer Adresse. Kommt nach zwei Versuchen nichts oder lehnt die neue Adresse die Anmeldung ab, kehrt er zur gespeicherten Adresse zurück. Watchdog, Verbindungsversuche und Alarm laufen währenddessen unverändert weiter; Antworten anderer Geräte auf die Suchanfrage zählen nicht als Daten der Kamera. Kameras, die mit einem Namen statt einer IPv4-Adresse gespeichert sind, werden nicht umgezogen. Bekannte Grenze: Antwortet bei ausgeschalteter Kamera ein anderes Gerät mit derselben Kennung und demselben Passwort, spielt die App dessen Ton und meldet den Umzug.
- **F39 Dauer und Rückmeldung:** Die Suche zeigt Treffer sofort an und endet nach höchstens 10 Sekunden. Findet sie nichts, bleibt die manuelle Eingabe.
- **F40 Zurückhaltung:** Gesucht wird nur auf Wunsch des Nutzers oder nach F38, nie dauerhaft im Hintergrund. Die App sendet bei der Suche keine Zugangsdaten. Die Frage nach den Streams (F37) sendet die Anmeldung, aber nur auf Wunsch des Nutzers und nur an die gewählte Kamera.

## 6. Nicht-funktionale Anforderungen

- **N1 Zuverlässigkeit:** 4 Stunden Dauerbetrieb im Hintergrund ohne Abbruch und ohne Fehlalarm, sowohl bei gesperrtem Bildschirm als auch während das Handy für anderes benutzt wird. Für die Veröffentlichung gilt zusätzlich der 8-Stunden-Test, weil fremde Nutzer die App nachts einsetzen werden.
- **N2 Akku:** Im Hintergrund höchstens 3 % Akku pro Stunde als Richtwert. Der Wert wird im Prototyp gemessen und dann festgelegt.
- **N3 Verzögerung:** Ton höchstens 2 Sekunden hinter der Wirklichkeit. Gerätetest (#28, Pixel mit Tapo C110, nach Gehör): keine spürbare Verzögerung, kein Rauschen, Lautstärke passt; nach etwa einer Stunde keine wahrnehmbare Zunahme. Eine Korrektur für wachsenden Rückstand ist deshalb nicht eingebaut.
- **N4 Datenschutz:** Keine Verbindung ins Internet, keine Analyse-Bibliotheken, keine Absturzberichte an Dritte. Diagnose nur über ein lokales Log, das der Nutzer selbst exportiert: Ein kurzes Ereignis-Log läuft immer und liegt nur im Arbeitsspeicher (die letzten 1000 Zeilen der Ereignisse; die zusätzlichen Zeilen des ausführlichen Logs, Abschnitt 14.3, haben eigene 1000 Zeilen und verdrängen die Ereignisse nicht). Zugangsdaten (F4) entfernt die App beim Schreiben jeder Zeile, wo sie sie erkennt: Benutzername und Passwort jeder Kamera, die seit dem Start der App benutzt wurde, in jeder Form, in der die App sie in eine Adresse oder Anfrage schreibt, dazu alles, was wie Zugangsdaten aussieht (vor dem `@` einer Adresse, Kopfzeilen `Authorization`, Werte wie `user=` oder `password=` in Pfad und Abfrage). Eine Garantie ist das nicht; die Einstellung bittet deshalb, den Text vor dem Weitergeben zu lesen. Adressen im Heimnetz und die Modelle von Handy und Kamera bleiben enthalten. Das Log verlässt das Handy erst, wenn der Nutzer es in den Einstellungen über das Teilen-Menü von Android weitergibt oder auf dem Debug-Bildschirm in die Zwischenablage kopiert. Beide Wege geben denselben Text weiter: höchstens etwa 100 000 Zeichen, ältere Zusatzzeilen fallen zuerst weg; Zeilen am Anfang sagen, wie viele Stellen entfernt wurden und ob ältere Zeilen fehlen. Eine einzelne Zeile über 2000 Zeichen wird schon beim Schreiben gekürzt. Die App selbst sendet es nirgendwohin.
- **N5 Berechtigungen:** Nur `INTERNET` (für das lokale Netz), `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `POST_NOTIFICATIONS`, `WAKE_LOCK`, `VIBRATE`, `USE_FULL_SCREEN_INTENT`, `ACCESS_LOCAL_NETWORK` (ab Android 17, Laufzeitberechtigung), `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE` (für die Kamerasuche), `RECEIVE_BOOT_COMPLETED` (für die Erinnerung nach einem Neustart, 14.3).
- **N5a Zugriff auf das lokale Netz:** Ab Ziel-API 37 ist der Zugriff auf Adressen im lokalen Netz ohne die Laufzeitberechtigung `ACCESS_LOCAL_NETWORK` gesperrt. Die App fragt sie im Erststart ab, erklärt vorher den Grund und prüft sie vor jedem Start der Überwachung. Wird sie verweigert oder später entzogen, zeigt die App eine klare Meldung mit dem Weg in die Einstellung und meldet keinen Kameraausfall. Auf älteren Android-Versionen entfällt die Abfrage.
- **N7 Lebenszeichen:** Während der Überwachung schreibt der Service alle 5 Sekunden, nach der Uhr gemessen, die Zeit seit dem Start des Handys in eine kleine Datei der App (F41), dazu beim Start die Kamera und die Zahl der Starts des Handys. Keine Adressen, keine Zugangsdaten. Das sind rund 720 Schreibvorgänge pro Stunde von je unter 1 KB im Hintergrund; das Handy ist wegen Stream und Wachsperre ohnehin wach.
- **N6 Wachhalten:** Der Player hält WLAN und CPU wach (`WAKE_MODE_NETWORK`), solange er spielt. Das reicht nicht: Bei einem Ausfall steht der Player, das Handy schläft bei ausgeschaltetem Bildschirm ein, und Watchdog und Verbindungsversuche laufen verspätet (Gerätetest, Abschnitt 8.1). Der Service hält deshalb zusätzlich eine eigene Wachsperre (`PARTIAL_WAKE_LOCK`) vom Start bis zum Ende der Überwachung.

## 7. Bekannte Grenzen

- **Die App kann ihren eigenen Tod nur melden, wenn Android sie neu startet.** Stirbt der Prozess, startet Android den Service neu, und die App meldet die Lücke oder alarmiert (F41). In der Lücke selbst gibt es keinen Alarm. Android wartet vor dem Neustart mindestens etwa eine Sekunde, bei erneutem Tod innerhalb einer Minute jeweils das Vierfache; stürzt die App innerhalb von zwei Minuten zweimal ab, verzögert Android den Neustart um 30 Minuten und mehr, so lange bleibt es still. Stürzt der neu gestartete Service ab, bevor er im Vordergrund ist, versucht Android es nicht erneut. Nach „Beenden erzwingen" (Einstellungen, „Aktive Apps" oder `adb shell am force-stop`) startet nichts neu, und Energiesparfunktionen mancher Hersteller beenden Apps auf ähnliche Weise; dann sagt es erst der Startbildschirm beim nächsten Öffnen (F42). Ein Wächter außerhalb des Prozesses (zweiter Prozess, Wecker von Android) ist nicht gebaut; als spätere Erweiterung ist ein Herzschlag an Home Assistant denkbar, das bei Ausbleiben eine Push-Nachricht schickt.
- **Ein leerer Akku oder ein ausgeschaltetes Handy** lässt sich nur von außen erkennen, ebenfalls über den Herzschlag.
- **Nach einem Neustart des Handys startet die Überwachung nicht von selbst.** Seit Android 15 darf eine App nach dem Neustart keinen Dienst für die Medienwiedergabe aus dem Hintergrund starten. Die App kann nur mit einer Benachrichtigung daran erinnern (14.3), und auch die erscheint erst, wenn das Handy nach dem Neustart einmal entsperrt wurde. Startet das Handy nachts unbeaufsichtigt neu, etwa für ein Systemupdate, bleibt es still, bis jemand es entsperrt und tippt.
- **Die App ist kein Medizinprodukt** und ersetzt keine Aufsicht. Für die ersten Wochen läuft ein klassisches Babyphone parallel.

## 8. Im Prototyp zu klären

| Nr. | Frage | Prüfung |
|---|---|---|
| P1 | Fordert Media3 bei deaktivierter Videospur wirklich nur Audio an? | Empfangene Datenrate der App messen: Bei reinem Audio sind es rund 64 kbit/s, mit Video ein Vielfaches. Alternativ MediaMTX auf einem Rechner als Testkamera. |
| P2 | Wie lang ist die Tonlücke beim Moduswechsel? | Messung, Ziel unter 2 s |
| P3 | Spielt Media3 PCMA mit 8 kHz von der Tapo sauber ab? | Hörtest, auch über mehrere Stunden |
| P4 | Wie zuverlässig ist „keine Audiodaten seit 5 s" als Signal? | Kamera vom Strom trennen, WLAN abschalten, Router neu starten |
| P5 | Überlebt der Service eine Nacht auf beiden Referenzgeräten? | 8-Stunden-Test je Gerät |
| P6 | Wie hoch ist der Akkuverbrauch mit und ohne Videoempfang? | Vergleichsmessung über je 2 Stunden |
| P7 | Bricht der RTSP-Stream der Kamera nach längerer Zeit ab? | 24-Stunden-Test direkt an der Kamera |
| P9 | Macht Media3 den Datenfluss der RTSP-Verbindung so zugänglich, dass der Watchdog ihn auswerten kann? | Im Prototyp prüfen, sonst eigene Zählung in der Transportschicht |
| P10 | Wie reagiert die Tapo auf eine überzählige Verbindung? | Drei VLC-Fenster gleichzeitig öffnen, dann die App verbinden. Fehlerbild notieren. |
| P8 | Antwortet die Tapo C110 auf WS-Discovery und liefert sie per ONVIF die Stream-Adressen? | Test im Heimnetz, ONVIF-Port der Tapo ist vermutlich 2020 |

### 8.1 Ergebnisse der Gerätetests

Getestet vom 08. bis 10.12.2026 mit einer Tapo C110 und einem Pixel 10 (Android 17). Die Tabelle und die Befunde darunter fassen die Logs der Tests zusammen. Alle Werte sind Einzelmessungen auf einem Gerät.

| Nr. | Ergebnis |
|---|---|
| P1 | Media3 fordert auf Wunsch nur die Audiospur an. Die Tapo bestätigt das, sendet dann aber nichts (F10a). Im Hintergrund bleiben deshalb beide Spuren angefordert. |
| P2 | Der Wechsel zwischen Haupt- und Hintergrund-Stream dauert 0,6 bis 0,7 Sekunden. Ohne eigene Hintergrund-Adresse gibt es keine Lücke. |
| P3 | PCMA mit 8 kHz spielt sauber. Ein Lauf über 58 Minuten bei gesperrtem Bildschirm hatte einen Aussetzer und keinen Abbruch. Der Hörtest über mehrere Stunden steht aus. |
| P4 | Ausstecken der Kamera und Abschalten des WLAN werden nach rund 5 Sekunden erkannt, der Alarm kommt nach der Schonfrist. Kein Fehlalarm in den Tests. Der Neustart des Routers steht aus. |
| P6 | Mit Hintergrund-Stream verbraucht die Überwachung bei gesperrtem Bildschirm rund 3 Prozentpunkte Akku pro Stunde (drei Läufe von je etwa einer Stunde, Pixel 10). Ob das Video im Hintergrund dekodiert wird, macht dabei kaum einen Unterschied: 19 Minuten je Prozentpunkt mit Dekodieren, 20 ohne. Die Vergleichsmessung mit dem Haupt-Stream steht aus. |
| P9 | Eine eigene Zählung in der Transportschicht ist nicht nötig. Der Datenfluss kommt aus dem Verkehrszähler der App (`TrafficStats`), der Audiofortschritt aus einem Abgriff vor dem Lautsprecher (`TeeAudioProcessor`). |

Offen sind P5, P7, P8 und P10.

Weitere Befunde:

- **Neuaufbau:** Ein Neuaufbau muss die Position zurücksetzen. Sonst fordert der Player die alte Position an und wartet entsprechend lang auf das Bild (11 Sekunden statt 1,1).
- **Wechsel in den Hintergrund:** Jedes Sperren und Entsperren löste einen Wechsel aus, in einem Test fünfmal in 20 Sekunden. Der Wechsel auf den Hintergrund-Stream wartet deshalb 10 Sekunden; zurück geht es sofort.
- **Wachsperre:** Bei ausgeschaltetem Bildschirm kamen Verbindungsversuche, die alle 10 Sekunden laufen sollten, nach 28 bis 113 Sekunden. Mit eigener Wachsperre laufen sie gleichmäßig (N6).
- **Vollbild-Alarm:** Android 17 erlaubt ihn der seitlich installierten App. Er erscheint über dem Sperrbildschirm und schaltet das Display ein. Bei entsperrtem Handy zeigt Android stattdessen eine Meldung am oberen Rand. Für den Play Store bleibt G3 offen.
- **Alarmton:** Er ist über den Wecker-Kanal auch bei Medienlautstärke null hörbar.
- **Medienkarte:** Die Mediensteuerung von Android zeigt, was die Wiedergabe-Sitzung meldet. Die Sitzung meldet deshalb den Zustand des Watchdogs als Titel und bietet weder Wiedergabe noch Pause an, damit niemand die Überwachung vom Sperrbildschirm aus versehentlich stumm schaltet. Beim Alarm bietet sie einen Knopf zum Bestätigen und sonst nichts. Der Tonknopf und „Beenden" (F11) stehen ebenfalls auf der Karte, weil Android bei einer Medienkarte nur die Knöpfe der Sitzung zeigt. Der Titel ist der Zustand. „Verbunden, Ton kommt an" steht nur, solange der Nutzer die Kamera wirklich hört (Entscheidung vom 12.12.2026, Issue #93; ersetzt für diese Fälle die Festlegung aus Issue #82, nach der der Titel nur die Verbindung beschrieb). Hört er sie nicht, nennt der Titel den Grund: „Verbunden, stumm", „Verbunden, Anruf: Ton pausiert", „Verbunden, Anruf: Ton leiser" (F33), „Verbunden, Lautstärke null" (F27) oder „Verbunden, Anruf: Ton eingeschaltet", wenn der Nutzer den Ton während eines Anrufs eingeschaltet hat (F33: Android kann ihn dann trotzdem stumm halten, die App verspricht ihn nicht). Es gilt die Reihenfolge von oben: Stumm vor Anruf vor Lautstärke null; Lautstärke null vor einem Anruf, der den Ton nur leiser stellt, und vor dem eingeschalteten Ton im Anruf, weil sie sicher stumm ist. Dann bietet die Startseite auch „Lauter stellen“ an. Dieselben Worte stehen im Titel der einfachen Benachrichtigung und als Zustand auf der Startseite, dort in Warnfarbe. Darunter steht der Grund nicht noch einmal. Die Zeile beginnt mit „vibriert bei Geräuschen", wenn ein Geräusch das Handy in diesem Zustand vibrieren lässt (F33a); dann Akku, Hinweis bei langer Stille und Tonpegel (F11). Wer die Kamera hört, liest darunter nur Akku, Hinweis und Pegel. Beim Verbinden, bei einem Ausfall und beim Alarm nennt der Titel diese Lage, und der Hör-Zustand steht wie bisher in der Zeile darunter. Was die Karte abschneidet, trifft so zuerst Pegel und Akku; die Akkuwarnung hat ohnehin eine eigene Benachrichtigung. Bei einem Ausfall stehen darunter zuerst die Ursache, dann der Hör-Zustand wie oben („stumm", „Anruf: pausiert", „Anruf: leiser", „Lautstärke null" oder „Anruf: Ton an") und der Akku; Hinweis bei langer Stille und Tonpegel entfallen. Die einfache Benachrichtigung zeigt dieselbe Zeile. Ob ein Geräusch vibriert, entscheidet dieselbe Prüfung, die auch die Vibration auslöst: Verbindung steht, Pegel ist messbar, weder Alarm noch laufender Alarmton, und die Einstellung passt. Die Hinweise in der App folgen derselben Prüfung. Gleiche Texte werden nicht erneut an die Karte geschickt. Der Tonknopf zeigt den Zustand, wie Umschalter in Android (Entscheidung vom 12.12.2026, Issue #93): Lautsprecher mit Wellen, solange der Ton der App nicht stumm ist, durchgestrichener Lautsprecher, solange er aus ist (stumm oder für einen Anruf pausiert). Sein Name, den TalkBack, eine Uhr oder ein Auto anzeigen, sagt Zustand und Wirkung: „Nicht stumm. Antippen zum Stummschalten" oder „Ton aus. Antippen zum Einschalten". Bei Medienlautstärke null zeigt er weiter „nicht stumm": Er schaltet nur den Ton der App, und den Grund nennt der Titel. „Beenden" (Stopp-Quadrat) und der Haken bleiben Aktionen. In der App sind die Knöpfe Verben: „Stumm schalten" und „Ton einschalten"; TalkBack sagt dazu den Zustand („nicht stumm" oder „Ton aus"). Die Karte ist vom Sperrbildschirm aus erreichbar und zeigt nur Symbole. Beide Aktionen brauchen deshalb zwei Tipper: Der erste fragt nach, der zweite bestätigt innerhalb von 5 Sekunden an einer anderen Stelle, sodass ein Doppeltipper abbricht (F12). Nach dem Ende des Alarmtons bleibt die Karte 8 Sekunden ohne Knöpfe, damit ein Griff zum Bestätigen nichts anderes trifft. Bestätigtes „Stumm" schaltet stumm, auch wenn ein Anruf den Ton zwischen den beiden Tippern pausiert hat. Stummschalten und Beenden können nur die App selbst und die Medienkarte des Handys; dasselbe gilt für alles, was die Wiedergabe der Sitzung verändert (Lautstärke, Tonspur, Geschwindigkeit, Bild). Andere Apps, auch solche mit Zugriff auf die Benachrichtigungen, können die Wiedergabe nur lesen. Das Bestätigen des Alarms steht dagegen jeder Oberfläche offen, die die Mediensteuerung zeigt, etwa einer Uhr: Ein Knopf, der dort angezeigt wird und nichts tut, wäre nachts schlimmer, und eine App mit Zugriff auf die Benachrichtigungen kann den Alarm ohnehin über die Alarm-Benachrichtigung bestätigen. Ob die Knöpfe auf einer Uhr oder in Android Auto erscheinen und wirken, ist nicht am Gerät geprüft. Bekannte Grenze, in der App nicht zu beheben: Eine App, die sich mit dem Paketnamen der System-Oberfläche ausgibt, behandelt die Medienbibliothek wie die System-Oberfläche, also wie die Medienkarte.
- **Privatmodus der Tapo:** Er ist am Datenstrom nicht zu erkennen. Die Verbindung läuft normal weiter, und die Kamera sendet denselben festen Tonwert wie in jeder ruhigen Phase des Normalbetriebs, weil sie leise Geräusche selbst abschneidet. Ein zweiter Vergleich am 10.12.2026 bestätigte das: In beiden Fällen waren 100 % der Tonblöcke konstant. Die Folge ist der Hinweis bei langer Stille (F29a).
- **Dekodieren im Hintergrund (10.12.2026, Issue #17):** Media3 dekodiert das Video auch ohne sichtbare Fläche weiter, gemessen rund 900 Bilder pro Minute im Hintergrund. Ein angepasster Video-Renderer, der im Hintergrund keinen Decoder anlegt, senkt das auf null. Die Videospur bleibt dabei angefordert, die Kamera sendet weiter beide Spuren. In einem Lauf über 8 Minuten lief der Ton ohne Aussetzer weiter, und die Verbindung stand nach dem Öffnen der App in unter einer Sekunde wieder. Der Gewinn beim Akku ist klein: In zwei Läufen von je einer Stunde sank der Akku mit und ohne Dekodieren von 80 % auf 77 % (P6).
- **Hinweis bei langer Stille (10.12.2026, Issue #16):** Mit auf 2 Minuten verkürzter Dauer erschien der Hinweis wie vorgesehen, verschwand während eines Moduswechsels und kam danach sofort zurück.
- **Fehlerbilder:** Falsche Zugangsdaten melden sich als `DESCRIBE 401`, eine ausgeschaltete Kamera als „Host unreachable".

## 9. Abnahmetests

1. Kamera vom Strom trennen: Alarm nach Schonfrist, Ursache wird genannt.
2. Kamera wieder einstecken: Ton kommt von selbst zurück, Alarmton verstummt.
3. WLAN am Handy ausschalten: Alarm nach Schonfrist.
4. Router neu starten: Wiederverbindung ohne Zutun.
5. App aus der Übersicht wischen: Ton läuft weiter.
6. Handy neu starten: Überwachung läuft nicht von selbst weiter, die App weist beim Öffnen darauf hin.
7. Anruf annehmen und beenden: Ton setzt danach wieder ein.
8. „Nicht stören" aktiv: Alarm ist trotzdem zu hören.
9. Medienlautstärke auf null: Warnung beim Start der Überwachung. Während der Überwachung auf null gedreht: Startseite mit dem Zustand „Verbunden, Lautstärke null“ in Rot und „Lauter stellen“, Medienkarte mit dem Titel „Verbunden, Lautstärke null“ und darunter „vibriert bei Geräuschen“; wieder lauter, steht innerhalb einer Sekunde überall „Verbunden, Ton kommt an“.
10. 20 Wechsel zwischen Vordergrund und Hintergrund: kein Fehlalarm, keine hängende Verbindung.
11. Zweites Handy verbindet sich gleichzeitig: beide laufen, oder die Fehlermeldung ist verständlich.
12. Tod des Prozesses während der Überwachung (F41 bis F43; Debug-Build, Handy per `adb` am Rechner, Paket des Debug-Builds `io.github.sanieldous.napreceiver.debug`, im Folgenden `PKG`). Jeweils Überwachung starten, bis „Verbunden" warten, Bildschirm sperren. Vorher `adb shell am service-restart-backoff disable PKG`, sonst wartet Android nach zwei Abstürzen innerhalb von zwei Minuten 30 Minuten; am Ende `adb shell am service-restart-backoff enable PKG`.
    - Absturz: `adb shell am crash PKG`. Nach wenigen Sekunden läuft die Überwachung wieder; sobald die Verbindung steht, nennt die Benachrichtigung eine Lücke von wenigen Sekunden und „nach einem Fehler"; kein Alarm. Das Log in den Einstellungen enthält „last crash".
    - Lange Lücke (Schonfrist 30 s, Erkennungszeit 5 s, die Voreinstellungen): `adb shell pidof PKG`, dann `adb shell run-as PKG kill -STOP <pid>`, 60 Sekunden warten, `adb shell run-as PKG kill -9 <pid>`. Nach wenigen Sekunden läuft die Überwachung wieder, der Alarm „Überwachung war unterbrochen" ertönt sofort und bleibt auch nach der Wiederverbindung, bis er bestätigt wird; App, Alarmbildschirm und Medienkarte nennen den Grund. Danach nennt die Benachrichtigung etwa 1 min.
    - Gegenprobe: dasselbe mit 5 Sekunden Warten. Kein Alarm, ruhiger Text „wird fortgesetzt", danach die Benachrichtigung mit einer Lücke von wenigen Sekunden.
    - Schleife: `adb shell am crash PKG` innerhalb von jeweils weniger als 3 Minuten nach der Wiederaufnahme, dreimal. Beim dritten Mal keine Wiederaufnahme, sondern der Alarm „Überwachung beendet", bis er bestätigt wird; danach die Benachrichtigung „Überwachung unerwartet beendet", ein Tipp startet über die Prüfungen vor dem Start.
    - Beenden erzwingen: `adb shell am force-stop PKG`. Nichts startet neu. Beim Öffnen der App steht der Hinweis aus F42; „OK" nimmt ihn weg.
    - Beenden durch den Nutzer (Knopf, Medienkarte, Benachrichtigung): kein Neustart, keine Meldung, kein Hinweis beim Öffnen.
    - `adb shell am kill PKG` beendet einen Prozess mit Vordergrund-Service nicht und taugt für diesen Test nicht.
13. Startseite und Alarmlautstärke (F8, F27; Issue #93): Im Dunkeln, hoch und quer, mit größter Schrift und mit TalkBack ansehen: Der Zustand ist das Erste, was man liest und hört; „Überwachung ist aus“ unterscheidet sich auf einen Blick von „Verbunden, Ton kommt an“. Alarmlautstärke auf eine niedrige Stufe: Die Prüfung vor dem Start warnt „niedrig“, „Lauter stellen“ hebt sie über die Hälfte; mit „Alarm immer in voller Lautstärke“ keine Warnung, und ein Alarm ist trotzdem laut. Einstellungen offen (auch mit „Alle Einstellungen zurücksetzen?“ oder offener Dateiauswahl), Kamera ausschalten: Beim Alarm steht die Startseite da.

## 10. Meilensteine

1. **Prototyp:** Service mit Player, Ton im Hintergrund, Fragen P1 bis P3 beantwortet.
2. **Watchdog:** Zustände, Wiederverbindung, Alarm. Abnahmetests 1 bis 5 und 8.
3. **Oberfläche:** Videoansicht mit Zoom, Einstellungen, Benachrichtigung mit Pegel, Kamerasuche (5.8).
4. **Härtung:** Nachttests auf beiden Referenzgeräten, Akkumessung, restliche Abnahmetests.
5. **Später:** Bezahlmodell in der Play-Variante (12.5), Pause-Funktion (E10), Herzschlag an Home Assistant, mehrere Kameras, RTP über UDP (E23).

## 11. Entscheidungen

Alle bisherigen Fragen sind entschieden. Wo eine Entscheidung eine Vorliebe des Nutzers betrifft, ist sie als Voreinstellung umgesetzt und in den Einstellungen änderbar (Abschnitt 14).

| Nr. | Frage | Entscheidung |
|---|---|---|
| E1 | Verstummt der Alarmton von selbst, wenn die Verbindung zurückkommt? | Ja, die Benachrichtigung bleibt stehen. Einstellbar. |
| E2 | Schonfrist bis zum Alarm | 30 Sekunden. Einstellbar. |
| E3 | Start der Überwachung nach einem Neustart des Handys | Nein, nur Hinweis zum Antippen. Einstellbar (14.3). |
| E4 | Herzschlag an Home Assistant in Version 1 | Nein, die Schnittstelle wird vorgesehen |
| E5 | Stream im Vordergrund | Haupt-URL (`stream1`), umschaltbar |
| E6 | Lautstärke-Alarm in der App | Nicht in Version 1. Die Vibration bei Geräusch (F33a) bleibt, weil sie zur Grundfunktion eines Babyphones gehört. Mit der Wahl „Immer“ meldet sie jedes Geräusch; einen Alarmton bei Lautstärke gibt es weiterhin nicht. |
| E17 | Einnahmemodell | Version 1: kostenlos, keine Werbung, keine Bezahllogik, Spendenlink höchstens in der README. Später in der Play-Variante: 7 Tage testen, dann einmaliger Kauf in der App (12.5) |
| E18 | Zusatzerlaubnis in der Lizenz | Ja, von Anfang an (M10) |
| E20 | Name der App | NapReceiver. Der Anzeigename im Store kann später verfeinert werden. |
| E21 | Paketname | `io.github.sanieldous.napreceiver` |
| E22 | Projektseite | Über GitHub Pages, auch für Datenschutzerklärung und bei Bedarf Impressum (12.6) |
| E19 | Schutz der Testzeit gegen Neuinstallation | Weiche Hürde über Block Store reicht. Betrifft erst Version 2 oder später (12.5) |
| E16 | Erkennungsdienst für Schreien und Bewegung | Verschoben, wird vorerst nicht angegangen |
| E7 | Lizenz | GPLv3 (siehe 12.1) |
| E8 | Vertriebswege | Nur Google Play. GitHub-Releases enthalten keine App-Datei; F-Droid bleibt möglich, wird aber nicht beworben (Entscheidung vom 12.12.2026, 12.3). Zuvor: zuerst GitHub-Releases und F-Droid, Play Store danach |
| E9 | Hosting und Pipeline | GitHub, Pipeline mit GitHub Actions |
| E10 | Pause-Funktion (Überwachung für eine Zeit stumm, setzt selbst fort) | Festgehalten, nicht in Version 1 |
| E11 | Bild-in-Bild | Soll für Version 1, wenn es passt (F8a) |
| E12 | Verlassen des WLAN | Keine Sonderbehandlung, Alarm nach der Schonfrist (F21) |
| E13 | Alarm bei Kopfhörern und Bluetooth | Immer zusätzlich über den Lautsprecher (F23) |
| E14 | Unterstützte Android-Versionen | Die letzten drei, als Testmatrix (Abschnitt 4 und 13.4) |
| E15 | Betrieb über Handy-Hotspot | Nicht verfolgt |
| E23 | RTP über UDP wählbar | Nicht in Version 1, die App nutzt immer TCP (#67). Kommt über UDP nichts an, wechselt der Player erst nach etwa 8 s auf TCP, der Watchdog wertet einen Verbindungsversuch aber schon nach 5 s als gescheitert, sodass die Verbindung in einem solchen Netz nie zustande käme. Der Nutzen ist klein, weil TCP stabil läuft. |

## 12. Veröffentlichung und Open Source

Die App soll so gebaut sein, dass fremde Nutzer mit anderen Kameras und Handys sie ohne Hilfe einrichten und ihr nachts vertrauen können.

### 12.1 Open Source

- **O1** Der Quelltext liegt öffentlich in einem Git-Repository, mit README, Lizenz, Beitragsleitfaden und Änderungsprotokoll.
- **O2** Lizenz: GPLv3 („GPL-3.0-or-later"). Media3 (Apache-2.0) und libVLC (LGPL) dürfen in ein GPLv3-Projekt eingebunden werden.
- **O2a** Es bleibt bei GPLv3, eine spätere Umlizenzierung ist nicht geplant. Ob für fremde Beiträge trotzdem eine Zustimmungserklärung oder eine Ausnahme in der Lizenz nötig ist, hängt am Einnahmemodell (12.5) und ist dort als offene Entscheidung geführt.
- **O3** Nur freie Abhängigkeiten. Keine Google-Play-Dienste, kein Firebase, keine Analyse- oder Werbebibliotheken. Das ist Voraussetzung für F-Droid und passt zu N4.
- **O4** Das Repository liegt auf GitHub. Der Build ist reproduzierbar und läuft vollständig in GitHub Actions (Tests, Lint, signierter Release-Build).
- **O5** Keine Zugangsdaten, Adressen oder Kameranamen aus dem eigenen Haushalt im Repository oder in Beispielen.

### 12.2 Anforderungen durch fremde Nutzer

- **O6 Kameras allgemein:** Nichts in der App ist auf Tapo festgelegt. Die Einrichtung arbeitet mit einer beliebigen RTSP-URL. Vorlagen für verbreitete Hersteller (Tapo, Reolink, Hikvision, Dahua) liefern nur Vorschläge für die URL (F37). go2rtc hat frei benannte Streams und deshalb keine Vorlage; dort wird der Pfad von Hand eingetragen.
- **O7 Formate:** Getestet werden mindestens H.264 und H.265 für Video sowie PCMA, PCMU, AAC und Opus für Audio. Nicht unterstützte Formate führen zu einer verständlichen Meldung mit Hinweis auf go2rtc.
- **O8 Einrichtung:** Ein geführter Erststart: Zugriff auf das lokale Netz erlauben (ab Android 17), Kamera suchen oder anlegen, Verbindung testen, Benachrichtigungen erlauben, Akkuoptimierung ausnehmen, Probealarm auslösen. Umgesetzt: Die Führung öffnet sich von selbst, solange sie nie zu Ende gegangen und keine Kamera gespeichert ist; eine Installation mit Kamera wird nicht hindurchgeschickt. Ein Schritt je Bildschirm, jeder mit einem Satz zum Warum, in dieser Reihenfolge: Hinweis zur Sicherheit (O13), Zugriff auf das lokale Netz (nur ab Android 17), Kamera (öffnet die Kamera-Seite mit Suche und Formular; nach dem Speichern geht es zurück in die Führung), Verbindung testen (derselbe Test wie F3; der Schritt zählt immer mit, damit die Gesamtzahl der Schritte nicht springt, Issue #93; ohne gespeicherte Kamera sagt er, dass es nichts zu testen gibt, und bietet „Kamera einrichten“ an), Benachrichtigungen (fehlt ab Android 14 die Erlaubnis für Vollbild-Benachrichtigungen, mit einer Zeile dazu und dem Weg in die Einstellung, G3; erledigt ist der Schritt erst mit beidem), Akkuoptimierung (führt wie F29 in die Liste von Android, ohne direkte Abfrage, G4), Probealarm. Jeder Schritt außer dem Hinweis lässt sich überspringen. Auf jedem Bildschirm ist genau ein Knopf gefüllt (Issue #93): Solange der Schritt nicht erledigt ist (beim Probealarm: solange er nicht einmal gestartet wurde), ist das die eigentliche Handlung des Schritts („Erlauben“, „Kamera einrichten“, „Verbindung testen“, „Einstellung öffnen“, „Probealarm starten“), und unten steht unauffällig der Textknopf „Überspringen“; danach ist es unten „Weiter“, im letzten Schritt „Fertig“, und die Handlung des Schritts bleibt als umrandeter Knopf. Solange der Probealarm ertönt, ist „Alarm bestätigen“ der gefüllte Knopf und „Fertig“ umrandet. Der letzte Schritt sagt zum Schluss in einem Satz, dass während der Überwachung die Medienkarte auf dem Sperrbildschirm den Zustand zeigt und Stummschalten und Beenden dort zwei Tipps brauchen. Was übersprungen oder verweigert wurde, zeigen die Prüfungen vor dem Start (F27 bis F29, N5a); sonst erinnert nichts daran. „Erlauben“ fragt auf demselben Weg wie die Prüfungen vor dem Start: Antwortet Android ohne Abfrage, weil es nach zwei Ablehnungen nicht mehr fragt, öffnet die App ihre Einstellungen in Android; der Schritt sagt das vorher. Ertönt ein echter Alarm, während die Einrichtung offen ist, wechselt die App auf die Startseite mit dem Knopf zum Bestätigen (wie aus den Einstellungen, F8). Der Schritt Probealarm warnt wie die Prüfung vor dem Start, wenn die Alarmlautstärke aus oder niedrig ist (F27). Ein Tipp auf die Erinnerung nach einem Neustart (14.3) führt nicht am Hinweis eines unfertigen Erststarts vorbei. „Zurück“ steht oben links als Pfeil und führt einen Schritt zurück; beim ersten Start führt nichts am Hinweis vorbei, die Zurück-Taste von Android verlässt dort die App. Die Stelle übersteht Drehen und das Beenden des Prozesses durch Android. Mit „Fertig“ ist die Führung abgeschlossen; in den Einstellungen lässt sie sich mit „Einrichtung erneut zeigen“ wieder öffnen. Sie ersetzt die frühere einmalige Erklärung der Berechtigungen beim ersten Start. Der Probealarm spielt den Alarmton der App mit den Alarmeinstellungen (Ton, Lautstärke, Anschwellen, Vibration) und wird mit „Alarm bestätigen“ beendet; die Führung sagt dazu, wo ein echter Alarm bestätigt wird und dass er nach der eingestellten Wiederholungszeit (F26) wiederkommt. Alarmbildschirm und Benachrichtigung zeigt der Test nicht, und er sagt das. Er ist kein Alarm des Service: keine Benachrichtigung, kein Alarmbildschirm, nichts auf der Medienkarte. Er geht nur, solange die Überwachung aus ist, und endet beim Bestätigen, beim Verlassen des Schritts oder der App, beim Start einer Überwachung und nach einer Minute von selbst.
- **O9 Hersteller-Eigenheiten:** Die App erkennt den Gerätehersteller und zeigt die passenden Schritte gegen das Beenden im Hintergrund (Samsung, Xiaomi, Huawei, OnePlus und andere).
- **O10 Sprachen:** Alle Texte liegen in Ressourcen. Englisch und Deutsch von Anfang an.
- **O11 Barrierefreiheit:** Bedienbar mit TalkBack, ausreichende Kontraste, Schriftgröße folgt dem System. Stand: Schalter sind mit ihrem Titel ein Element mit der Rolle Schalter (Einstellungen, Kamera-Seite). Regler haben einen Namen, sagen ihren Wert in ihrer Einheit („30 Sekunden“) und haben Knöpfe „−“ und „+“, die den Wert um eins ändern. Abschnittstitel sind Überschriften, ebenso der Titel oben auf Kamera-Seite, Einstellungen und Einrichtung, die Gruppen der Einstellungen und „Von Hand“ auf der Kamera-Seite. Der Pfeil „Zurück“ und der Augen-Knopf am Passwort haben eine Beschreibung für TalkBack. Der Titel oben bricht bei großer Schrift um, statt abgeschnitten zu werden. TalkBack liest den Zustand der Startseite, das Ergebnis des Verbindungstests und die Meldung zur Einstellungsdatei vor, sobald sie sich ändern; der Pegelbalken hat eine Beschreibung. Der Zustand der Startseite ist eine Überschrift und wird als Erstes gelesen, vor dem Namen der Kamera darüber und vor den Knöpfen oben (F8). Die Knöpfe oben auf der Startseite brechen bei großer Schrift in eine zweite Zeile um. Im Querformat nimmt das Bild höchstens die halbe Höhe des Fensters ein, damit Zustand und Knöpfe mit ihm im Bild bleiben. Nicht am Gerät mit TalkBack geprüft.
- **O12 Probealarm:** Der Nutzer kann jederzeit einen Testalarm auslösen, um Lautstärke und „Nicht stören" zu prüfen. Stand: Der Probealarm ist der letzte Schritt der Einrichtung (O8), die sich jederzeit aus den Einstellungen öffnen lässt. Einen eigenen Knopf außerhalb der Einrichtung gibt es noch nicht.
- **O13 Hinweis zur Sicherheit:** Beim Erststart und in der Beschreibung steht klar, dass die App kein Medizinprodukt ist, keine Aufsicht ersetzt und RTSP im Heimnetz unverschlüsselt überträgt. Umgesetzt in der App: Der Hinweis ist der erste Schritt der Einrichtung (O8) und muss mit „Verstanden“ bestätigt werden. Er sagt in kurzen Sätzen: kein Medizinprodukt; hilft beim Zuhören, ersetzt aber keine Aufsicht; der Alarm meldet eine verlorene Verbindung zur Kamera und sagt nichts über das Kind; Bild und Ton laufen unverschlüsselt durch das Heimnetz (RTSP), wer im WLAN ist, könnte mitsehen und mithören, das WLAN gehört mit einem guten Passwort geschützt; beendet Android die App oder geht das Handy aus, gibt es keinen Alarm (Abschnitt 7). In den Einstellungen lässt er sich unter „Hinweis zur Sicherheit“ wieder lesen. Die README enthält denselben Hinweis. Einen Store-Eintrag gibt es noch nicht (R5); er bekommt den Hinweis, wenn er entsteht.
- **O14 Qualität:** Unit-Tests für Watchdog und Wiederverbindung (Zustandsautomat ohne Android-Abhängigkeit), Instrumentierungstests für den Service, ein simulierter RTSP-Server in der CI für die Ausfalltests.

### 12.3 Vertrieb

**Entscheidung vom 12.12.2026:** Die fertige App gibt es nur über Google Play, in der Variante `play` mit 7 Tagen Testzeit. Ein GitHub-Release besteht nur aus dem Tag, dem Quelltext und den Release-Notes und enthält keine App-Datei. Eine kostenlose Fassung wird nirgends beworben. Wer möchte, baut die App aus dem Quelltext. Das ersetzt die frühere Reihenfolge „zuerst GitHub-Releases und F-Droid, danach Play Store“.

| Weg | Stand und Folgen |
|---|---|
| Google Play | Einziger Vertriebsweg. Entwicklerkonto, Datenschutzerklärung, Erklärungen zu Foreground-Service und Berechtigungen, siehe unten. Die Play-Workflows (R6 bis R8) gibt es noch nicht. |
| GitHub-Releases | Tag, Quelltext und Release-Notes, keine APK und keine Prüfsumme. Der Release-Workflow baut die signierte APK nur als Prüfung vor dem Tag (R4). |
| Selbst bauen | Aus dem Quelltext, Variante `foss` oder `play`. Für Mitwirkende in README und `CONTRIBUTING.md` beschrieben, kein beworbener Weg. |
| F-Droid | Nicht geplant und nicht beworben. Bleibt möglich, weil F-Droid selbst aus dem Quelltext baut und die Variante `foss` nur freie Abhängigkeiten hat (O3). |

Die Debug-Builds der CI (Artefakt `napreceiver-foss-debug`) dienen nur Tests auf Geräten. Sie sind mit dem öffentlichen Debug-Schlüssel signiert und kein Vertriebsweg; README und Projektseite verweisen nicht auf sie.

Offen: Das Einnahmemodell in 12.5 (M4 „Version 1 überall kostenlos“, M7, E17) ist mit dieser Entscheidung noch nicht angepasst. Ob schon die erste Version im Play Store die Testzeit und den Kauf hat, entscheidet der Projektinhaber.

**Besonderheiten bei Google Play**

- **G1 Geschlossener Test:** Private Entwicklerkonten, die nach dem 13.11.2023 angelegt wurden, müssen vor der Veröffentlichung einen geschlossenen Test mit mindestens 12 Testern über 14 Tage am Stück durchführen. Ein älteres Konto ist davon ausgenommen. Zu prüfen: ob das vorhandene Konto noch besteht (Google schließt inaktive Konten) und ob die Identitätsprüfung abgeschlossen ist.
- **G2 Foreground-Service:** Der Typ `mediaPlayback` muss in der Play Console erklärt und begründet werden.
- **G3 Vollbild-Alarm:** Ab Android 14 entzieht der Play Store die Berechtigung für Vollbild-Benachrichtigungen bei Apps ohne Anruf- oder Weckerfunktion. Ob ein Babyphone-Alarm als Weckerfunktion gilt, ist offen. Folge für das Design: Der Alarmton und die Vibration kommen aus dem Service und hängen nicht von der Vollbild-Benachrichtigung ab. Die App prüft mit `canUseFullScreenIntent()`, ob sie erlaubt ist, und zeigt sonst eine Benachrichtigung mit höchster Priorität. F24 gilt entsprechend. Fehlt die Erlaubnis, sagt das die Prüfung vor dem Start (nicht blockierend) und der Schritt „Benachrichtigungen“ der Einrichtung: „Der Alarmbildschirm darf sich nicht öffnen. Android erlaubt dieser App keine Vollbild-Benachrichtigungen. Der Alarm ertönt trotzdem, auf dem Sperrbildschirm erscheint aber nur eine Benachrichtigung.“, mit „Einstellung öffnen“ in die Einstellung von Android für diese App. Sind Benachrichtigungen ganz aus, nennt die Prüfung nur das.
- **G4 Akkuoptimierung:** Die direkte Abfrage per `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` ist im Play Store nur für bestimmte Anwendungsfälle erlaubt (noch zu prüfen). Rückfall: Die App führt den Nutzer in die Systemeinstellung, ohne die Berechtigung zu verwenden. Stand: Die App fordert die Berechtigung nicht an und öffnet in F29 und in der Einrichtung (O8) die Liste der Akkuoptimierung von Android.
- **G5 Zugriff auf das lokale Netz:** Bestätigt, siehe N5a. Betrifft schon die Referenzgeräte mit Android 17.
- **G6 Datenschutz:** Datenschutzerklärung und Angaben zur Datensicherheit: Die App erhebt und überträgt keine Daten außerhalb des lokalen Netzes.

### 12.5 Einnahmen und Schutz vor Nachahmern

**Projektziel**

- Später soll die App im Store etwas Geld einbringen können, etwa mit Werbung und einer werbefreien Bezahlversion.
- In Ordnung ist, wenn jemand den Quelltext nimmt, die Werbung entfernt und die App für sich werbefrei nutzt.
- Nicht in Ordnung ist, wenn jemand die App ohne Werbung oder mit eigener Werbung selbst in den Store stellt.

**Was die GPLv3 dazu sagt**

- Die GPLv3 verbietet das Wiederveröffentlichen nicht. Jeder darf den Quelltext ändern, die App unter der GPLv3 weitergeben und damit auch Geld verdienen, solange er den Quelltext mitliefert. Die Lizenz allein schützt also nicht vor einem Nachahmer im Store.
- Jede freie Lizenz erlaubt das. Ein Verbot wäre nur mit einer nicht freien Lizenz möglich, und dann nimmt F-Droid die App nicht auf.

**Was tatsächlich schützt**

- **M1 Name und Erscheinungsbild:** Die GPLv3 gibt keine Rechte am Namen, am Logo und an den Store-Texten. Diese stehen ausdrücklich nicht unter der GPLv3. Ein Nachahmer muss Namen und Symbol ändern. Die README enthält dazu einen kurzen Abschnitt.
- **M2 Store-Regeln:** Der Play Store untersagt Apps, die eine andere App nachahmen oder kopieren. Mit eigenem Namen und Symbol lässt sich eine Kopie dort melden.
- **M3 Vorsprung:** Das Original hat die Bewertungen, die Updates und den Paketnamen. Erfahrungsgemäß setzen sich Kopien quelloffener Apps selten durch.

**Einnahmemodell (entschieden: Version 1 kostenlos, später Kauf in der App)**

- **M4 Version 1:** Die App ist überall kostenlos und enthält keine Werbung, keine Bezahllogik und keinen Spendenlink.
- **M5 Spenden:** Ein Spendenlink steht höchstens in der README des Repositorys, nicht in der App. Damit gibt es keinen Konflikt mit der Zahlungsrichtlinie von Google Play, die Spendenlinks in Apps nur für anerkannte gemeinnützige Organisationen zulässt.
- **M6 Varianten:** In Version 1 sind die Varianten `foss` und `play` inhaltlich gleich und enthalten keine proprietären Bibliotheken. N4 und O3 sind vollständig erfüllt.
- **M7 Späteres Bezahlmodell (nicht in Version 1):** Geplant ist ein Kauf innerhalb der App in der Play-Variante: 7 Tage kostenlos testen, danach einmalig rund 5 €. Eine kostenlose App darf im Play Store nachträglich Käufe in der App anbieten. Der andere Weg, eine zweite kostenpflichtige App, wird nicht verfolgt.
- **M8 Regeln für das spätere Bezahlmodell:**
  - Die Bezahlbibliothek von Google ist proprietär und kommt nur in die Play-Variante. Die Variante `foss` bleibt frei von proprietären Bestandteilen und ohne Bezahlschranke. Sie wird nicht vertrieben und nicht beworben (12.3, Entscheidung vom 12.12.2026). Dass sich jemand die App selbst ohne Bezahlschranke baut, ist ausdrücklich in Ordnung.
  - Die Bezahlschranke greift nie während einer laufenden Überwachung. Läuft die Testzeit ab, während die App überwacht, läuft die Überwachung bis zum Beenden weiter. Der Hinweis erscheint vor dem nächsten Start.
  - Die App kündigt das Ende der Testzeit rechtzeitig an, nicht erst im Moment, in dem jemand sie braucht.
  - **Testzeit übersteht eine Neuinstallation.** Google Play liefert kein Datum der ersten Installation, und kostenlose Testzeiträume bietet das Bezahlsystem nur für Abonnements, nicht für Einmalkäufe. Die App merkt sich den Beginn der Testzeit deshalb selbst an einer Stelle, die eine Deinstallation überdauert: im Block Store der Google-Play-Dienste. Ein eigener Server und ein Konto sind dafür nicht nötig.
  - **Schutz gegen Zurückstellen der Uhr:** Die App speichert den zuletzt gesehenen Zeitpunkt mit und lässt die Testzeit nie rückwärts laufen.
  - **Block Store ist eine weiche Hürde, kein sicherer Schutz** (Recherche vom 08.12.2026):
    - Laut Dokumentation überdauern die Daten Deinstallation und Neuinstallation nur, wenn der Nutzer die Android-Sicherung eingeschaltet hat (Einstellungen → Google → Sicherung). Ist sie aus, löschen die Play-Dienste die Daten bei der Deinstallation.
    - Die Play-Dienste können die Daten auch bei anderen Nutzeraktionen löschen, etwa beim Löschen des App-Speichers.
    - Das Verhalten lässt sich im Emulator nicht prüfen, nur auf echten Geräten mit einer über den Store verteilten App.
  - **Richtlinien:** Es wurde keine Regel gefunden, die diese Nutzung verbietet, und keine, die sie ausdrücklich erlaubt. Die Dokumentation beschreibt Block Store als Speicher für Anmelde-Token und enthält keine Nutzungsbedingungen. Die Richtlinie zu Nutzerdaten verbietet das Verknüpfen dauerhafter Gerätekennungen mit personenbezogenen Daten. Ein bloßer Zeitstempel ohne Kennung fällt nach eigener Lesart nicht darunter. Eine Bestätigung von Google gibt es dafür nicht.
  - **Vorgaben für die Umsetzung:** Gespeichert wird nur der Zeitstempel des Testbeginns, keine Geräte- oder Nutzerkennung. Die Daten bleiben lokal (keine Cloud-Sicherung über Block Store). Die Datenschutzerklärung nennt die Speicherung.
  - **Risiko:** Block Store ist für neue Anmelde-Integrationen bereits abgelöst (Nachfolger: Restore Credentials, dessen Daten bei Deinstallation gelöscht werden). Google kann das Verhalten ändern. Die Testzeit-Logik darf deshalb nie davon abhängen, dass der Speicher verfügbar ist: Fehlt er, beginnt eine neue Testzeit.
  - **Hingenommene Lücken:** ausgeschaltete Android-Sicherung, Zurücksetzen des Geräts, neues Gerät. Wer die Testzeit umgehen will, schafft es. Ziel ist nur, die einfache Neuinstallation bei den meisten Nutzern abzufangen. Ein wirklich sicherer Schutz bräuchte einen eigenen Server und widerspräche dem Grundsatz der App.
  - **Vor der Einführung erneut prüfen:** ob das Bezahlsystem inzwischen Testzeiträume für Einmalkäufe bietet. Das wäre die saubere Lösung, weil Google dann die Berechtigung am Konto des Nutzers prüft.
  - Block Store gehört zu den proprietären Play-Diensten und kommt wie die Bezahlbibliothek nur in die Play-Variante.
  - Wer die App vor Einführung des Bezahlmodells installiert hat, behält sie voraussichtlich kostenlos. Die Entscheidung fällt bei der Einführung.
- **M9 Vorbereitung in Version 1:** Die beiden Build-Varianten (`foss` und `play`) werden von Anfang an angelegt. Die Frage „Darf die Überwachung starten?" läuft über eine einzige Schnittstelle, die in Version 1 immer Ja antwortet. So lässt sich das Bezahlmodell später einbauen, ohne Watchdog und Service anzufassen.
- **M10 Lizenz und fremde Beiträge (entschieden):** Die Lizenzdatei enthält von Anfang an eine Zusatzerlaubnis nach Abschnitt 7 der GPLv3, die das Verbinden mit der Bezahlbibliothek von Google Play gestattet. Damit dürfen fremde Beiträge später in der Play-Variante mit ausgeliefert werden, ohne dass jeder Beitragende einzeln zustimmen muss. Eine Zustimmungserklärung (CLA) ist dann nicht nötig. Der genaue Wortlaut wird vor der ersten Annahme eines fremden Beitrags geprüft.

Die Punkte dieses Abschnitts sind keine Rechtsberatung und sollten vor einer Veröffentlichung mit Einnahmen geprüft werden. Spenden sind Einnahmen und können steuerlich relevant sein.

### 12.6 Name, Kennungen und Projektseite

| Punkt | Festlegung |
|---|---|
| Name der App | NapReceiver |
| Anzeigename im Store | Vorerst „NapReceiver" mit beschreibendem Zusatz, etwa „NapReceiver: Baby Monitor for RTSP Cameras". Wird vor der Veröffentlichung verfeinert. |
| GitHub-Konto | SanielDous |
| Repository (Vorschlag) | `github.com/SanielDous/NapReceiver` |
| Paketname (`applicationId`) | `io.github.sanieldous.napreceiver`, durchgehend klein geschrieben. Nach einer Veröffentlichung im Play Store nicht mehr änderbar. |
| Debug-Build | Eigene Kennung mit Endung `.debug`, damit Test- und Release-Version nebeneinander installiert sein können |
| Projektseite (Vorschlag) | `sanieldous.github.io/NapReceiver` über GitHub Pages |

**Projektseite**

- **W1 Zweck:** Die Seite stellt die App vor, nennt die Bezugsquelle und enthält eine Anleitung zur Einrichtung einer Kamera. **Entscheidung vom 12.12.2026:** Die Seite nennt nur die Play-Variante mit ihrem geplanten Preis (M7: 7 Tage testen, danach einmalig rund 5 €), solange es sie nicht gibt als „geplant“ und „noch nicht erhältlich“. Sie wirbt nicht mit einer kostenlosen Fassung, nennt weder F-Droid noch GitHub-Releases oder APK-Downloads; GitHub steht nur in der Fußzeile als „Quelltext“ (und in der Datenschutzerklärung als Kontakt und Hoster). Die Startseite hat einen Abschnitt „Im Alltag“ (Bedienung nachts, Akku, Vibration bei Geräusch, anschwellender Alarmton, Grenzen wie zwei Handys an einer Tapo und eine Kamera zur Zeit) und einen eigenen Abschnitt „Was die App nicht kann“; sie nennt dort nur, was diese Spezifikation belegt.
- **W1a Anleitung und Kameraliste (Issue #31):** Die Anleitung zur Einrichtung ist herstellerneutral: Kamera mit der Hersteller-App einrichten und aktualisieren, lokalen Stream mit eigenem, sicherem Passwort einschalten, Kamera in der App suchen und Überwachung starten, optional den Internetzugang der Kamera im Router sperren. Auf der Projektseite (Entscheidung vom 12.12.2026) sind es sechs Schritte: einrichten und aktualisieren, lokaler Stream, feste Adresse, Kamera in der App, Kamera am Kinderbett aufstellen, Alarm testen. Die Internetsperre ist ein optionaler Abschnitt nach den Schritten; die Warnung vor Portfreigaben steht schon in Schritt 2. Ein Abschnitt „Wenn es nicht klappt“ auf jeder Sprachfassung fasst die Hilfe aus `docs/camera-setup.md` für Eltern zusammen. Die Kurzfassung steht in README und Store-Beschreibung, die ausführliche auf der Projektseite. Eine Kameraliste trennt getestete Modelle von solchen, die nach Dokumentation funktionieren sollten, und nennt verbreitete Modelle ohne lokalen Stream. Erste Fassungen: `docs/camera-setup.md` und `docs/cameras.md`.
- **W1b Anleitung „Video-Babyphone selbst zusammenstellen" (Issue #31):** Eine eigene Seite zeigt ein vollständiges Beispiel aus Kamera und App: was man braucht, was es ungefähr kostet, Einrichtung in Schritten. Vorgestellt wird das getestete Setup mit der Tapo C110. Die Seite nennt ehrlich, was dazugehört (WLAN, ein Android-Handy als Empfänger) und was die App nicht ist (kein Medizinprodukt, kein Ersatz für Aufsicht). Preise stehen als ungefähre Angabe mit Datum, nicht als festes Versprechen. Die App steht mit dem geplanten Preis der Play-Variante in der Tabelle (W1). Stand Dezember 2026: Kamera rund 25 € (günstigster Preis 24,90 €, ohne Nennung eines Händlers), zusammen mit der App rund 30 €. Die Adressen tragen die Wörter, nach denen Eltern suchen: `build-your-own-baby-monitor.html` und `de/babyphone-selbst-zusammenstellen.html`.
- **W1c Partnerlink (gewünscht, vor der Einführung zu prüfen):** Der Link zur Kamera darf ein Partnerlink sein. Bedingungen: als Werbung gekennzeichnet, mit dem vom Partnerprogramm verlangten Hinweis; ein einfacher Textlink ohne Bilder, Skripte oder Widgets des Händlers (W4); nur auf der Projektseite, nicht in der App und nicht im Store-Eintrag. Ein Partnerlink macht die Seite geschäftsmäßig und damit voraussichtlich impressumspflichtig (siehe unten). Die Regeln des Partnerprogramms zu Preisangaben und zur Freischaltung der Seite sind vor der Einführung zu lesen.
- **W1d Auffindbarkeit:** Die Seite soll über Suchmaschinen gefunden werden. Dafür: aussagekräftige Titel und Beschreibungen je Seite, `sitemap.xml`, keine Sperre in `robots.txt`, Sprachfassungen mit `hreflang` verknüpft, Links aus README und Store-Eintrag. Die Anmeldung bei der Google Search Console erfolgt über eine Prüfdatei im Repository und ist kein Tracker auf der Seite. Voraussetzung ist, dass die Seite öffentlich erreichbar ist.
- **W2 Pflichtseiten:** Die Datenschutzerklärung liegt dort und wird aus dem Store verlinkt. Falls ein Impressum nötig ist, liegt es ebenfalls dort. Stand: Die Datenschutzerklärung liegt als `privacy.html` und `de/datenschutz.html` vor, verlinkt aus der Fußzeile jeder Seite und in der Sitemap. Sie nennt als Kontakt die öffentlichen Issues des Projekts; Name und Anschrift des Verantwortlichen fehlen noch und müssen vor dem Store-Eintrag ergänzt werden. Den Teil zur Play-Variante (Kauf über Google Play, Zeitstempel der Testzeit im Block Store, M8) kennzeichnet sie als geplant. Ein Impressum liegt nur als Entwurf mit Platzhaltern unter `docs/site-drafts/`, außerhalb der veröffentlichten Seite; dort steht auch, wie es veröffentlicht wird.
- **W3 Technik:** Statische Seite aus dem Repository (Ordner `docs` oder eigener Zweig), gebaut und veröffentlicht durch die Pipeline. Englisch und Deutsch.
- **W4 Passend zum Versprechen der App:** keine Tracker, keine Analyse, keine extern geladenen Schriften oder Skripte.
- **W5 Zeitpunkt:** Eine einfache Fassung entsteht mit der ersten öffentlichen Version (Meilenstein 5). Vorher reicht die README.
- **W6 Stand:** Eine erste Fassung liegt im Ordner `site/`: handgeschriebenes HTML und CSS ohne Generator und ohne Skripte, je eine Startseite und die Anleitung aus W1b auf Englisch und Deutsch, `sitemap.xml` und `robots.txt`. Die Pipeline prüft HTML und Links in jedem Pull-Request, der die Seite berührt. Das Veröffentlichen ist abgeschaltet, bis das Repository öffentlich ist; eingeschaltet wird es mit der Variable `PAGES_ENABLED` (Beschreibung in `.github/workflows/site.yml`). Dazu kommen die Datenschutzerklärung auf Englisch und Deutsch (W2). Noch offen: Name und Anschrift des Verantwortlichen in der Datenschutzerklärung und gegebenenfalls das Impressum (W2), Partnerlink (W1c), Bildschirmfotos.

**Zu klären vor der Veröffentlichung**

- Ob ein Impressum nötig ist. Ein Impressum enthält in der Regel eine ladungsfähige Postanschrift, die dann öffentlich im Netz steht. Das ist bei der Entscheidung für Play Store und Bezahlmodell zu bedenken. Ein Partnerlink auf der Projektseite (W1c) löst die Frage voraussichtlich schon vor dem Bezahlmodell aus.
- Ob der Name NapReceiver im Play Store und auf F-Droid frei ist. Eine kurze Websuche fand keinen Treffer, die Stores selbst wurden nicht durchsucht.

### 12.7 Releases und Store-Eintrag aus der Pipeline

Entscheidung vom 10.12.2026 (Issue #33).

- **R1 Versionen:** Releases entstehen mit semantic-release. Die Version und der Changelog ergeben sich aus den Commits auf `main`.
- **R2 Titel der Pull-Requests:** Pull-Requests werden per Squash gemergt, ihr Titel wird zur Commit-Nachricht. Er folgt dem Format „Conventional Commits" (`feat: ...`, `fix: ...`, `docs: ...`). Die Pipeline prüft das ab sofort.
- **R3 Versionsnummer für Android:** Der `versionCode` wird aus der Version berechnet, zum Beispiel 1.4.2 → 10402. Die Versionen beginnen bei 0.1.0 und bleiben bei 0.x, bis ein Pull-Request mit `!` im Titel die Version 1.0.0 festlegt. Die Version steht nicht in `app/build.gradle.kts`, die Pipeline übergibt sie beim Bauen; ohne sie gilt 0.1.0.
- **R4 Release-Workflow:** Bei einem Merge auf `main` legt die Pipeline Tag und GitHub-Release an. Das Release enthält nur die Release-Notes, keine App-Datei (Entscheidung vom 12.12.2026, 12.3; zuvor sollten APK und App Bundle angehängt werden). Vor dem Tag baut sie die signierte APK der Variante `foss` und prüft sie (Version, gültige Signatur, nicht der Debug-Schlüssel); scheitert das, entsteht weder Tag noch Release. Die APK wird weder an das Release gehängt noch als Artefakt des Laufs aufbewahrt. Sie lädt nichts in den Play Store. Entsteht mit Meilenstein 5. Stand: Der Workflow ist vorbereitet; das App Bundle der Variante `play` kommt mit den Play-Workflows (R6). Ein Probelauf von Hand auf `main` signiert ebenfalls und bewahrt die APK nur auf Wunsch (Eingabe beim Start, aus als Voreinstellung) einen Tag lang als Artefakt auf, damit der Projektinhaber sie vor den Play-Workflows auf einem Handy ausprobieren kann. Solange die Secrets für die Signatur oder das Start-Tag `v0.0.0` fehlen oder der Schalter (Repository-Variable `RELEASES_ENABLED`) nicht auf `true` steht, legt er weder Tag noch Release an. Die Secrets für die Signatur liegen in der GitHub-Umgebung `release`, die nur `main` nutzen darf (ohne manuelle Freigabe); Pull-Requests sehen sie nicht. Die Release-Notes stehen nur im GitHub-Release, `CHANGELOG.md` wird nicht fortgeschrieben. Einrichtung: `docs/releasing.md`.
- **R5 Ablage des Store-Eintrags:** Titel, Beschreibungen, „Was ist neu" und Bilder liegen im Repository unter `fastlane/metadata/android/<Sprache>/`. F-Droid liest dieselben Ordner. Die Ordner dürfen vor den Workflows entstehen.
- **R6 Version im Play Store:** Ein eigener Workflow lädt das Bundle eines gewählten Releases in eine gewählte Spur. Er läuft nur, wenn er von Hand ausgelöst wird. Weil das GitHub-Release kein Bundle enthält (R4), entscheidet sich mit diesem Workflow, woher er es nimmt (etwa neu gebaut aus dem Tag). Offen ist auch, ob der Release-Schlüssel aus `docs/releasing.md` als Upload-Schlüssel für Play App Signing dient oder ein eigener entsteht; das entscheidet der Projektinhaber.
- **R7 Store-Eintrag abgleichen:** Ein zweiter Workflow überträgt Texte und Bilder, ohne ein Paket hochzuladen. Auch er läuft nur von Hand.
- **R8 Prüflauf und Hinweis auf Änderungen:** Jeder Pull-Request, der den Store-Eintrag berührt, wird geprüft (Längen der Texte, Größen der Bilder), ohne etwas hochzuladen. Weicht der Stand im Repository vom veröffentlichten Store-Eintrag ab, macht die Pipeline das sichtbar, damit der Abgleich nicht vergessen wird. Die Form des Hinweises ist in Issue #33 offen.
- **R9 Zeitpunkt:** R6 bis R8 entstehen, wenn das Play-Konto geklärt ist (G1). Schlüssel für Signatur und Dienstkonto liegen nur als Secrets in GitHub.
- **R10 Nicht automatisierbar:** App anlegen, Einstufung der Inhalte, Zielgruppe, Erklärungen zu Foreground-Service und Berechtigungen, Preis und Länder bleiben Handarbeit in der Play Console.

### 12.4 Folgen für die Meilensteine

- Der Prototyp (Meilenstein 1) bleibt klein und dient nur den Fragen aus Abschnitt 8.
- Ab Meilenstein 2 gelten O3, O5, O10 und O14, damit später nichts umgebaut werden muss.
- Die Ende-zu-Ende-Tests aus Abschnitt 13 entstehen zusammen mit dem Watchdog in Meilenstein 2, nicht danach.
- Neuer Meilenstein 5 vor „Später": Erststart-Führung, Hersteller-Hinweise, zweite Kamera-Vorlage, Tests mit fremden Geräten, Vorbereitung der Veröffentlichung im Play Store (seit der Entscheidung vom 12.12.2026, 12.3; zuvor: Veröffentlichung auf GitHub und F-Droid).
- Vor dem ersten Release im Play Store prüfen drei getrennte UX-Reviews die App, das Repository und die Projektseite (Issue #43). Befunde, die den Einstieg oder den Alarm betreffen, werden vor dem Release behoben.

## 13. Ende-zu-Ende-Tests in der Pipeline

Ziel: Jede Änderung wird automatisch gegen eine künstliche Kamera geprüft, mit der echten App im Emulator. Die Tests decken genau die Fälle ab, in denen ein Babyphone versagen darf und es nicht merken würde.

### 13.1 Aufbau

| Baustein | Aufgabe |
|---|---|
| Android-Emulator | Führt die echte App aus, hardwarebeschleunigt (KVM) auf einem Linux-Runner von GitHub Actions |
| RTSP-Server (MediaMTX) | Spielt die Kamera, im Docker-Container auf dem Runner (`e2e/start-camera.sh`, Image über Tag und Digest festgelegt). Mit Benutzername und Passwort, wie eine echte Kamera. Pfade: `cam` mit Bild und Ton, `aac` nur mit Ton im Format AAC, `empty` ohne Stream, der wie eine Kamera auf einen falschen Pfad mit 404 antwortet. |
| ffmpeg | Erzeugt im selben Container den künstlichen Stream: Testbild mit laufendem Zähler (H.264) und ein Sinuston von 1000 Hz (G.711 A-law, für `aac` AAC) |
| Störschicht (`TcpRelay`) | Ein Relay im Prozess der App, zwischen App und Server auf einem Port des Telefons. Es simuliert Netzfehler: Abbruch und Verweigern neuer Verbindungen, Hänger ohne Abbruch, eine Kamera, die die Anmeldung beantwortet, aber keine Medien sendet, nur RTCP und einen verzögerten ersten Ton. Verzögerung, Drossel und das gezielte Verwerfen nur der Tonspur kann es noch nicht (Szenarien 8 und 11, Issue #30). Dazu `SilentPort` (eine Adresse, die nie antwortet) und `LoopbackChatter` (Datenverkehr ohne Stream). |
| Testtreiber | Instrumentierungstests in der App (`app/src/androidTest`): Compose-UI-Tests für die Oberfläche, Service-Tests mit Testhaken der App (`*ForTests`, wirksam nur in debugfähigen Builds), etwa für einen Anruf, die Kamerasuche oder einen verweigerten Start des Service. Ein Neustart des Prozesses wird nachgestellt (Szenario 13). Die Tests steuern die Störschicht selbst; auf dem Runner läuft außer dem Server kein Steuerskript. UI Automator ist nicht eingebunden. |

Der Emulator erreicht den Runner über die feste Adresse `10.0.2.2`.

### 13.2 Voraussetzungen in der App

- **T1 Prüfbarer Zustand:** Der Watchdog-Zustand und die Zeitpunkte der Wechsel sind für Tests auslesbar. Die Schnittstelle existiert nur im Debug-Build.
- **T2 Tonprüfung ohne Lautsprecher:** Ob wirklich Ton ankommt, prüfen die Tests über die Pegelmessung der App (F30) und eine Frequenzerkennung auf den dekodierten Daten. Der Sinuston muss mit der erwarteten Frequenz und Lautstärke erkannt werden. Die Audioausgabe des Emulators wird nicht aufgenommen.
- **T3 Kurze Fristen:** Schonfrist, Wartezeiten und Wiederholungen sind für Tests einstellbar, damit ein Szenario in Sekunden statt Minuten läuft. Die Produktivwerte werden in Unit-Tests abgesichert.
- **T4 Alarm prüfbar:** Der Test kann feststellen, dass der Alarmton gestartet wurde, auf welchem Kanal, und dass die Benachrichtigung sichtbar ist.

### 13.3 Szenarien

**Grundfunktion**

1. Start der Überwachung: Zustand „Verbunden", Testton wird erkannt, Bild läuft.
2. Falsche Zugangsdaten: verständliche Fehlermeldung, kein Alarm, keine Endlosschleife von Anmeldeversuchen.
3. App in den Hintergrund: Ton wird weiter erkannt. Der Server meldet, dass nur noch die Audiospur angefordert ist (prüft F10 und beantwortet P1 dauerhaft).
4. App aus der Übersicht wischen: Service läuft weiter, Ton wird weiter erkannt.

**Ausfälle**

5. Server wird beendet: „Unterbrochen" innerhalb der Erkennungszeit, Alarm nach der Schonfrist.
6. Server kommt zurück: Wiederverbindung ohne Zutun, Alarmton verstummt, Hinweis bleibt stehen.
7. Hänger ohne Abbruch: Die Verbindung bleibt offen, aber es kommen keine Daten mehr. Der Watchdog erkennt das wie einen Abbruch. Das ist der wichtigste Test, weil dieser Fall bei gewöhnlichen Playern unbemerkt bleibt.
8. Nur die Audiospur fällt aus, Video läuft weiter: Alarm.
9. WLAN am Gerät aus und wieder an: Alarm nach Schonfrist, danach Wiederverbindung.
10. Kurze Störung unterhalb der Schonfrist: kein Alarm, Ton kommt zurück.
11. Hoher Paketverlust und Verzögerung: kein Absturz, Verzögerung bleibt unter dem Grenzwert oder die App verbindet neu.

**Dauer und Wechsel**

12. 20 Wechsel zwischen Vordergrund und Hintergrund: kein Fehlalarm, Tonlücke je Wechsel unter 2 Sekunden, am Server nie mehr als eine Verbindung gleichzeitig (prüft F15).
13. Prozess wird vom System beendet: Der Service startet neu und die Überwachung läuft weiter, oder der Nutzer wird benachrichtigt. Im Emulator nur nachgestellt: Die Tests hinterlassen, was ein toter Lauf hinterlässt, und starten den Service so, wie Android ihn neu startet. Ob Android ihn wirklich neu startet, prüft Abnahmetest 12.
14. Dauerlauf (nächtlicher Job, nicht bei jedem Commit): 2 Stunden im Hintergrund mit gesperrtem Bildschirm, ohne Fehlalarm und ohne Speicherzuwachs.

**Formate**

15. Matrix aus Video (H.264, H.265) und Audio (PCMA, PCMU, AAC, Opus): Jede Kombination wird abgespielt oder führt zu einer verständlichen Meldung.
16. Stream ohne Audiospur: klare Meldung, dass keine Überwachung möglich ist. Ebenso eine Kamera, die die Anmeldung beantwortet, aber weder Ton noch Bild sendet: nie „Verbunden", nach der Schonfrist die Meldung, dass die Überwachung nicht gestartet ist, weil die Kamera keinen Ton sendet (F22a, Issue #102).

**Kamerasuche**

17. Port-Probe findet den Testserver im Netz des Emulators und zeigt ihn in der Liste.
18. Adresse der Testkamera ändert sich während der Überwachung: Die App findet sie neu und verbindet sich, ohne Alarm, wenn es innerhalb der Schonfrist gelingt (prüft F38).
19. ONVIF-Suche und Abfrage der Stream-Adressen gegen einen simulierten ONVIF-Dienst. Falls Multicast im Emulator nicht zuverlässig läuft, wird dieser Teil als Integrationstest ohne Emulator geprüft.

**Berechtigungen**

20. Zugriff auf das lokale Netz verweigert (nur Android 17 und neuer): klare Meldung, kein Alarm, nach Erteilen läuft die Überwachung an.
21. Berechtigung wird während der Überwachung entzogen: Die App meldet die Ursache richtig.

**Ausgabe**

22. Kopfhörer oder Bluetooth-Gerät verbunden (im Emulator simuliert): Der Alarm wird auch auf den Lautsprecher geleitet.

### 13.4 Einordnung in die Pipeline

| Stufe | Inhalt | Auslöser |
|---|---|---|
| Schnell | Unit-Tests (Zustandsautomat des Watchdogs, Wartezeiten), Lint | Jeder Commit |
| Ende-zu-Ende | Szenarien 1 bis 13 und 17 bis 22 auf der neuesten Android-Version (Entscheidung in Issue #7, siehe T4b) | Jeder Pull-Request |
| Breit | Alle Szenarien einschließlich Format-Matrix, über dieselben drei Versionen | Nächtlich und vor jedem Release |
| Dauerlauf | Szenario 14 auf der neuesten Version | Nächtlich |

- **T4a Matrix:** Die Android-Versionen stehen an einer Stelle der Pipeline-Konfiguration. Erscheint eine neue Hauptversion, wird sie ergänzt und die älteste entfernt. Szenarien, die nur ab einer bestimmten Version gelten, werden auf älteren übersprungen und nicht als bestanden gezählt.
- **T4b Laufzeit:** Ziel sind höchstens 20 Minuten je Pull-Request. Reicht das nicht, läuft auf dem Pull-Request nur die neueste Version und die volle Matrix nächtlich. Damit das Ziel hält, laufen die Ende-zu-Ende-Tests in drei Teilen gleichzeitig, jeder mit eigenem Emulator und eigener Testkamera. Die Teile 1 und 2 nennen ihre Testklassen, nach Laufzeit ausgeglichen (`e2e/shard-args.sh`); Teil 3 führt alle übrigen aus, so dass eine neue Testklasse nie verloren geht. Die Prüfung „End-to-end tests" ist nur grün, wenn alle drei Teile bestanden haben.
- **T4c Nächtlicher Lauf:** `.github/workflows/nightly.yml` führt jede Nacht auf `main` (und von Hand gestartet) alle Ende-zu-Ende-Tests aus, auf API 36 wie die Pull-Requests und auf API 37.0, dem `targetSdk`. Die Versionen stehen dort in der Matrix, die des Pull-Requests in `ci.yml`. Jede Version läuft in denselben drei Teilen, und jeder Teil führt seine Tests dreimal hintereinander auf demselben Emulator aus (`e2e/repeat-tests.sh`). Ein Test, der in einigen Durchläufen fehlschlägt, aber nicht in allen, steht als wackelig getrennt von denen, die immer fehlschlagen (`e2e/junit-summary.py --repeats`). Die Ergebnisse liegen je Version und Teil im Artefakt `nightly-results-<API>-shard-<n>`. Eine rote Nacht öffnet das Issue „Nightly tests failing“ (Label `nightly`) mit der Zusammenfassung oder ergänzt das offene um einen Kommentar; die nächste grüne Nacht schließt es. Die Zusammenfassung nennt außerdem, ob es eine neuere Version des Images der Testkamera gibt; festgelegt bleibt es von Hand. Auf API 37.0 bootet der Emulator, aber sein H.264-Decoder versagt (SELinux verweigert dem Codec-Dienst den Puffer der App), so dass jeder Test mit Bild an einer gescheiterten Verbindung zur Kamera scheitert; bis ein neueres Image das behebt, darf API 37.0 fehlschlagen, ohne die Nacht rot zu machen, und seine Ergebnisse stehen trotzdem in der Zusammenfassung. Noch nicht nächtlich laufen die Format-Matrix (15), der Dauerlauf (14) und ältere Android-Versionen.

- **T5** Schlägt ein Szenario fehl, sichert die Pipeline Logcat, eine Bildschirmaufnahme und das Server-Log als Artefakte (je Teil `e2e-results-1` bis `e2e-results-3`). Die Bildschirmaufnahme fehlt noch (Issue #30). Die fehlgeschlagenen Tests stehen mit Klasse, Methode und Anfang der Meldung in der Zusammenfassung des Laufs, ohne dass man die Artefakte laden muss.
- **T6** Tests mit Zeitbedingungen messen gegen die Uhr des Geräts und haben feste Toleranzen, damit langsame Runner keine Scheinfehler erzeugen.

### 13.5 Was der Emulator nicht prüfen kann

Diese Punkte bleiben Handtests auf echten Geräten (Abschnitt 9):

- Das Beenden im Hintergrund durch Energiesparfunktionen der Hersteller.
- Echter Tiefschlaf des Geräts über Stunden und das Verhalten des WLAN-Chips dabei.
- Ob der Alarm tatsächlich hörbar ist, auch bei „Nicht stören" und mit Bluetooth-Geräten.
- Hardware-Decoder echter Geräte und die Eigenheiten echter Kameras (z. B. Abbrüche nach vielen Stunden).

## 14. Einstellungen und Voreinstellungen

### 14.1 Grundsätze

- **S1** Alles, was eine Vorliebe des Nutzers ist, ist einstellbar.
- **S2** Jede Einstellung hat eine Voreinstellung, mit der die App ohne Anpassung sicher und sinnvoll arbeitet. Nach der Einrichtung der Kamera muss niemand die Einstellungen öffnen.
- **S3** Die Einstellungen sind zweigeteilt: wenige Grundeinstellungen sichtbar, der Rest unter „Erweitert". Umgesetzt (Issue #93): Die Einstellungen stehen in Gruppen mit Überschrift: „Alarm“ (Schonfrist, Vibration, Alarmton, Alarmlautstärke; erweitert: Erkennungszeit, Verstummen bei Wiederverbindung, Anschwellen, Wiederholung, längste Wartezeit), „Ton und Anrufe“ (nur erweitert: Verhalten bei Anrufen, Vibration bei Geräusch, Hinweis bei langer Stille), „Warnungen vor dem Start“ (Akku; erweitert: Medienlautstärke, Bluetooth), „Anzeige“ (Design; erweitert: Bildschirm anlassen, Pegel in der Benachrichtigung, Erinnerung nach Neustart) und „Diagnose“ (nur erweitert: Diagnose-Log). Der Schalter „Erweiterte Einstellungen zeigen“ steht ganz oben; eingeschaltet erscheinen die erweiterten Einstellungen in ihren Gruppen, Gruppen ohne Grundeinstellung erst dann. Danach folgen Einstellungsdatei (S7), Einrichtung und „Alle zurücksetzen“. „Zurück“ steht oben links als Pfeil. Der Text zur Einstellungsdatei hat drei kurze Sätze: keine Passwörter in der Datei; Einlesen ersetzt die Einstellungen und holt die beim Sichern benutzte Kamera, die danach die benutzte ist; ihr Passwort bleibt nur bei gleicher Kamera, Adresse und gleichem Benutzernamen.
- **S4** Jede Einstellung zeigt einen kurzen Erklärtext und ihren Standardwert. Einzelne Werte und alle Werte zusammen lassen sich auf den Standard zurücksetzen.
- **S5** Einstellungen, die die Sicherheit betreffen, haben feste Grenzen. Wer einen Wert in Richtung „weniger sicher" verändert, sieht einen Hinweis auf die Folge. Ton und Vibration des Alarms lassen sich nicht beide abschalten.
- **S6** Kamerabezogene Werte (URLs, Verstärkung, Rauschsperre, „Im Hintergrund nur Audio anfordern") gelten je Kamera. Sie stehen in der Oberfläche bei der Kamera, nicht verstreut zwischen den Einstellungen der App, damit klar ist, wofür sie gelten. Alarm und Warnungen gelten für die ganze App.
- **S7** Einstellungen lassen sich als Datei sichern und wieder einlesen. Passwörter sind in der Datei nicht enthalten. Die Datei ist eine Textdatei mit den Einstellungen der App und den Kameras (Name, Adressen ohne Zugangsdaten, Verstärkung, Rauschsperre, Benutzername, Kennung nach F38, Markierung der benutzten Kamera). Eine Kamera, deren Adresse ein Passwort an anderer Stelle enthalten kann (etwa im Pfad), wird nicht in die Datei geschrieben; die App nennt sie beim Sichern. Der gewählte Alarmton steht nicht in der Datei. Beim Einlesen werden die Einstellungen der App ersetzt und Werte in ihre Grenzen gezwungen (S5). Version 1 arbeitet mit einer Kamera: Eingelesen wird die Kamera, die beim Sichern benutzt wurde. Sie ersetzt dieselbe Kamera oder kommt hinzu und wird die benutzte Kamera; die bisherige bleibt gespeichert. Ein gespeichertes Passwort bleibt nur erhalten, wenn Kamera, Adresse des Geräts und Benutzername übereinstimmen. „Im Hintergrund nur Audio anfordern“ steht nicht in der Datei (F10b). Einlesen geht nur, solange die Überwachung aus ist.
- **S8** Die Voreinstellungen stehen an einer Stelle im Quelltext und sind durch Unit-Tests abgesichert. Die Ende-zu-Ende-Tests nutzen dieselben Einstellungen mit verkürzten Werten (T3).

### 14.2 Grundeinstellungen

| Einstellung | Voreinstellung | Bereich |
|---|---|---|
| Schonfrist bis zum Alarm | 30 s | 10 bis 120 s |
| Alarmton | Standard-Alarmton des Systems | Auswahl aus Systemtönen über die Tonauswahl des Handys; „stumm“ ist nicht wählbar. Gespielt werden nur Töne des Handys. Spielt der gewählte Ton nicht, nutzt der Alarm den Ton des Handys und vibriert. |
| Alarmlautstärke | Alarmlautstärke des Systems | System oder immer maximal. „Immer maximal“ stellt die Alarmlautstärke des Handys für die Dauer des Alarms aufs Maximum und danach zurück, außer der Nutzer hat sie währenddessen verändert. |
| Vibration beim Alarm | An | An, Aus |
| Rauschsperre | Aus | Aus, oder Schwelle von −60 bis −20 dBFS |
| Verstärkung | 0 dB | 0 bis +20 dB |
| Ton anderer Apps (Musik, Videos) | Babyphone läuft mit | Babyphone läuft mit, anderer Ton wird leiser, Babyphone pausiert |
| Warnung bei niedrigem Akku | 15 % | Aus, 5 bis 30 % |
| Design | Dunkel | Dunkel, wie System. Der Alarmbildschirm bleibt immer dunkel. |

### 14.3 Erweiterte Einstellungen

| Einstellung | Voreinstellung | Bereich |
|---|---|---|
| Erkennungszeit ohne Audiodaten | 5 s | 3 bis 15 s |
| Alarmton verstummt bei Wiederverbindung | An | An, Aus (dann nur durch Bestätigen) |
| Alarmton schwillt an | Über 5 s | Aus, 5 bis 30 s. Der Ton beginnt bei 30 % seiner Lautstärke; die Vibration beginnt sofort. |
| Wiederholung nach Bestätigen | 5 min | 1 bis 30 min |
| Längste Wartezeit zwischen Verbindungsversuchen | 10 s | 5 bis 60 s |
| Im Hintergrund nur Audio anfordern | Aus | An, Aus. Steht bei der Kamera. Lässt sich erst einschalten, wenn ein kurzer Test mit den eingetragenen Adressen gezeigt hat, dass die Kamera bei reiner Audio-Anforderung wirklich Ton sendet (F10b). |
| Hinweis bei langer Stille (F29a) | Nach 30 min | Aus, 10 bis 240 min |
| Bild in der Benachrichtigung, etwa einmal pro Minute (F11a) | Aus | An, Aus |
| Eigene URL für den Hintergrund | Leer (Haupt-URL) | Beliebige RTSP-URL |
| Warnung bei leiser Medienlautstärke | Unter 30 % | Aus, 10 bis 50 % |
| Warnung bei niedriger Alarmlautstärke (F27) | An | An, Aus. Warnt unter der Hälfte; bei null warnt die App immer. Teil der Einstellungsdatei und von „Alle Einstellungen zurücksetzen“. |
| Warnung bei Bluetooth-Ausgabe | An | An, Aus |
| Verhalten bei Anrufen | Pausieren und fortsetzen | Pausieren, leiser stellen |
| Vibration bei Geräusch von der Kamera | Wenn der Ton aus ist | Immer; wenn der Ton aus ist (Anruf, stummgeschaltet, Medienlautstärke null); nie (#67). Bei anhaltendem Geräusch dreimal, dann einmal pro Minute. |
| Bildschirm bei sichtbarem Video anlassen | An | An, Aus |
| Pegelanzeige in der Benachrichtigung | An | An, Aus |
| Nach Neustart des Handys an den Start erinnern | Aus | An, Aus. Lief die Überwachung, als das Handy neu gestartet ist, zeigt die App nach dem ersten Entsperren die Benachrichtigung „Überwachung ist seit dem Neustart aus“. Ein Tipp öffnet die App und startet die Überwachung der benutzten Kamera auf dem Weg des Startknopfs, mit den Prüfungen vor dem Start (F27 bis F29). Ist dabei die Kamera-Seite offen, wird sie erst verlassen, mit der Frage nach ungespeicherten Änderungen; nach „Kamera löschen“ und während eines Alarms startet nichts (F1). Von selbst startet nichts (Abschnitt 7). „Lief“ heißt: gestartet und weder vom Nutzer beendet noch am Start gescheitert (F22a). Die Benachrichtigung verschwindet, sobald die Überwachung läuft oder die App geöffnet wird. Ohne Erlaubnis für Benachrichtigungen und ohne gespeicherte Kamera erscheint nichts. Keine Erinnerung kommt auch, wenn die App zwangsweise beendet wurde, wenn ihre Akkunutzung auf „Eingeschränkt“ steht oder auf Handys, die Apps den Autostart sperren (Xiaomi, Huawei und ähnliche), bis die App einmal geöffnet wurde. Meldet Android den Neustart erst, wenn die Überwachung schon wieder läuft, erscheint nichts. |
| Ausführliches Diagnose-Log (An: zusätzlich jede Nachricht zwischen App und Kamera und jede Messung der Datenrate, auch beim Verbindungstest; diese Zeilen reichen höchstens etwa eine Stunde zurück; gilt sofort. Das kurze Ereignis-Log nach N4 läuft unabhängig davon immer) | Aus | An, Aus |

### 14.4 Nicht einstellbar

- Der Alarm bei Verbindungsverlust lässt sich nicht ganz abschalten. Wer keine Überwachung will, beendet sie.
- Der Watchdog arbeitet immer auf den Rohdaten, unabhängig von Rauschsperre und Stummschaltung.
- Es wird nie mehr als eine Verbindung zur Kamera geöffnet.

Die Voreinstellungen für Erkennungszeit, Schonfrist und Akkuwarnung sind erste Annahmen. Sie werden nach den Nachttests aus Meilenstein 4 überprüft und bei Bedarf angepasst.

## 16. Erkenntnisse aus der Vorarbeit

Die Punkte sind nach Verlässlichkeit gekennzeichnet: **[geprüft]** an einem Referenzgerät bestätigt, **[belegt]** durch Dokumentation oder Berichte gestützt, **[Annahme]** noch zu prüfen.

### 16.1 Tapo C110 und RTSP

- **[belegt]** Stream-Adressen: `rtsp://BENUTZER:PASSWORT@<IP>:554/stream1` (hohe Qualität, 2K) und `/stream2` (niedrige Qualität). Benutzer und Passwort sind das Kamerakonto aus der Tapo-App, nicht das TP-Link-Konto. **[geprüft]** Weg in der deutschen Tapo-App (12.12.2026): Gerät (Kamera) → Geräteeinstellungen → Erweiterte Einstellungen → Kamerakonto. Ob „Kompatibilität mit Drittanbietern“ für NapReceiver eingeschaltet sein muss, ist nicht bestätigt, vermutlich nicht; die Anleitung nennt sie nur als letzten Ausweg.
- **[belegt]** Formate: Video H.264, Audio PCMA mit 8000 Hz (RTP-Payload-Typ 8). TP-Link plant keine weiteren Audioformate.
- **[belegt]** Die Kamera erlaubt nur wenige gleichzeitige RTSP-Verbindungen, berichtet werden zwei. Mit zwei Handys und einem weiteren Empfänger, etwa Home Assistant, ist die Grenze schnell erreicht. Abhilfe ist go2rtc als Verteiler.
- **[belegt]** Berichte über RTSP-Abbrüche nach etwa 24 Stunden bei Tapo-Kameras, über Rauschen im Audiokanal der C110 und über einen trägen HD-Stream bei einer neueren Hardware-Version. Daher der 24-Stunden-Test (P7) und die Verstärkungs- und Rauschsperren-Einstellung.
- **[geprüft]** Ohne Internet bekommt die Kamera keine Uhrzeit. Eine Ausnahme für NTP im Router behebt das.
- **[geprüft]** Beim Einbinden in Home Assistant trat der Fehler `-40211` (Handshake) auf. Ursache war die Option „Third-Party Compatibility" in der Tapo-App (in der deutschen App heute: Profil → Dienste von Drittanbietern → Kompatibilität mit Drittanbietern). Sie stand auf „an", wirkte aber erst nach Aus- und Wiedereinschalten. Das kann nach Firmware-Updates erneut nötig sein.
- **[belegt]** Die lokale Nutzung der Tapo-App ohne Internet ist offiziell nicht vorgesehen und verhält sich je nach Modell und Version unterschiedlich. Sie ist ein Bonus, auf den sich die Überwachung nicht stützt.

### 16.2 Media3 und RTSP

- **[belegt]** Der Media3-Leitfaden nennt für RTSP nur H264, AAC und AC3. Die API-Referenz (`RtpPayloadFormat`) führt zusätzlich unter anderem H265, PCMA, PCMU, Opus, VP8, L8 und L16. Der Leitfaden ist vermutlich veraltet. Maßgeblich ist der Test P3.
- **[belegt]** Zugangsdaten werden in der URL übergeben, Basic und Digest werden unterstützt. Standard ist RTP über UDP, bei ausbleibenden Paketen wechselt der Player vor Wiedergabebeginn selbst auf TCP. Die App fordert immer TCP an (E23).
- **[Annahme]** Bei deaktivierter Videospur fordert Media3 per SETUP nur die Audiospur an. Das ist der Kern von F10 und wird in P1 und im Ende-zu-Ende-Szenario 3 geprüft.
- **[Annahme]** Ein Wechsel der Spurauswahl während der Wiedergabe erfordert einen Neuaufbau der RTSP-Sitzung (P2).
- **[belegt]** G.711 hat eine feste Datenrate von 64 kbit/s und sendet auch bei Stille. Darauf beruht die Ausfallerkennung F19. Bei Formaten mit Sprechpausen-Unterdrückung (möglich bei Opus und AAC aus anderen Quellen) gilt das nicht zwingend. **Offen:** Die Erkennung braucht dafür eine zweite Grundlage, etwa RTCP-Berichte oder RTSP-Keepalive.

### 16.3 Lehren aus vorhandenen Apps

| App | Was sie kann | Was fehlt |
|---|---|---|
| Tapo-App | Zoom, Kamerafunktionen, lokal im WLAN nutzbar | Kein Ton im Hintergrund, schaltet nach Untätigkeit ab |
| VLC für Android | Kostenlos, spielt den Stream, Ton im Hintergrund möglich | Bleibt bei Abbruch still stehen, kein Alarm, keine Wiederverbindung |
| tinyCam Monitor PRO | Hintergrund-Audio, Rauschsperre, Pegelanzeige in der Benachrichtigung, Wiederverbindung | Kostenpflichtig, nicht quelloffen. Berichte, dass das Hintergrund-Audio neu gestartet werden musste |

Daraus folgen direkt F16 bis F26 (Wiederverbindung und Alarm), F30 (Pegelanzeige) und F31 (Rauschsperre).

### 16.4 Android und Play Store

- **[belegt]** Die Tester-Pflicht (12 Tester, 14 Tage) gilt nur für private Konten, die nach dem 13.11.2023 angelegt wurden.
- **[belegt]** Ab Android 14 entzieht der Play Store Apps ohne Anruf- oder Weckerfunktion die Vollbild-Benachrichtigung. Die App prüft das zur Laufzeit (G3).
- **[Annahme]** Einschränkungen im Play Store für `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (G4).
- **[belegt]** Ab Android 17 ist der Zugriff auf das lokale Netz für Apps mit Ziel-API 37 standardmäßig gesperrt und erfordert die Laufzeitberechtigung `ACCESS_LOCAL_NETWORK`. Apps mit niedrigerer Ziel-API behalten den Zugriff vorerst über die `INTERNET`-Berechtigung.
- **[belegt]** Video-Babyphones und WLAN nutzen beide das 2,4-GHz-Band. Für die App unerheblich, aber eine häufige Ursache für Aussetzer in fremden Haushalten und damit ein Punkt für die Hilfe-Seite.

## 19. Quellen

**Media3 und Android**

- Media3-Leitfaden zu RTSP: https://developer.android.com/media/media3/exoplayer/rtsp
- API-Referenz `RtpPayloadFormat`: https://developer.android.com/reference/androidx/media3/exoplayer/rtsp/RtpPayloadFormat
- Spurauswahl in Media3: https://developer.android.com/media/media3/exoplayer/track-selection
- Grenzen für Vollbild-Benachrichtigungen: https://source.android.com/docs/core/permissions/fsi-limits
- Berechtigung für das lokale Netz ab Android 17: https://developer.android.com/privacy-and-security/local-network-permission

**Google Play**

- Testpflicht für neue private Konten: https://support.google.com/googleplay/android-developer/answer/14151465
- Zahlungsrichtlinie (Spenden): https://support.google.com/googleplay/android-developer/answer/9858738
- Einmalkäufe im Play-Bezahlsystem: https://developer.android.com/google/play/billing/one-time-products
- Block Store: https://developer.android.com/identity/block-store
- Block Store löscht bei ausgeschalteter Sicherung (Praxisbericht): https://github.com/duckduckgo/Android/pull/10157
- Technische Qualitätsanforderungen von Play: https://support.google.com/googleplay/android-developer/answer/17492799
- Richtlinie zu Nutzerdaten: https://support.google.com/googleplay/android-developer/answer/10144311
- Kostenlos und kostenpflichtig, Umstellung: https://support.google.com/googleplay/android-developer/answer/6334373
- Foreground-Service und Vollbild-Benachrichtigung: https://support.google.com/googleplay/android-developer/answer/13392821

**Tapo**

- Audioformat der Tapo-Kameras (G.711): https://community.tp-link.com/en/home/forum/topic/272002
- SDP einer Tapo-Kamera mit H.264 und PCMA/8000: https://github.com/AlexxIT/go2rtc/issues/1494
- Betrieb ohne Internet, Empfehlung des Herstellers: https://community.tp-link.com/en/home/forum/topic/820014
- Tapo-App meldet Kamera ohne Internet als offline: https://community.tp-link.com/en/home/forum/topic/845984
- Falsche Uhrzeit ohne Internet, NTP: https://community.tp-link.com/en/home/forum/topic/269202
- RTSP-Abbruch nach etwa 24 Stunden: https://community.tp-link.com/en/home/forum/topic/589384
- Rauschen im RTSP-Audio der C110: https://community.tp-link.com/en/home/forum/topic/708358

**Home Assistant und Umfeld**

- TP-Link-Integration, Hinweis zu Third-Party Compatibility: https://home-assistant.io/components/tplink
- go2rtc: https://github.com/AlexxIT/go2rtc
- FFmpeg-Noise-Integration: https://www.home-assistant.io/integrations/ffmpeg_noise
- Audio-Erkennung in Frigate: https://docs.frigate.video/configuration/audio_detectors
