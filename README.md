# Glass Home for Fire TV

A tvOS-style home screen for an Amazon Fire TV Stick 4K Plus (Fire OS 8, Android 11), with
no ads and no sponsored rows.

![Movies](docs/screenshots/movies-1-hero.png)

## What it has

- **Home**: a constant background (four included), or a featured title when a streaming app
  is focused, behind a glass dock of 5:3 app tiles six to a row, and the widgets on the right.
- **Clock**: the date and the time in tall glass numerals under the tab bar, as on the iOS 26
  Lock Screen. Night Dunes' dune stands in front of it (its depth mask is
  `assets/depth/1-night-dunes.png`); over the other backgrounds it stands in front. It steps
  aside for a featured title. The numerals follow the "9:41" of Apple's iPadOS 26 Lock Screen kit: their
  proportions, the frost (the scene blurred and lifted) and the light along their edges.
  The order: TiviMate, Netflix, Prime Video, HBO Max, Apple TV, Disney+; then FirePlayer,
  YouTube, Spotify, Game Pass, Settings, the Appstore; then Live TV, Downloader, Tailscale.
  Tiles are layered icons: on focus the layers sway a little and settle, a soft light moves
  across them and the edge catches a glare.
- **Movies, TV Shows and Sports** scroll from their banner into shelves, where the banner's
  picture gives way to the Home background, darkened.
- **Tabs** at the top: Home, Movies, TV Shows and Sports. The remote's ☰ (Menu) button jumps to
  them from anywhere; pressing Up repeatedly ends there too.
- **Movies and TV Shows** (TMDB): a hero carousel with title logos, Top 10, new arrivals, "Popular on …" for each streaming app installed, In Theaters and Coming Soon,
  Top Rated. Select opens a details page with where it streams; its "Open …" buttons go
  straight to the title's own page in that app (or to the app, where it has no link for it).
- **Continue Watching** atop Movies (films) and TV Shows (one episode per show): what was played
  in FirePlayer lately and not finished, from FirePlayer's content provider, with TMDB artwork,
  how far it got and what is left ("1h 12m left", as FirePlayer writes it). Movies and TV Shows
  show FirePlayer's own Movies and TV Shows pages' rows (an older FirePlayer: the films and shows
  of its list). Select resumes it in FirePlayer where it was left; holding
  Select offers Resume and Remove. No FirePlayer (or an older one): no row.
- **Sports** (ESPN): Live Now, My Teams, and a row per league: NBA; the Premier League, La Liga,
  the Champions League, Ligue 1, the Bundesliga and MLS; the NFL, college football and basketball,
  men's tennis (ATP singles), NHL and MLB. Live scores, start times and the channel or app.
  Your teams (Sports.DEFAULT_TEAMS, or "favorite_teams" in apps.json): Real Madrid, Manchester
  United, Chelsea, Liverpool, PSG, Bayern, the Cavaliers, Lakers, Knicks and 76ers, Ohio State
  football and basketball, Columbus Crew, FC Cincinnati, the Bengals, Browns and Ravens, and any
  men's tennis match on now.
- **Widgets**: a Smart Stack (one card with weather, your next game and the date) or Glances
  (four small squares: the date, weather, next game, sunrise and sunset), chosen in Home Screen
  settings. The stack turns only
  when asked, with Play/Pause while it has focus, and stays where it was left.
