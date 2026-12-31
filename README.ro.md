# Dan Player

## ⬇️ [Descarcă Dan Player V1.60 (APK)](https://github.com/DanFactory/Dan-Player/releases/download/V1.60/Dan-Player-V1.60.apk)

Pentru Android TV și TV box-uri, Android 11 sau mai nou.

Player video, audio și de imagini pentru **Android TV și TV box-uri**, făcut să fie folosit din telecomandă.
Bazat pe [VLC pentru Android](https://code.videolan.org/videolan/vlc-android) 3.7.1, de la VideoLAN.

*[English](README.md)* · [Ce aduce în plus](DESCRIERE.md) · [Termeni](TERMENI.md)

> Versiunea **V1.60**, pentru Android TV. Dan Player e un proiect independent. Nu e făcut, aprobat sau întreținut de VideoLAN.

## Pe scurt

Nu sunt programator. Sunt un pasionat de TV Box-uri cu Android. Am făcut codul cu Claude și am muncit zi și noapte, timp de un an, ca să-mi împlinesc un vis.

Visul meu era simplu: un singur loc, ușor de folosit, în care să-mi păstrez, să-mi organizez și să-mi văd fișierele personale, chiar pe televizorul meu. Un player care să aibă tot ce îmi trebuie și care să nu se împiedice de limitările de firmware.

- **DNO (Direct Network Opening), cu subtitrarea deja încărcată**: deschizi un film din rețea dintr-o altă aplicație, iar Dan Player îl caută pe serverul tău și îl redă de acolo, cu subtitrarea lui externă încărcată. Din câte știm, niciun alt player nu face asta.
- **Redare pe criterii, după codec și rezoluție**: tu hotărăști ce redă cipul video (HW) și ce redă procesorul (SW). Filmele pe care box-ul nu le suportă bine se pot vedea totuși.
- **PIP nativ, făcut pentru televizor**: filmul continuă în fereastra mică, și peste interfața sistemului Android TV, și trece pe tot ecranul fără să pornească din nou.
- **Setări de imagine**: luminozitate, contrast, saturație, nuanță și claritate, la filmele de cel mult 1080p; cu bifa „Activează până la 4K” și la filmele mai mari, până la rezoluția pe care o alegi (imaginea iese la 1080p, iar pe Shield la 4K). Este o limitare de firmware impusă de producători; pe televizoarele 4K de până la 50 de inci, diferența de downscaling este greu de sesizat, iar pe viitor, când TV box-urile vor deveni la fel de puternice ca Shield, funcția va putea fi, probabil, folosită din plin.
- **Playlisturi mixte cu mii de piese**: muzică și filme la un loc, fără să se blocheze ecranul, redate și în PIP, peste interfața sistemului.
- **Canale TV și radio**: fiecare canal dintr-un fișier playlist are cardul lui.
- **History** cu poze din film, unde un playlist ocupă un singur loc. **Incognito** cu trei moduri.
- **Ieșire audio**: Automat, Stereo sau Passthrough.
- **Culori și fundaluri proprii**, fixe sau animate.

Mai pe larg: [DESCRIERE.md](DESCRIERE.md). Lista completă, explicată simplu: [FUNCTII.md](FUNCTII.md).

## Ce îți trebuie

- Android 11 sau mai nou.
- Procesor ARM pe 32 sau 64 de biți (`armeabi-v7a`, `arm64-v8a`).
- Un dispozitiv Android TV / Google TV cu telecomandă. Interfața de telefon și tabletă nu e gata încă.

Verificat pe: Google TV Streamer, NVIDIA Shield TV Pro 2019, Xiaomi Mi TV Stick, Xiaomi Mi Box S (gen. 2 și 3),
Nokia Streaming Box 8010. Celelalte dispozitive primesc setări generale.

## Instalare

1. Descarcă APK-ul din **Releases**.
2. Deschide-l pe dispozitivul TV și permite instalarea din această sursă când te întreabă Android.
3. Urmează pașii scurți de la prima pornire: cer acces la fișiere și afișare peste alte aplicații (pentru fereastra PIP).

## Limite cunoscute

- Unele lucruri pot să nu meargă pe orice dispozitiv.
- La filmele grele decodate software pot apărea artefacte câteva secunde după schimbarea decodorului sau la intrarea în PIP, în funcție de dispozitiv.
- Conținutul protejat DRM nu e suportat.
- Descărcarea subtitrărilor de pe internet cere o cheie OpenSubtitles la compilare; fără ea nu funcționează.

## Compilare

Depozitul conține sursele aplicației și ale motorului ei: `libvlcjni`, `libvlcjni/vlc`, `medialibrary` și `libvlcpp`.
Ele au modificările Dan Player, deci nu le înlocui cu versiunile oficiale.

Ai nevoie de Linux sau WSL, Android SDK și Android NDK r21e.

Ia codul cu `git clone`. Cu „Download ZIP” nu se compilează, pentru că versiunea e citită din git.

```sh
git clone https://github.com/DanFactory/Dan-Player.git
cd Dan-Player

# 1. librăriile native, câte o arhitectură pe rând (SDK în ~/android-sdk, NDK în ~/android-ndk-r21e)
sh wsl_compile.sh arm
sh wsl_compile.sh arm64

# 2. aplicația
./gradlew :application:app:assembleDebug
```

Serviciul de accesibilitate pentru meniul PIP e un modul opțional, implicit oprit, care nu intră în pachet. Cum se reactivează: [application/pip-accessibility/README.md](application/pip-accessibility/README.md).

Prima compilare nativă descarcă și surse de la terți. O copie a lor e atașată la fiecare versiune publicată.

## Ai găsit o problemă?

Deschide un **Issue** aici, cu modelul dispozitivului, versiunea de Android, versiunea Dan Player (scrisă în Setări) și pașii.
Te rog să nu raportezi la VideoLAN problemele din Dan Player.

## Licență

Dan Player e program liber, sub **GNU General Public License, versiunea 2 sau ulterioară**. Pentru că include librării
Apache 2.0, aplicația completă se distribuie practic sub versiunea 3. Motorul (libVLC) e sub **GNU Lesser General Public
License, versiunea 2.1 sau ulterioară**. Vezi `COPYING` și [TERMENI.md](TERMENI.md).

Codul original © VideoLAN și autorii VLC.
Modificările Dan Player © 2026 Daniel Iorga.

VLC și conul VLC sunt mărci ale VideoLAN.
