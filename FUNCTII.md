# Dan Player V1.60: ce am adăugat și ce am reparat

Bazat pe VLC pentru Android 3.7.1.

## A. Playlisturi

**1. Playlisturi reparate și refăcute**
- Crearea și gestionarea listelor nu mai dau erori.
- O listă poate avea și muzică, și filme, amestecate.
- Listele cu mii de fișiere se deschid fără să blocheze ecranul, chiar și pe un TV Box slab.

**2. Liste TV și radio**
- Deschizi un fișier playlist (de exemplu `.m3u`), iar fiecare canal apare separat, cu cardul lui.
- Poți salva o listă înapoi ca fișier `.m3u`.

**3. Duratele se văd de la început**
- Sunt puse la deschiderea listei. Nu se mai calculează mereu în timpul redării, deci procesorul stă mai liber.

**4. Te duce la piesa care se redă**
- Lista se deschide direct la ea. Dacă te-ai plimbat prin listă, un buton te aduce înapoi.

**5. Căutare în listă**
- Cauți un film sau o piesă doar în lista deschisă.

**6. Playlist dintr-un folder**
- Alegi cât de adânc caută în subfoldere: puțin, mai mult sau peste tot.

## B. History (istoricul)

**7. Un playlist ocupă un singur loc**
- O listă lungă nu mai scoate din istoric filmele văzute înainte.
- Istoricul ține 50 de poziții. Poți alege alt număr, până la 100.

**8. Carduri cu poze din film**
- Recunoști filmul după imagine, nu doar după nume.

**9. Incognito**
- Playerul nu mai notează ce ai văzut.
- Trei moduri: **Stop** (istoric normal), **Incognito** (nu notează nimic), **DNO** (nu notează doar filmele deschise din altă aplicație).
- Îl pornești și direct din player, dintr-un buton.

## C. PIP (filmul în fereastra mică)

**10. Fereastră PIP proprie**
- Filmul continuă într-o fereastră mică în timp ce te plimbi prin program sau prin alte aplicații.
- Treci pe tot ecranul și înapoi fără ca filmul să pornească din nou (opțiunea „Suprafață”).

**11. O controlezi și din afara playerului**
- **VOLUME x2 adaptiv**: apeși rapid de 2 ori pe volum, plus sau minus, peste orice aplicație, și se deschide meniul ferestrei. Ieși din el cu BACK.
- **VOLUME+VOLUME-**: apeși rapid o dată plus și o dată minus, în orice ordine, și se deschide meniul. Volumul rămâne cum era.
- **VOLUME x1**: apeși o singură dată pe volum, cu o mică pauză înainte și după. Apăsările rapide sau una după alta doar reglează volumul.
- La VOLUME x2 poți regla volumul liniștit: dacă apeși repede de mai mult de 2 ori sau ții tasta apăsată, meniul nu apare.
- Dacă telecomanda trimite volumul direct la televizor (CEC sau infraroșu), box-ul nu vede volumul schimbându-se. Atunci alegi HOME.
- Alegi tasta în Setări avansate → Mod fundal/PIP → Control PIP extern: Card sistem, VOLUME x2, VOLUME+VOLUME-, VOLUME x1, MUTE sau HOME. De la instalare e pornită VOLUME+VOLUME- pe televizoare și HOME pe box-uri; pe Android TV clasic, Card sistem: filmul se deschide din cardul de redare al sistemului. Tot acolo oprești de tot PIP-ul în afara playerului sau alegi „Ieșire extern în fundal”: la ieșirea din program rămâne doar sunetul, iar MUTE sau tasta de volum aleasă aduce fereastra înapoi. Cu „Bara fundal” bifată (așa e de la instalare pe Google TV; pe Android TV clasic o bifezi tu), sus rămâne o bară, iar tasta aleasă deschide sub ea butoanele redării din fundal; butonul de ecran întreg aduce fereastra. Când te întorci în program, fereastra revine singură. Pe Home, butonul „PIP extern”, dinaintea lui „PIP”, alege direct Fundal (doar sunetul) sau Complet (fereastra întreagă), iar Control deschide pagina de setări. La prima deschidere după instalare, o fereastră te întreabă ce variantă vrei.

**12. Meniu în fereastra mică**
- Stop, Pauză / Redare, Înainte, Înapoi. Schimbi filmul sau piesa din listă fără să ieși din PIP.

**13. Merge și la filme, și la muzică**
- La muzică se vede coperta.

**14. Își schimbă locul după pagină**
- Se așază unde încurcă cel mai puțin, inclusiv când umbli prin playlisturi.

**15. Culori corecte la filmele HDR**
- Pe multe box-uri, un film HDR arată spălăcit în fereastra mică. Dan Player are două metode care repară asta. O alegi pe cea care arată mai bine la tine.

**16. PIP-ul sistemului Android**
- Merge și el, dacă îl preferi în locul ferestrei proprii.

## D. Redare și imagine

**17. HDR transformat în SDR, pe loc**
- Un film HDR arată bine și pe un televizor fără HDR.
- Imaginea transformată iese la 1080p, chiar dacă filmul e 4K. Pe setarea HDR, filmul rămâne la rezoluția lui.