- **Location** under Home Screen settings → Widgets controls weather, sunrise, sunset and Islamic prayer times.
  The starting location is Centerville, Ohio. Automatic checks the approximate city using your public IP through
  [IPWho](https://ipwho.is/) when selected and when you choose Restart Glass Home. A VPN can affect this.
  Manual searches [Open-Meteo](https://open-meteo.com/en/docs/geocoding-api) by city or US ZIP code.
  Try `Centerville, OH` and choose Montgomery for the original city. Saved location locks in the current place.
  All three choices store the city, coordinates and time zone locally. Ordinary launches make no location lookup.
  Failed lookups keep your previous choice. Prayer times work offline and use the selected calculation and Asr settings.
- **Home Screen settings** (from the avatar): background, widgets, Sources look, Sleep, Home
  button, Hold Menu for FirePlayer, the TMDB API key, Clear Cache (Glass Home's own cache) and
  updates. The highlight and the list glide (the focused row stays in the middle), and Up or Down
  past either end goes round to the other, as in FirePlayer; held, they stop at the ends.
- **Control Center** from the status capsule: Sleep, Sleep Timer, Wi-Fi, Bluetooth, and
  shortcuts to screen mirroring, accessibility, display settings and Home Screen settings,
  laid out on the grid of a Figma Community kit of the iOS 26 Control Center.
- **Liquid Glass** after that kit's "Regular" material: the scene behind, lightly frosted and
  bent at the rim, lifted by the kit's plus-lighter tint, with light caught on the top-left and
  bottom-right edges. The focused control turns to the kit's near-white On state. Only the
  kit's measurements and colour recipe are used; its fonts, symbols and images are not.

More screens: [pages](docs/screenshots/sheet-pages.png),
[widgets](docs/screenshots/sheet-widgets.png),
[Control Center and settings](docs/screenshots/sheet-control.png).

## Status

Tested off the device with Robolectric, which renders every screen at 1920x1080 and drives it
with remote key events (navigation, held keys, Back, the Menu button), and installed on a Fire TV
Stick 4K Plus (Fire OS 8.1.8.5): live weather, the Home button redirect, opening the Appstore
and Settings, and both one-time permissions work there. The TV's GPU (PowerVR GE9215) is the
limit on smoothness, so full-screen backgrounds are drawn in one pass, with their scrims and
dimming folded in, and nothing animates behind content that is not on show. Its Home button
service keeps it running as a foreground app, so Android never asks it to free memory: it lets
go of the browse pages' pictures itself while another app is in front. Still to check on the
TV: Sleep itself.

## Build and test

Needs JDK 17 and the Android SDK (platform 35) in `ANDROID_HOME`.

```sh
cd launcher
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # renders into launcher/screenshots/
```

The tests replay TMDB and ESPN responses recorded on 20 October 2026
(`app/src/test/fixtures`), so they run offline and show the same games and titles every time.
To record anything missing: `./gradlew testDebugUnitTest -PnetRecord=true -PtmdbTokenFile=<file>`.

## Install on the TV

With ADB debugging on and the TV reachable at `<tv-address>`, once:

```sh
adb connect <tv-address>:5555
adb install -r -d GlassHome.apk    # from the latest release, or app-debug.apk
# (-d: a build made here is numbered 1, lower than any release; allowed because the builds are debuggable)

# Updates: lets Glass Home hand its updates to Fire OS's installer (see Updates below). The same as
# Settings > My Fire TV > Developer options > Install unknown apps > Glass Home.
adb shell cmd appops set app.glasshome.launcher REQUEST_INSTALL_PACKAGES allow

# Control Center Sleep and Sleep Timer: allows turning the screen off, nothing else. Optional: without
# it the Home service (below) asks Fire OS to lock the screen instead, which also turns the TV off.
# Home Screen settings > Allow Sleep turns Sleep off and gives this back, so the launcher can always be uninstalled.
adb shell dpm set-active-admin app.glasshome.launcher/.SleepAdmin

# Home button: Fire OS always sends Home to Amazon's home screen, whatever the default home app is.
# This accessibility service notices that screen appearing and brings Glass Home forward
# (long-press Home still opens Fire TV's quick menu). Home Screen settings > Home Button turns it off.
# It is told which app comes to the front and when a remote key is pressed; it takes no keys,
# reads nothing on screen and sends nothing anywhere.
adb shell settings put secure enabled_accessibility_services app.glasshome.launcher/app.glasshome.launcher.HomeButtonService
adb shell settings put secure accessibility_enabled 1

# Home button, the cases Fire OS says nothing about (Home pressed twice quickly, the TV starting):
# lets that service ask which screen is in front, at those moments only.
adb shell cmd appops set app.glasshome.launcher GET_USAGE_STATS allow

# Optional: Fire OS has been seen to turn that service off when the TV restarts. With this, Glass
# Home turns it back on (at start-up, and when it opens), while Home Screen settings > Home Button
# is on. It writes only the accessibility service list. To take it back:
#   adb shell pm revoke app.glasshome.launcher android.permission.WRITE_SECURE_SETTINGS
adb shell pm grant app.glasshome.launcher android.permission.WRITE_SECURE_SETTINGS
```

## Updates

Every push to `main` publishes a GitHub release, `v1.0.<build>` with `GlassHome.apk`
(`.github/workflows/release.yml`), signed with the key the TVs' Glass Home carries, so each release
installs over it, settings and permissions kept. The key is not in the repository: the workflow takes
it from the repository secret `GLASSHOME_KEYSTORE` (the keystore, base64-encoded), and builds made
without it are signed with the machine's debug key. Glass Home looks for a newer release when it starts, and when Home comes back at
most every 6 hours, and offers it once; Home Screen settings > Updates looks again. Update downloads
it and opens Fire OS's installer, which asks before installing.

**TMDB API key** (for Movies, TV Shows and featured titles): on the TV, Home Screen settings >
TMDB API Key. Type or paste the API key (v3) or the API Read Access Token (v4) from
themoviedb.org > Settings > API; the Fire TV app on a phone is the easiest way to type it. Glass
Home checks it with TMDB before keeping it (a key TMDB turns down isn't kept; if TMDB can't be
reached, it's kept anyway), in a file of its own in the app's private files, which wins over
apps.json's key. The window never shows a saved key again: a new one replaces it. A saved key isn't
removed, only replaced.

**Shared with FirePlayer**: Glass Home and FirePlayer use one TMDB key. Typed in either (here, or
FirePlayer > Settings > Online subtitles and TMDB API), it's sent to the other at once, and each
checks again as it opens (Glass Home whenever Home comes back), so it's entered once whichever app was installed
first. Each keeps its own copy, with the time it was saved: the newer one wins, two from before
this existed go to FirePlayer's, and an empty one never wins. Both say so: Settings' TMDB row here
reads "Set, shared with FirePlayer", and FirePlayer's Accounts & services says it's shared with Glass Home. The
apps talk through each other's provider (FirePlayer's `app.fireplayer.continue`, Glass Home's
`app.glasshome.launcher.keys`), and each answers, and sends its key to, only the other app as
signed by its developer (its signing certificate is checked). Updates keep it, as they keep every
setting.

Or over ADB: copy `launcher/app/src/main/assets/apps.json`, put the key in `tmdb_api_key`, and
write it into the launcher's private files (Fire OS lets ADB into no other folder of the app; this
works because its builds are debuggable). A key typed in Settings wins over this one:

```sh
adb shell "run-as app.glasshome.launcher sh -c 'mkdir -p files && cat > files/apps.json && chmod 600 files/apps.json'" < apps.json
```

It stays on the TV; never commit it. The same file sets the app order, hidden apps and
`favorite_teams` (e.g. `"nfl:CIN"`).

## Remote

| Key | Does |
| --- | --- |
| Arrows | Move focus. Held, they step at a steady rate. In Home Screen settings a press past either end goes round to the other (held, they stop there). |
| Select | Opens the focused app, title, game or widget (once per press). |
| ☰ Menu | To the tab bar, closing anything open; again to go back down (on release). Held, from any app: opens FirePlayer (FirePlayer 2.0 when installed) (Home Screen settings > Remote). |
| Back | Closes what is open, then steps back toward Home. |
| Play/Pause | On the Smart Stack, turns to the next widget (Rewind goes back). |
| Home | Glass Home's Home page, closing anything open, however often it is pressed. Fire OS sends Home to Amazon's home first, so from another app the screen goes dark for a moment on the way (0.04-0.5 s measured on the Fire TV Stick 4K Plus) and Home then fades in; Amazon's home is never seen. Held: Fire TV's quick menu. |

## Debloat

`firetv/disabled-packages.txt` lists the 38 packages that were turned off with
`pm disable-user --user 0` (telemetry, ads, recommendations, ambient, shopping, tutorials,
smart-home and Alexa calling services, and unused extras such as miniTV, the games hub, Silk
and Amazon Kids). Nothing was uninstalled, and Fire OS updates, voice, casting and mirroring
were kept. Amazon's own home screen stays installed and enabled (Fire OS sends the Home button
to it, and its Settings menu lives there), but it and its app-tracking client
(`firetv/background-restricted.txt`) may not run in the background:
`cmd appops set <package> RUN_ANY_IN_BACKGROUND ignore`, so its telemetry uploads and row
refreshes wait. `firetv/restore.sh` undoes all of it.

Fire OS's Dynamic Warming keeps the apps Amazon picks as "favorites" (Prime Video and YouTube
here) started in the background so they open faster. It is switched by a system property that
ADB may not change, so it stays on.

