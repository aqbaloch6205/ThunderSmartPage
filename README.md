# Thunder Smart Page (-1 page as a system app)

The -1 page of the Thunder launcher, as its own app (`com.thunder.smartpage`) instead of views inside the launcher.

- The page is **one full-screen opaque window** of this app (blurred wallpaper + tint, then the cards). Nothing of home page 0/1
  shows through. It is hidden off-screen until the launcher starts a swipe; the launcher only forwards the touches over a tiny
  Binder protocol (`Proto` in `Util.kt`), the page moves by translating its root view. Launcher draw/UI-thread load: none.
- Content (ported from the engine's `SmartContent`): greeting, 10 quick tiles, Today, Recent from home, Water, Battery, Storage,
  Memory, search pill (apps + web). Water data is kept in this app's own prefs (starts again from 0 once).
- Safety: refused for non-system callers, window removed if the launcher dies / unbinds / screen turns off / no `END` arrives.

## Build
GitHub -> Actions -> "Build SmartPage APK" -> artifact `ThunderSmartPage-apk`
(`ThunderSmartPage-debugsigned.apk`; also `ThunderSmartPage.apk` signed with the platform key if you add the secrets
`PLATFORM_PK8_B64`, `PLATFORM_X509_B64`).

## Quick test (no flashing)
```
adb install -r ThunderSmartPage-debugsigned.apk
adb shell appops set com.thunder.smartpage SYSTEM_ALERT_WINDOW allow
```
Then use the engine with the new `SmartPage.kt` (see the engine patch) and swipe right on home page 1.
(The launcher binds the service: it only accepts system callers, the launcher is one.)

## ROM install
```
/system_ext/priv-app/ThunderSmartPage/ThunderSmartPage.apk                      (sign with the platform key)
/system_ext/etc/permissions/privapp-permissions-thunder-smartpage.xml           (system/ folder here)
```
Same permissions file path/style as your other priv-apps. BIND_APPWIDGET (listed there) lets the page host Android widgets without a per-widget prompt; without it the system asks once for each widget. With the platform key SYSTEM_ALERT_WINDOW is granted automatically.

## Logs
`adb logcat -s ThunderSmartPage ThunderGlass`

## JF-17 widget (v4)
Three scenes, switched with the dots (bottom right of the card); the speaker icon (top right) turns sound on/off.
- **I – Intercept:** 3 Rafales; tap = afterburner + fire at the next one (J-10C PL-15 / JF-17 PL-5 alternate). After the third a new flight flies in.
- **II – S-400 strike (cinematic):** dusk site, radar sweep, JF-17 standoff run, lock, missile, slow-mo impact, chain explosions
  with cooking-off rockets, BDA pass, letterbox/grain/colour grade. Tap after it ends = replay.
- **III – Flypast:** sunset, 5-ship formation with green/white smoke trails. Tap = break and re-form.
Sound is synthesized (no files): launch, lock tone, boom, doppler flyby, afterburner, radar ping, crackles, cinematic hit, riser, rumble, chime.
