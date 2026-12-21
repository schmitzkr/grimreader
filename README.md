<img src="assets/icon/icon.png" alt="GrimReader app icon" width="120" align="left" />

### GrimReader

A native Android client for [Grimmory](https://grimmory.org), a self-hosted
digital library server. Kotlin and Jetpack Compose.

<br clear="left" />

> [!WARNING]
> **Early days.** GrimReader is under heavy development. Releases ship
> often and bugs are likely. Expect rough edges and please
> [open an issue](https://github.com/schmitzkr/grimreader/issues) when you
> hit one.

## What works today

- Connect to any Grimmory server, sign in with username and password or
  through your identity provider's SSO
- Tested with Grimmory 3.5.0, 3.6.0 and 3.7.0, and best on 3.6.0 or later: older
  servers can show the wrong number of finished audiobooks in your stats
- Home with the server's own rows, plus Up next in series and Recently
  finished (each switchable off in Settings)
- A button on the covers in Continue Reading and Continue Listening that
  goes straight to where you stopped
- Browse by series (the last one you read first), author or shelf, and
  search across the whole library
- Libraries with status and format filter pills and sorting
- Book detail with progress, mark finished and a row of similar books
- Audiobook playback: single-file and folder-based books, resume from the
  server's saved position, 30-second skips that cross track boundaries,
  chapters, speed (remembered per book), sleep timer with fade-out and an
  end-of-chapter option,
  auto-rewind after a pause, notification and lock-screen controls,
  Android Auto browsing
- Every book type the server stores opens in the app: FB2, AZW3 and MOBI
  are converted on the device and open in the EPUB reader, Kindle books
  with the same place and highlights as the web reader; a copy-protected
  book says so, and it or a supplementary file can be handed to another
  app; a book's files are listed on its page
- EPUB reader: chapters, bookmarks, highlights with notes saved to the
  server, five reading themes (light, sepia, dark, black and forest), text size, font choice and line spacing, swipe
  or tap the edges to turn a page, tap the middle to hide every control
  for distraction-free reading, progress saved as the same CFI and
  percentage the web reader uses so both open at the same place, and a
  place synced to the server from a Kobo opens close to where you stopped
- Comic (CBX) and PDF readers: pinch to zoom, double-tap, tap the edges to
  turn a page and the middle to hide the controls, page slider,
  right-to-left reading for manga, webtoon mode that stacks a comic's
  pages into one continuous vertical strip, fit to screen, width, height
  or original size, trimming of the plain white or black margin around
  pages, comic options remembered for a book or its whole series, the
  previous or next comic in the series offered on the first and last page, night
  mode for PDFs, progress saved to
  the server so the web reader opens on the same page
- Download any book for offline use: audiobooks play, ebooks and PDF
  open in their readers and comics keep every page, all from the device
  with no network; a Downloaded pill filters each library, and Settings →
  Downloads lists what is on the device with sizes and removal; downloads
  run in a foreground service with a progress notification and resume
  from the files already complete
- Positions saved on the device first and pushed to the server, so a lost
  connection never loses your place; pending saves retry on their own
- Reading and listening sessions recorded for the server's stats pages,
  queued on the device when offline
- Your stats in Settings: this week's listening and reading, streaks with a
  past-year grid, last seven days of listening, audiobooks in progress and
  finished
- Shake to reset a running sleep timer; libraries remember their sort and
  filter pills
- Floating mini player and navigation bar, the same floating chrome inside
  the readers, neutral theme with a choice of accent or your phone's own
  colours (Android 12 and later), pure-black option for OLED screens
- Tablets and landscape: libraries as two panes, wider Home tiles, Settings
  and stats at a readable width, two-column EPUB pages once the screen is
  wide enough
- Checks for a newer release on GitHub, with an in-app banner and one-tap
  install

## Screenshots

<table>
<tr>
<td><img src="docs/screenshots/home.png" width="300" alt="Home tab"><br>Home</td>
<td><img src="docs/screenshots/home-dark.png" width="300" alt="Home tab in dark mode"><br>Home (dark)</td>
</tr>
<tr>
<td><img src="docs/screenshots/libraries.png" width="300" alt="Libraries tab"><br>Libraries</td>
<td><img src="docs/screenshots/browse.png" width="300" alt="Browse tab, series list"><br>Browse</td>
</tr>
<tr>
<td><img src="docs/screenshots/book-ebook.png" width="300" alt="Ebook detail screen"><br>Book detail (ebook)</td>
<td><img src="docs/screenshots/book-audiobook.png" width="300" alt="Audiobook detail screen"><br>Book detail (audiobook)</td>
</tr>
<tr>
<td><img src="docs/screenshots/player.png" width="300" alt="Now Playing screen"><br>Now Playing</td>
<td><img src="docs/screenshots/mini-player.png" width="300" alt="Mini player over the Home tab"><br>Mini player</td>
</tr>
<tr>
<td><img src="docs/screenshots/epub-reader.png" width="300" alt="EPUB reader"><br>EPUB reader</td>
<td><img src="docs/screenshots/settings.png" width="300" alt="Settings screen"><br>Settings</td>
</tr>
<tr>
<td><img src="docs/screenshots/login.png" width="300" alt="Sign-in screen"><br>Sign in</td>
<td><img src="docs/screenshots/stats.png" width="300" alt="Stats screen"><br>Stats</td>
</tr>
</table>

## Coming next

Nothing on a public roadmap right now; [open an
issue](https://github.com/schmitzkr/grimreader/issues) for anything
missing or broken.

## Building

Needs JDK 21 and an Android SDK with platform 37.1.

```
./gradlew :core:test :app:testDebugUnitTest   # unit tests
./gradlew :app:assembleDebug                  # debug APK
./gradlew :app:assembleRelease                # release (debug-signed without the keystore env vars)
```

To try a build without a server of your own, see the
[test environment guide](docs/test-environment.md).

Sending a change? [CONTRIBUTING.md](CONTRIBUTING.md) says what a pull
request needs.

`core` is a plain Kotlin module (models, the Grimmory client, timeline
maths) with no Android in it; `app` is the Compose app.

Releases come from the Release workflow (`workflow_dispatch` with a version),
which stamps that version into the build, signs with the keystore in the
repository secrets, tags `vX.Y.Z` and publishes the APK on GitHub Releases.
The version of record is the tag; `app/build.gradle.kts` only holds a
placeholder, so no bump commit is needed.

The launcher icon is generated from `assets/icon/` (`icon.png` for the
README and stores, `icon_foreground.png` and `icon_monochrome.png` for the
adaptive icon layers in `app/src/main/res`).

## Licence

GNU General Public License v3.0 only (GPL-3.0-only), see
[LICENSE](LICENSE).

This applies to versions released from here forward. Earlier versions
were released under the MIT License; that grant isn't retracted and
those versions remain available under MIT.
