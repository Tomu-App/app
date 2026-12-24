# Datenschutzerklärung

Diese Erklärung gilt für die Tomu-App: die Web-App unter app.tomu.foo, die Android-App und den Server api.tomu.foo, über den beide ihre Listen abgleichen. Für die Website tomu.foo gilt eine [eigene Datenschutzerklärung](https://tomu.foo/datenschutz).

Stand: 25. Dezember 2026

## Kurz gesagt

- Du brauchst kein Konto. Wir fragen weder nach E-Mail-Adresse noch nach Telefonnummer.
- Deine Listen sind Ende-zu-Ende verschlüsselt. Wir können ihren Inhalt nicht lesen, ebenso wenig die Namen deiner Labels oder deinen Anzeigenamen.
- Es gibt keine Werbung, keine Analyse, kein Tracking und keine Cookies von uns.
- Wir verkaufen keine Daten.

## Verantwortliche Stelle

**{{businessName}}**\
{{name}}\
{{address}}\
[{{email}}](mailto:{{email}})

## Was auf deinem Gerät gespeichert wird

Damit die App auch ohne Internet funktioniert, speichert sie auf deinem Gerät:

- deine Listen, Einträge, Labels und Ordner,
- die Schlüssel zu deinen Listen und geteilten Labels,
- Änderungen, die noch nicht übertragen sind,
- deinen Anzeigenamen, falls du einen angibst,
- deine Einstellungen (zum Beispiel Sprache, große Ansicht und Papierkorb) und eine zufällige Kennung, mit der die App gleichzeitige Änderungen ordnet,
- in der Web-App außerdem die Programmdateien, damit sie offline startet.

Ordner und Einstellungen verlassen das Gerät nicht durch den Abgleich. Die Speicherung ist unbedingt erforderlich, damit die App so funktioniert, wie du es wünschst (§ 25 Abs. 2 Nr. 2 TDDDG).

## Was unser Server speichert

Listen und geteilte Labels werden über unseren Server abgeglichen, auch wenn du sie noch nicht geteilt hast. Dein Gerät verschlüsselt den Inhalt vorher. Auf dem Server liegen:

- eine zufällige Kennung je Liste oder geteiltem Label,
- die verschlüsselten Änderungen mit zufälliger Kennung, laufender Nummer und Zeitpunkt des Eingangs,
- der Zeitpunkt des Anlegens und der letzten Aktivität, höchstens einmal am Tag aktualisiert.

Der Schlüssel steht nur im Teil des Links nach dem Zeichen „#“. Diesen Teil sendet die App nicht an den Server. Der Server speichert auch nicht, wer eine Liste angelegt hat oder nutzt. Solange dein Gerät verbunden ist, sieht er aber, welche Kennungen es über diese Verbindung abgleicht.

Rechtsgrundlage ist die Bereitstellung der App, die du nutzen möchtest (Art. 6 Abs. 1 lit. b DSGVO). Ohne diese Daten ist kein Abgleich zwischen Geräten möglich.

## IP-Adressen

Bei jeder Verbindung wird technisch bedingt deine IP-Adresse übertragen. Unser Server hält sie nur im Arbeitsspeicher, um Missbrauch zu begrenzen: solange die Verbindung besteht und nach dem Anlegen einer Liste oder eines geteilten Labels höchstens etwa zwei Stunden. IPv6-Adressen kürzt er dafür. Er schreibt IP-Adressen weder in die Datenbank noch in Protokolle.

Rechtsgrundlage ist unser berechtigtes Interesse an einem sicheren und funktionierenden Dienst (Art. 6 Abs. 1 lit. f DSGVO).

## Wenn du eine Liste oder ein Label teilst

Der Link ist die Berechtigung: Wer ihn hat, kann den Inhalt lesen und ändern. Bei einem geteilten Label sehen die anderen auch deinen Anzeigenamen und alle Listen mit diesem Label. Ein geteilter Link lässt sich nicht zurückziehen. Verschickst du ihn über einen anderen Dienst, zum Beispiel einen Messenger, gilt dafür dessen Datenschutzerklärung.

## Android-App

Die Android-App nutzt denselben Server und dieselbe Verschlüsselung wie die Web-App. Ihre Daten liegen im App-Speicher deines Geräts. Von der Sicherung in deinem Google-Konto sind sie ausgeschlossen. Wechselst du das Gerät, kann Android sie direkt vom alten auf das neue übertragen.

Lädst du die App über Google Play, verarbeitet Google dabei Daten in eigener Verantwortung. Es gilt die [Datenschutzerklärung von Google](https://policies.google.com/privacy?hl=de).

## Dienstleister

- **Cloudflare** liefert die Web-App aus und leitet die Verbindungen an unseren Server weiter. Dabei verarbeitet Cloudflare technisch notwendige Daten wie deine IP-Adresse und die aufgerufene Adresse, auch zum Schutz vor Angriffen. Die Schlüssel zu deinen Listen bekommt Cloudflare nicht. Mit Cloudflare besteht ein Vertrag zur Auftragsverarbeitung.
- **{{hostingName}}** ([{{hostingDomain}}](https://{{hostingDomain}}), {{hostingCompany}}) stellt den gemieteten Server in {{hostingLocation}} bereit, auf dem die Datenbank mit den verschlüsselten Daten liegt, und speichert die Sicherungskopien des Servers.

## Übermittlung in Drittländer

Cloudflare, Inc. hat ihren Sitz in den USA. Daten können deshalb auch außerhalb der EU verarbeitet werden. Cloudflare ist unter dem EU-US Data Privacy Framework zertifiziert. Die Übermittlung stützt sich auf den Angemessenheitsbeschluss der EU-Kommission (Art. 45 DSGVO) und ergänzend auf Standardvertragsklauseln (Art. 46 Abs. 2 lit. c DSGVO).

## Sicherheit

Inhalte werden auf deinem Gerät mit AES-256-GCM verschlüsselt und zusätzlich über verschlüsselte Verbindungen (TLS) übertragen. Auf deinem Gerät selbst liegen Listen und Schlüssel ohne zusätzliche Verschlüsselung durch die App. Schütze es deshalb mit einer Bildschirmsperre.

## Speicherdauer und Löschen

- **Auf deinem Gerät** bleiben die Daten, bis du sie löschst. Alles auf einmal entfernst du, indem du die Android-App deinstallierst oder im Browser die Websitedaten von app.tomu.foo löschst. Ohne den Link kommst du danach nicht mehr an deine Listen.
- **Löschst du eine eigene Liste**, verschwindet sie auf allen Geräten, die sie haben, sobald diese wieder online sind. Ist der Papierkorb an, passiert das erst, wenn seine Zeit abläuft.
- **Auf dem Server** bleiben die verschlüsselten Daten auch nach dem Löschen einer Liste oder eines Eintrags zunächst liegen, weil der Server das Löschen nicht erkennen kann. Er löscht eine Liste oder ein geteiltes Label automatisch, wenn es 12 Monate lang keine Aktivität gab. Auch das Öffnen der App mit dieser Liste zählt als Aktivität.
- **Sicherungskopien** des ganzen Servers entstehen täglich. Wir behalten die letzten drei, ältere werden automatisch gelöscht. Was auf dem Server gelöscht ist, verschwindet daher in der Regel nach etwa drei Tagen auch aus den Sicherungskopien.

Sollen wir Daten früher vom Server löschen, schreib uns an [{{email}}](mailto:{{email}}) und nenne den Teil des Links **vor** dem Zeichen „#“. Schick uns nie den Teil danach, denn das ist der Schlüssel.

## Deine Rechte

Du hast das Recht auf Auskunft, Berichtigung, Löschung, Einschränkung der Verarbeitung und Datenübertragbarkeit. Schreib uns dazu an [{{email}}](mailto:{{email}}). Weil es keine Konten gibt, können wir gespeicherte Daten nur mit der Kennung aus dem Link zuordnen (Art. 11 DSGVO).

**Du kannst einer Verarbeitung, die auf unserem berechtigten Interesse beruht, aus Gründen, die sich aus deiner besonderen Situation ergeben, jederzeit widersprechen (Art. 21 DSGVO).**

Du kannst dich außerdem bei einer Datenschutzaufsichtsbehörde beschweren, zum Beispiel bei der Sächsischen Datenschutz- und Transparenzbeauftragten.

## Änderungen

Wenn sich die App oder die Verarbeitung ändert, passen wir diese Erklärung an. Die aktuelle Fassung steht immer auf dieser Seite.