**18. AV1 citit de cipul video**
- Filmele AV1, inclusiv HDR, folosesc cipul video, dacă box-ul îl are. Procesorul rămâne liber.

**19. Alege singur HW sau SW**
- HW = cipul video. SW = procesorul.
- Alegerea se face după felul filmului și mărimea lui. De exemplu, un H.264 sub 720p merge pe SW.
- Ajută la filmele vechi, pe care cipul le redă prost sau deloc. Limitele le poți schimba.

**20. Buton HW / SW**
- Îți arată ce lucrează cu adevărat: cipul video sau procesorul.
- Dacă filmul merge prost, schimbi metoda dintr-o apăsare. Alegerea e ținută minte pentru filmul acela.

**21. Filme care nu porneau sau se deschideau greu**
- Reparate mai multe tipuri, printre care OGM și MP4, mai ales la redarea din rețea.

**22. Fără dungi la filmele TV vechi**
- Deîntrețeserea este pornită implicit la filmele MPEG-1 și MPEG-2 citite pe SW.

**23. Claritate**
- Face contururile mai vizibile. Se pune separat pentru fiecare fel de film, pe HW și pe SW.
- Ajută mai ales la filmele vechi, de rezoluție mică. Pe SW cere un procesor mai puternic.
- Alegi până la ce rezoluție se aplică: cel mult 1080p, sau până la 4K cu bifa „Activează până la 4K”.

**24. Reglaje de imagine în timpul filmului**
- Luminozitate, contrast, saturație și nuanță. Vezi rezultatul imediat.
- Merg la filmele de cel mult 1080p, pe HW și pe SW. Filmele mai mari rămân neatinse, dacă nu pornești bifa de mai jos.
- Bifa **„Activează până la 4K (cu downscaling la 1080p pe majoritatea boxurilor, 4K pe Shield)”**, separată pe HW și pe SW: reglajele și claritatea merg și la filmele mai mari de 1080p. Glisorul „Rezoluția maximă” de sub bifă spune până unde: de la 1080p la 2160p; pornește de la 1080p, deci îl muți mai sus pentru filmele mai mari. Imaginea iese la 1080p, iar pe Shield la 4K. Implicit e oprită. Pe SW cere un procesor puternic.
- Este o limitare de firmware impusă de producători; pe televizoarele 4K de până la 50 de inci, diferența de downscaling este greu de sesizat, iar pe viitor, când TV box-urile vor deveni la fel de puternice ca Shield, funcția va putea fi, probabil, folosită din plin.
- Filmele HDR nu sunt atinse cât timp sunt redate ca HDR.

**25. Ieșire audio**
- Alegi cum pleacă sunetul: **Automat**, **Stereo** (pentru televizor sau căști) sau **Passthrough** (sunetul ajunge neschimbat la boxele de cinema).

## E. Poze, miniaturi, fundal

**26. Culori corecte la poze**
- Unele poze apăreau cu culorile inversate, ca un negativ foto. Acum apar normal.

**27. Poze AVIF**
- Se deschid direct în program.

**28. Miniaturi mai bune**
- Au și filmele HDR, iar cadrele negre sunt evitate. Dacă nu-ți place poza, alegi alt cadru.

**29. Fundal animat**
- WebP, GIF și animații vectoriale (Lottie), sau o poză simplă, inclusiv SVG.

## F. Fișiere și rețea

**30. DNO (Direct Network Opening)**
- Când deschizi un film din rețea dintr-un alt file manager, acesta trimite de multe ori o adresă ocolită, nu locul adevărat al filmului.
- DNO caută locul adevărat pe server și deschide filmul direct de acolo, cu subtitrarea lui.
- Dacă nu îl găsește, filmul se deschide obișnuit.

**31. Filmele DNO nu îți umplu istoricul**
- Implicit nu intră în History. Dacă vrei unul acolo, apeși „Adaugă în istoric”.

**32. Extensia fișierelor**
- Vezi imediat dacă e `.mkv`, `.mp4`, `.srt` și așa mai departe.

**33. Foldere DVD**
- Un DVD copiat într-un folder se deschide ca un singur film, direct, fără meniurile DVD.

## G. Aspect și navigare

**34. Teme și culori proprii**
- Alegi culoarea pentru butoane, selecție și rama PIP. Culorile făcute de tine rămân salvate în listă.

**35. Acasă dintr-o apăsare lungă**
- Ții apăsat BACK și ajungi pe pagina principală din orice ecran.
- Din meniul unui film poți sări direct în folderul lui.

## H. Dispozitive

**36. Setări potrivite pentru box-ul tău**
- La prima instalare, playerul recunoaște modelul și pune singur setările bune pentru el. Celelalte box-uri primesc setări generale.
- Lista e în program, la „Dispozitive suportate”.

**37. Merge și pe televizoare cu Android TV**
- Când televizorul intră în standby sau treci pe altă intrare HDMI, fereastra PIP se închide singură.

**38. OpenGL ES 3**
- Folosit automat dacă box-ul îl suportă cu adevărat. Dacă nu, rămâne pe OpenGL ES 2.
