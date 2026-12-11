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

## JF-17 widget (v7)
Three scenes, switched with the dots (bottom right of the card); the speaker icon (top right) turns sound on/off (default ON).
- **I – Intercept (auto mission):** 3 Rafales. Each engagement: the target Rafale fires first (RWR warning, red pulse), the JF-17 breaks
  and pops flares, the missile is decoyed and bursts behind it, then the JF-17 / J-10C hit the same Rafale. Every tap starts one engagement and re-rolls it
  (random target, dive/climb, roll direction and 360/720, camera style, missile arc, target jink, wreck tumble). After the third kill a new flight flies in.
- **II – S-400 strike (cinematic):** dusk site, radar sweep, the JF-17 runs the SAM gauntlet (3 interceptors, 3 flare salvos, all
  decoyed), then lock, missile, slow-mo impact, chain explosions with cooking-off rockets, BDA pass, letterbox/grain/colour grade.
  Tap after it ends = replay.
- **III – Flypast:** sunset, 5-ship formation with green/white smoke trails. Tap = break and re-form.
Cinematic camera: slow drift, push-in on the shot, follow + dutch tilt; the JF-17 does a full 360 barrel roll on every flare break.
Sound is synthesized (no files): looping engine bed, launch, lock tone, RWR chirps, flare dispenser, radio click/squelch, boom, air-burst,
doppler flyby, afterburner, radar ping, crackles, cinematic hit, riser, rumble, chime. The engine loop stops when the widget is not visible.

## Liquid glass clock (widget)
Stock widget picker -> "Liquid glass clock" (4x2, resizable). Time + date are slabs of liquid glass over the home wallpaper: same
recipe as the engine's lockscreen clock (ClockGlassShader: edge refraction with RGB dispersion, softened edge samples, two-sided
specular rim, white glyph tint) plus a soft contact shadow. It is worked out once a minute in `LiquidGlassClockWidget.kt`
(CPU, glyph pixels only) and flips exactly on the minute (`USE_EXACT_ALARM`); nothing is drawn while the screen is off.
The engine (`ThunderHomeCards.reportGlassClocks`) tells the widget where it sits and how far the wallpaper is scrolled, so the
glass bends the part of the wallpaper that is really behind it. Live wallpaper / no wallpaper access: a gradient in the wallpaper's colours.
Styles: long-press the widget -> widget settings ("Glass style"): Classic glass (engine lockscreen look) or Dome glass (rounded
rods, lens refraction, caustic shadow). The date is glass too. The engine plays a focus-in + liquid settle when the phone is
unlocked, when home comes back and when the clock's page swings into view; the Smart page card does the same when the page opens.

## Now playing (widget)
Thunder picker or stock picker -> "Now playing" (4x2). A glass slab tinted by the album art (art blurred to its colours, lit from
inside, top sheen, bright rim), the cover, app / title / artist, a live progress line (every 4 s while playing and the screen is on)
and glass play / next / previous. Tap opens the playing app (nothing playing: your music app). Media access needs
MEDIA_CONTENT_CONTROL (privapp xml); a plain install can use Notification access for "Thunder now playing" instead.

Now playing v2: ColorOS layout (scrolling title, artist · app, elapsed / line / length, transport). Seconds tick by themselves
(Chronometer). On the home screen the engine puts its live glass behind it: surface "music_widget" with its own defaults
(blur 12, refraction / reflection / rim / shadow 200, tint 5, saturation 130), each overridable, e.g.
  settings put system thunder_glass_music_widget_blur_radius 12
  settings put system thunder_glass_music_widget_tint 5
  settings put system thunder_glass_music_widget 0   # engine glass off: the widget's own frosted slab instead

Now playing v3: a "THUNDER OS" brand line (bolt + name) on top, the cover (rounded, glass rim) beside the title / artist, and a
glowing line: the played part takes the cover's most vivid colour and turns white toward the head, where a soft "wing" of light
trails back along the line. Short widgets (under ~150 dp high) use a compact layout that still shows the cover, brand, play / next /
previous and the line. The stock picker shows a sample preview (previewLayout); the Thunder picker preview carries the brand too.

Now playing v5: the line's glow is a ColorOS-style flare: the played part fades in from nothing to white at the head, a soft wedge of the cover's colour fans back from the head, and a bloom sits on the head. Seek bitmap is 24 dp high to hold it.

Now playing v6: the line is drawn live with an AGSL shader (SeekGlowView) and moved every frame from the player's clock, so it glides
instead of stepping. Light physics: faint capsule track, played part white-hot at the head, a cone-shaped flare streaming back from
the head in the cover's colour (point far behind, widest at the head, slight shimmer), bloom on the head. On the home screen the widget
leaves its line view empty and writes the clock into its description ("tnp|position|at|speed|duration|playing|accent"); the engine
(NowPlayingSeekGlow) puts the shader view over it in the widget host's overlay. The Smart page card draws the same view itself.
The engine-glass widget also gets a cover-coloured tint (Slab.tint) behind the glass.

Now playing v7: the backdrop behind the glass is the cover itself, blurred and filling the card (Slab.tint). The line: crisp cone flare (no blur, no head dot), played bar with a square cut at the head.

Now playing v8: two backdrops, switched by tapping the THUNDER OS line (stored in prefs 'now_playing'/style): 0 = blurred cover (less blur than v7), 1 = glass washed with the cover's colour. Seek flare is now a soft sleeve of light on the played bar, thickest at the square head, ~55 dp long.

Now playing v9: default backdrop is the tinted glass (tap THUNDER OS for the blurred cover). The line's light is five soft gaussian lobes + a wide bloom (no edges, curved flare, grain against banding), the played line is thin. Line view is 32 dp high.