Also switched off in Fire TV's own Settings (and switched back on there): Preferences > Privacy
Settings > Device Usage Data, Collect App Usage Data and Interest-based Ads; Preferences >
Featured Content > Allow Video Autoplay and Allow Audio Autoplay (Amazon's home is still opened
by every Home press, for a moment, and no longer starts a preview video when it is).

Sticks with Ambient Experience (the Fire TV Stick 4K Max, AFTKRT, here) hand the screensaver
to `com.amazon.tv.ftvambient`. With it disabled, such a stick goes to sleep, and turns the TV off,
when the screensaver should start (5 minutes by default), whatever the sleep setting. There, the
screensaver start was set to the same hour as sleep, so the stick stays on its screen for an hour
of inactivity and then sleeps (Amazon's screensaver settings show only 5, 10 or 15 minutes, and
choosing one there brings the early sleep back):
`settings put system screen_off_timeout 3600000; settings put secure sleep_timeout 3600000`.
The Fire TV Stick 4K Plus has no Ambient Experience: its screensaver starts at 15 minutes as
usual, and it sleeps after an hour (`settings put secure sleep_timeout 3600000`; it was 20 minutes).

Fire OS 8.1.8.5 refuses to disable some packages as protected, among them
`com.amazon.device.metrics`, `com.amazon.device.logmanager`, `com.amazon.device.crashmanager`
and `com.amazon.ftvads.deeplinking`.

Private DNS on the TV (for example an ad-blocking resolver) fails while Tailscale runs there:
all traffic goes through Tailscale's VPN, where Android reports Private DNS as broken and no
names resolve. Set the resolver as a nameserver in Tailscale's DNS settings instead.

## Data and credits

- Film and TV data and artwork: [TMDB](https://www.themoviedb.org/). This product uses the TMDB
  API but is not endorsed or certified by TMDB. Streaming availability: JustWatch, via TMDB.
- Links into the streaming apps: JustWatch's public GraphQL API, which is unofficial and may
  change (then "Open …" opens the app itself). Only a title's name is sent: for the banner's titles
  and a details page as they are shown.
- Scores and schedules: ESPN's public scoreboard feed, which is unofficial and may change.
- Weather: [Open-Meteo](https://open-meteo.com/).
- Font: [Inter](https://rsms.me/inter/), SIL Open Font License 1.1 (`assets/fonts/Inter-OFL.txt`).
  No Apple fonts, symbols or templates are used.
- App logos are trademarks of their owners, and the backgrounds and several icons were supplied
  for personal use. Keep this repository private.
