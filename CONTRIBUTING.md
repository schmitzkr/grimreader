# Contributing

Fixes and features are welcome. This page says what a pull request needs
so it can be merged without going back and forth.

## Before you start

- For anything larger than a small fix, open an issue first and say what
  you plan to do. It saves building something that will not fit.
- One change per pull request. Two unrelated fixes are two pull requests.

## Setting up

Needs JDK 21 and an Android SDK with platform 37.1; the
[README](README.md#building) has the details. `core` is plain Kotlin
(models, the server client, progress maths) and `app` is the Compose app.

To try a build without a server of your own, follow the
[test environment guide](docs/test-environment.md). Never test against a
real server: the tests overwrite reading positions.

## Checks to run

These are the same three steps CI runs, and all must pass:

```
./gradlew :core:test :app:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

Then try the change in the app. What to try depends on what you touched:

- **Anything visual:** light, dark and pure black themes, and a narrow
  phone. A tablet too if the layout changes.
- **Readers, progress or downloads:** each kind of book the change can
  reach (ebook, comic, PDF, audiobook), including one made of many
  files, such as a comic or a multi-track audiobook.
- **Anything that talks to the server:** a slow connection and no
  connection. The test environment guide has a delay proxy for this.

## The pull request

The description box starts with a short template; fill in its headings.

- **Title** in conventional-commit form, for example
  `fix(reader): keep the place after a rotation`. Pull requests are
  squash-merged, so the title becomes the commit on `main`.
- **Only the change itself in the diff.** No reformatting, rewrapped
  lines or reordered imports in code you did not otherwise change. They
  hide the real change and cause conflicts with other open work.
- **Description:** what changes for users, anything that behaves
  differently outside the screen you worked on, and the issue it closes
  (`Closes #123`).
- **Say what you tested and what you did not.** A short "Tested" list
  and a "Still to test" checklist is enough. "Not run on a device" is a
  fine thing to write; leaving it out is not.
- Add or update unit tests when you change logic in `core`.

## What review looks at

- Does it do what the description says, and nothing else?
- Is behaviour that changed outside the UI mentioned?
- Does it still work on older servers? The app is tested with Grimmory
  3.5.0 and 3.6.0.
- A few rules of this codebase:
  - Everything that talks to the server goes through `core`. The app
    never builds a request itself.
  - Never catch `Exception` around a suspend call without rethrowing
    `CancellationException` first, or leaving a screen shows up as an
    error.
  - Do not name other apps or projects in issues, pull requests, commits
    or the README.

## After you open it

- CI has to be approved by a maintainer the first time you contribute.
- A maintainer may push a small fix to your branch instead of asking for
  another round, and will say so in a comment. Pull before you push
  again.
- Small leftovers are sometimes merged as they are and tracked in a
  follow-up issue.

## Licence

Contributions are accepted under the project's licence,
GPL-3.0-only; see [LICENSE](LICENSE).
