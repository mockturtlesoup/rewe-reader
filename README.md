# REWE reader

A personal Android ebook reader for an Onyx Boox Page and a phone, with tap-to-translate between German and English.

- Reads EPUB (2 and 3, reflowable) and TXT.
- Tap a word: a popup shows its translation. Long-press: the sentence and its translation.
- Libby-style reading: tap the right or left third to turn pages, the centre for controls, the top edge for a bookmark; chapter line, timeline, table of contents, search, "Back to page N" after jumps; Bright, Sepia and Dark.
- E-ink profile on Boox (pure black on white, no animations, a full refresh every N pages); the Boox page-turn buttons and the phone's volume keys turn pages.

## Install on the Boox or a phone

1. On the device, open the [latest release](https://github.com/mockturtlesoup/rewe-reader/releases/latest) in the browser and download the `rewe-reader-….apk` file.
2. Open the downloaded file. Android asks to allow installs from this source (the browser or file manager): allow it, go back, and tap **Install**.
   - Boox: if the file won't open, use the Boox file manager (Storage → Download) and tap the APK.
3. Open **REWE reader** and tap **Add book** to pick an EPUB or TXT file. You can also open an EPUB from a file manager with REWE reader.

Updates: install a newer APK the same way; your books and positions are kept. Every release is signed with the same key, so it installs over the old one.

### Sentence translation (first run)

Word lookups work offline straight away from the bundled dictionary. Sentence translation (long-press) and words the dictionary lacks use Google ML Kit, which downloads a German model of about 30 MB once, on Wi-Fi. On the Boox this needs Google Play services: **Settings → Apps → Enable Google Play**, then reopen the app. The library screen shows the download status and offers "Use any network" if you are not on Wi-Fi.

### Page-turn buttons

The reader treats Page Down / Volume Down as "next" and Page Up / Volume Up as "previous". If the Boox buttons work the wrong way round, turn on **Aa → Swap page-turn buttons**. If they do nothing, the same panel shows the last key code the app received; note it so it can be mapped.

### Sync between devices

Sign in with Google in the library to keep your books and reading position in a
"REWE reader" folder in your Google Drive. See [docs/google-drive-sync.md](docs/google-drive-sync.md),
which also has the one-time Google Cloud setup.

## Building

GitHub Actions builds the APK on every push and pull request (`.github/workflows/build.yml`):

1. `tools/build_dictionary.py` downloads FreeDict deu-eng and eng-deu, the FrequencyWords top-50k lists and the German lemma list, and writes `app/src/main/assets/dict/` (about 2.5 MB).
2. Gradle runs the `core` unit tests and builds a minified release APK.
3. Pushes to `main` publish a GitHub release with the signed APK.

Signing uses four repository secrets: `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`. Without them the build still works, but the APK is signed with a throwaway debug key and no release is published.

Local build: `python3 tools/build_dictionary.py && ./gradlew :app:assembleRelease` (needs the Android SDK).

## Project layout

- `core/` plain Kotlin: EPUB and TXT parsing into chapters, word and sentence boundaries, dictionary lookup with German lemmas, compound splitting and English suffix rules. Unit tests run on the JVM.
- `app/` the Android app (Jetpack Compose): library, reader with its own paginator (`reader/PageLayout.kt`), panels, translation service, e-ink handling.
- `tools/` the dictionary builder and the emulator screenshot check.

## Licenses of bundled data

- FreeDict deu-eng and eng-deu (Ding-based): GPL-3.0-or-later. https://freedict.org
- German lemma list from michmech/lemmatization-lists: ODbL.
- FrequencyWords (used at build time only): CC BY-SA 4.0.
- OpenDyslexic font: SIL Open Font License.
- Google ML Kit: Google's ML Kit terms.
