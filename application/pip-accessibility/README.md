# pip-accessibility: modul OPȚIONAL, implicit OPRIT

*English below.*

Serviciul de accesibilitate „Dan player PIP”: dublu BACK deschide meniul ferestrei PIP și în afara programului.
**Oprit, nu intră deloc în pachet:** nici serviciul, nici declarația lui, nici textele.

## De ce e oprit
Google Play Protect blochează instalarea din fișier (din afara magazinului) a unui APK care declară un serviciu de
accesibilitate. Pe TV fereastra are doar „OK”, deci utilizatorul nu poate instala. Dovedit pe 28.12.2026: același APK,
cu declarația = blocat, fără ea = instalat.
Fără modul, meniul PIP din afara programului se deschide cu tastele din **Mod fundal/PIP → Control PIP extern**.

## Cum se reactivează
O singură compilare:

    ./gradlew :application:app:assembleDebug -PdanPipAccessibility=true

Permanent: în `gradle.properties` (rădăcina proiectului) pune `danPipAccessibility=true`.
Nu trebuie schimbat nimic în cod. După instalare, utilizatorul pornește singur „Dan player PIP” din
Setări Android → Accesibilitate.

**Verifică** pachetul înainte de publicare (`aapt2` e în SDK, `build-tools`):

    aapt2 dump xmltree --file AndroidManifest.xml <apk> | grep BIND_ACCESSIBILITY_SERVICE

Niciun rezultat = modulul nu e în pachet.
**Nu publica pe GitHub un APK cu modulul pornit.** Pentru Google Play, serviciul trebuie declarat și justificat la Google.

## Ce conține
- `DanPipAccessibilityService`: dublu BACK în afara programului; pe televizoare, închide playerul când treci pe canale TV / HDMI.
- `DanPipAccessibilityModule`: rândul „accesibilitate” din meniul PIP și mesajul „activează Dan player PIP în accesibilitate”.
- manifestul, configurarea serviciului și textele în toate limbile.

## Cum e legat
- `settings.gradle` include modulul; `application/app/build.gradle` îl pune în pachet doar cu `danPipAccessibility=true`.
- Programul îl caută după numele clasei: `DanPipAccessibility.module` (`vlc-android`, `gui/video`). Lipsa lui = `null` =
  fără accesibilitate. Nu redenumi și nu muta clasele `DanPipAccessibilityModule` și `DanPipAccessibilityService`.
- Rândul din meniu intră în `ViewStub`-ul `popup_menu_extra` din `video_popup.xml`.

---

# pip-accessibility: OPTIONAL module, OFF by default

The "Dan player PIP" accessibility service (double BACK opens the PIP menu outside the app). When off, nothing from this
folder is packaged. It is off because Google Play Protect blocks sideloaded APKs that declare an accessibility service.

Turn it on for one build with `-PdanPipAccessibility=true`, or permanently with `danPipAccessibility=true` in
`gradle.properties`. No code change is needed. Do not publish a sideload APK with it on. Do not rename or move
`DanPipAccessibilityModule` / `DanPipAccessibilityService`: the app finds the module by class name.
