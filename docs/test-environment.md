# Test environment

How to test a build on an emulator against a throwaway Grimmory server, with
the server's own web reader as the second device. Never use a real server or
real reading progress: these tests overwrite positions, bookmarks and
highlights.

| Part | Address |
|---|---|
| Grimmory 3.6.0 and its database, in Docker | `http://127.0.0.1:6061` |
| Delay proxy, for slow-server tests | `http://127.0.0.1:6070` |
| The same two, seen from the emulator | `http://10.0.2.2:6061`, `http://10.0.2.2:6070` |
| Emulator | `emulator-5570` |

You need Docker, Python 3, `curl`, and what the README lists under Building.
The commands are for Bash (Git Bash on Windows). Run them all in one shell,
since later steps use the variables and the `api` function from earlier ones.

## 1. Server

```bash
export MSYS_NO_PATHCONV=1            # Git Bash: leave /paths for Docker and adb alone
WORK=${WORK:-$HOME/grimreader-test}  # everything outside Docker and the SDK goes here
NAME=${NAME:-grimtest}
PORT=${PORT:-6061}
PY=$(command -v python || command -v python3)
mkdir -p "$WORK" && cd "$WORK"

docker network create $NAME
docker run -d --name $NAME-db --network $NAME \
  -e MARIADB_ROOT_PASSWORD=throwaway -e MARIADB_DATABASE=grimmory \
  -e MARIADB_USER=grimmory -e MARIADB_PASSWORD=throwaway mariadb:11.4
docker run -d --name $NAME-app --network $NAME -p 127.0.0.1:$PORT:6060 \
  -e DATABASE_URL=jdbc:mariadb://$NAME-db:3306/grimmory \
  -e DATABASE_USERNAME=grimmory -e DATABASE_PASSWORD=throwaway \
  -e USER_ID=0 -e GROUP_ID=0 ghcr.io/grimmory-tools/grimmory:v3.6.0
until curl -sf localhost:$PORT/api/v1/setup/status; do sleep 3; done; echo
```

The port is bound to `127.0.0.1`, so nothing else on the network can reach it.

Create the test user, and a helper for calling the API as that user:

```bash
curl -s localhost:$PORT/api/v1/setup -H 'Content-Type: application/json' \
  -d '{"username":"tester","email":"tester@example.com","name":"Test User","password":"Throwaway123!"}'; echo

api() {  # api METHOD path [json]
  local token
  token=$(curl -s localhost:$PORT/api/v1/auth/login -H 'Content-Type: application/json' \
    -d '{"username":"tester","password":"Throwaway123!"}' |
    "$PY" -c 'import sys,json; print(json.load(sys.stdin)["accessToken"])')
  curl -s -X "$1" "localhost:$PORT/api/v1/$2" -H "Authorization: Bearer $token" \
    -H 'Content-Type: application/json' ${3:+-d "$3"}
}
```

This first user is an admin.

## 2. Books

| Book | Why it is here |
|---|---|
| Alice's Adventures in Wonderland | The plain case. Several pages of chapter IV start mid-paragraph |
| The Adventures of Sherlock Holmes | Chapters are `.html` files containing XHTML, which other EPUBs do not cover |
| Moby-Dick | Different markup, from the IDPF samples |
| Silent Test Audiobook | 40 minutes of generated silence, for player and sync tests |

```bash
curl -sSL -o alice.epub    https://www.gutenberg.org/ebooks/11.epub3.images
curl -sSL -o sherlock.epub https://www.gutenberg.org/ebooks/1661.epub.noimages
curl -sSL -o mobydick.epub https://github.com/IDPF/epub3-samples/releases/download/20230704/moby-dick.epub

cat > silent_mp3.py <<'EOF'
import struct, sys
frame = b"\xff\xfb\x90\xc4" + bytes(413)          # one silent 128 kbps, 44.1 kHz frame
def tag(key, text):
    data = b"\x00" + text.encode("latin1")
    return key + struct.pack(">I", len(data)) + b"\0\0" + data
tags = tag(b"TIT2", "Silent Test Audiobook") + tag(b"TALB", "Silent Test Audiobook") + tag(b"TPE1", "Test Author")
n = len(tags)
size = bytes([n >> 21 & 127, n >> 14 & 127, n >> 7 & 127, n & 127])
with open(sys.argv[1], "wb") as f:
    f.write(b"ID3\x03\0\0" + size + tags + frame * (2400 * 44100 // 1152))
EOF
"$PY" silent_mp3.py "Silent Test Audiobook.mp3"

docker exec $NAME-app mkdir -p /books/epubs /books/audio
for f in alice sherlock mobydick; do docker cp $f.epub $NAME-app:/books/epubs/; done
docker cp "Silent Test Audiobook.mp3" $NAME-app:/books/audio/

library() {  # library name folder type
  api POST libraries "{\"name\":\"$1\",\"icon\":\"book\",\"iconType\":\"LUCIDE\",\"watch\":false,\"paths\":[{\"path\":\"$2\"}],\"formatPriority\":[\"$3\"],\"allowedFormats\":[\"$3\"],\"organizationMode\":\"BOOK_PER_FILE\",\"metadataSource\":\"EMBEDDED\"}"; echo
}
library "Test EPUBs" /books/epubs EPUB
library "Test Audio" /books/audio AUDIOBOOK
sleep 15
api GET "app/books?page=0&size=20" | "$PY" -c '
import sys, json
for b in json.load(sys.stdin)["content"]: print(b["id"], b["title"], b["primaryFileType"])'
```

