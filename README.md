# Glyph Wave

![Anteprima](docs/anteprima.gif)

Visualizzatore audio per la **Glyph Matrix del Nothing Phone (4a) Pro** (13×13, 137 LED).
Funziona anche sul Phone (3) (25×25).

- La forma d'onda **viaggia da un lato all'altro** della matrice e si deforma con la musica:
  il volume scorre lungo l'onda, i **bassi** gonfiano l'ondulazione lunga e ne accelerano la corsa,
  i **medi** e gli **acuti** aggiungono increspature più strette, e sui colpi di cassa la linea si ispessisce.
- I comandi **play/pausa, avanti, indietro** compaiono quando li richiami: le particelle che
  formano l'onda volano a comporre l'icona, poi si sciolgono di nuovo nell'onda.

## Come si richiamano i comandi

Il 4a Pro **non ha il Glyph Touch** sul retro, quindi l'app usa l'accelerometro: telefono
appoggiato **a faccia in giù** (Glyph verso l'alto), dai dei colpetti sul retro.

| Gesto | Effetto |
|---|---|
| 2 colpetti | l'onda diventa ▶ o ⏸ (menu aperto) |
| 1 colpetto (con menu aperto) | passa all'icona successiva: ⏯ → ⏭ → ⏮ |
| 2 colpetti (con menu aperto) | esegue il comando mostrato (l'icona lampeggia) |
| nessun colpetto per 3,5 s | l'icona si scioglie di nuovo nell'onda |

Le stesse icone compaiono anche quando usi i tasti ⏮ ⏯ ⏭ nella notifica o nell'app e
(opzionale) quando cambi brano o metti in pausa da cuffie/player.
Se i colpetti scattano da soli (per esempio con l'altoparlante a volume alto), abbassa
"Sensibilità ai colpetti".

## Compilare l'APK

**Android Studio**: apri la cartella `GlyphWave`, attendi la sincronizzazione di Gradle,
poi *Build → Build App Bundle(s)/APK(s) → Build APK(s)*. Oppure da terminale:

```
./gradlew assembleRelease
```

L'APK è in `app/build/outputs/apk/release/` (firmato con la chiave di debug, quindi si
installa direttamente).

**Senza Android Studio**: carica la cartella in un repository GitHub. Il workflow
`.github/workflows/build.yml` compila l'APK da solo; lo trovi in *Actions → Build APK → Artifacts*.

## Primo avvio sul telefono

1. Installa l'APK e apri **Glyph Wave**.
2. Tocca **Avvia** e concedi i permessi (audio e notifiche).
3. Tocca **Concedi accesso alle notifiche** e abilita Glyph Wave: serve per leggere il
   player attivo (Spotify, YouTube Music…). Senza, i comandi vanno lo stesso, ma in modo più grezzo.
4. Fai partire la musica e capovolgi il telefono.

### Se la matrice resta spenta
L'SDK Nothing usa la chiave di sviluppo `test` (va bene per uso personale). Se la
registrazione fallisce, attiva la modalità debug del Glyph via ADB (si disattiva da
sola dopo 48 ore):

```
adb shell settings put global nt_glyph_interface_debug_enable 1
```

Serve anche un sistema aggiornato (versione 20250801 o successiva) per il controllo
della matrice da app.

### Se l'onda resta piatta
Il *Visualizer di sistema* su alcuni firmware restituisce silenzio (lo stato nell'app lo
segnala). Attiva **Cattura riproduzione** e riavvia: Android chiederà il consenso di
registrazione schermo/audio a ogni avvio. Alcune app vietano la cattura del loro audio.

## Struttura

| File | Ruolo |
|---|---|
| `GlyphRenderer.kt` | onda a particelle, icone 13×13, transizioni (puro Kotlin) |
| `Audio.kt` | sorgenti audio (Visualizer / cattura) e analisi FFT con guadagno automatico |
| `Media.kt` | collegamento al player attivo e comandi |
| `KnockDetector.kt` | riconoscimento dei colpetti e del telefono a faccia in giù |
| `GlyphOutput.kt` | invio dei frame alla Glyph Matrix (Glyph Matrix Developer Kit 2.0) |
| `GlyphWaveService.kt` | servizio in primo piano: ciclo a 30 fps, menu comandi, notifica |
| `MainActivity.kt` | schermata con anteprima live e impostazioni |