The last command should list four books. Note their ids: the API calls below
need them.

## 3. Emulator

Once, to create the virtual device:

```bash
SDK=$ANDROID_HOME   # for example ~/Android/Sdk, ~/Library/Android/sdk or $LOCALAPPDATA/Android/Sdk
TOOLS=$(ls -d "$SDK"/cmdline-tools/*/bin | head -1)
[ -e "$TOOLS/sdkmanager.bat" ] && BAT=.bat || BAT=
IMAGE="system-images;android-37.0;google_apis;x86_64"   # arm64-v8a on an ARM computer
echo "$IMAGE" > "$WORK/image.txt"
"$TOOLS/sdkmanager$BAT" --package_file="$WORK/image.txt"
echo no | "$TOOLS/avdmanager$BAT" create avd -n grimreader-test -k "$IMAGE" -d pixel_7
```

The package name goes through a file because the Windows version of
`sdkmanager` splits it at the semicolons. The app's `minSdk` is 26, so
`system-images;android-26;google_apis;x86_64` is worth a second device when a
change touches anything version-dependent.

Each time, in its own terminal:

```bash
"$SDK/emulator/emulator" -avd grimreader-test -port 5570 -no-snapshot -no-boot-anim
```

Build the commit under test and install it:

```bash
ADB="$SDK/platform-tools/adb"
./gradlew :app:assembleDebug         # from the repository root
"$ADB" -s emulator-5570 install -r -d app/build/outputs/apk/debug/app-debug.apk
```

`-r -d` keeps the app's data and allows going back to an older build, which is
how upgrades are tested. To test a PR without disturbing your checkout, use a
separate worktree and copy `local.properties` into it.

In the app, sign in to `http://10.0.2.2:6061` (or `:6070` to go through the
proxy below), choose **Connect anyway**, and use `tester` /
`Throwaway123!`. The debug package is `is.schmitzkr.grimreader.debug`.

## 4. The second device

Open `http://127.0.0.1:6061` in a browser as `tester`. The EPUB reader is at
`/ebook-reader/book/ID`. Highlights and positions made there are the "other
device" in sync tests.

Progress can also be set directly, which is more exact. For an audiobook at
20:00, with its book id and file id (`files[0].id` from `app/books/ID`):

```bash
api PUT app/books/ID/progress '{"audiobookProgress":{"positionMs":1200000,"percentage":50},"fileProgress":{"bookFileId":FILE_ID,"positionData":"1200000","positionHref":null,"progressPercent":50}}'
api GET app/books/ID/progress
```

Useful for checking results: `annotations/book/ID` lists highlights with their
text and CFI, `bookmarks/book/ID` lists bookmarks, and `books/ID` holds
`epubProgress.cfi`.

## 5. Slow and missing connections

This proxy passes everything to the server and can delay every API reply:

```bash
cat > delay_proxy.py <<'EOF'
import http.client, http.server, os, time
UPSTREAM = int(os.environ.get("PORT", 6061)); LISTEN = int(os.environ.get("PROXY_PORT", 6070))
delay = 0.0
class Proxy(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def handle_any(self):
        global delay
        if self.path.startswith("/__delay?s="):
            delay = float(self.path.split("=")[1])
            return self.answer(200, [], str(delay).encode())
        started, wait = time.time(), delay
        size = int(self.headers.get("Content-Length") or 0)
        upstream = http.client.HTTPConnection("127.0.0.1", UPSTREAM, timeout=60)
        headers = {k: v for k, v in self.headers.items() if k.lower() not in ("accept-encoding", "connection")}
        upstream.request(self.command, self.path, self.rfile.read(size) if size else None, headers)
        reply = upstream.getresponse(); data = reply.read()
        if "/api/" in self.path: time.sleep(wait)
        print(f"{time.strftime('%H:%M:%S')} +{time.time() - started:.1f}s {self.command} {self.path} {reply.status}", flush=True)
        self.answer(reply.status, reply.getheaders(), data)
    def answer(self, status, headers, data):
        try:
            self.send_response(status)
            for k, v in headers:
                if k.lower() not in ("transfer-encoding", "content-length", "connection"): self.send_header(k, v)
            if status not in (204, 304): self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            if self.command != "HEAD": self.wfile.write(data)
        except OSError: print("  the app gave up on", self.path, flush=True)
    do_GET = do_POST = do_PUT = do_PATCH = do_DELETE = do_HEAD = handle_any
    def log_message(self, *args): pass
http.server.ThreadingHTTPServer(("127.0.0.1", LISTEN), Proxy).serve_forever()
EOF
python delay_proxy.py     # or python3; in its own terminal, in $WORK. It logs each request
```

```bash
curl "http://127.0.0.1:6070/__delay?s=10"   # delay replies by 10 seconds
curl "http://127.0.0.1:6070/__delay?s=0"    # back to normal
"$ADB" -s emulator-5570 shell cmd connectivity airplane-mode enable    # or disable
```

**Newer place on another device:** download the book and leave it at an early
place, move it further on from the web reader or the API, set the delay to 10,
then open the book. Put the early place back before each repeat, and force-stop
the app first: a book that is still playing overwrites the place you set.

## 6. Looking inside the EPUB reader

Debug builds allow remote debugging of the reader's page. Open
`chrome://inspect` in desktop Chrome while a book is open in the app, or
forward the socket for a script that speaks the DevTools protocol:

```bash
PID=$("$ADB" -s emulator-5570 shell pidof is.schmitzkr.grimreader.debug)
"$ADB" -s emulator-5570 forward tcp:9333 localabstract:webview_devtools_remote_$PID
curl -s http://127.0.0.1:9333/json
```

In its console, `reader.next()`, `reader.prev()`, `reader.display(cfi)` and
`reader.goToPercentage(45)` do what the app's own controls do, which is
quicker and more repeatable than swiping. Still use real taps for anything
about touch. Reader errors are logged under the `EpubReader` tag:

```bash
"$ADB" -s emulator-5570 logcat -d | grep -E " E EpubReader|E/EpubReader|FATAL EXCEPTION"
```

## Things that mislead

- **Reopening** means leaving the book and opening it again. Jumping back to a
  saved position with the book still open is not the same test.
- **Saving takes a few seconds.** Wait about five after a page turn before
  leaving the book or reading the position from the server.
- **Check more than one page.** Some position bugs only show on pages that
  start mid-paragraph, or after the first rotation.
- **Compare with a build that lacks the change.** It shows whether a failure
  is new, and whether the test can fail at all.
- **Rotate with** `adb shell wm user-rotation lock 1` and back with `lock 0`.
  The `user_rotation` system setting has no effect on this image.
- **A `UiAutomation` crash in the log** comes from `uiautomator dump`, not the
  app. Look for the app's package name under `FATAL EXCEPTION`.
- **Highlighting in the web reader from a script** needs a real mouse drag;
  setting the selection does not bring up its menu.
- **The emulator has a hardware keyboard,** so the on-screen keyboard does not
  appear.
- **If the emulator crashes** in `libgfxstream_backend`, update the emulator.
  Until then, start it with `-gpu swiftshader_indirect`. If it then hangs at
  startup behind a crash report window, add `-crash-report-mode never`.

Selecting text by finger, dragging handles and typing with a phone's own
keyboard still need a real phone.

## Reporting on a PR

Tick the items that pass in the description's "Still to test" list, and change
nothing else there. Leave one short comment with the commit tested, what
failed, and what is still to test. For a wrong place, give the text on both
sides and the saved CFI.

## Cleaning up

```bash
"$ADB" -s emulator-5570 emu kill
docker rm -f -v $NAME-app $NAME-db && docker network rm $NAME
```

Stop the proxy with Ctrl+C. To remove everything, delete the virtual device
with `avdmanager delete avd -n grimreader-test`, and then the `$WORK` folder.
