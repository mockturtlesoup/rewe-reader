# Google Drive sync

Each person signs in with their own Google account. The app keeps their books in a
**REWE reader** folder in their My Drive and saves each book's reading position on that
book's Drive file (as private app properties, invisible in Drive). Nothing is shared
between people and there is no server.

## How it behaves

- **Adding a book** on one device uploads it; other devices download it the next time the
  library opens (or on **Sync now**). Books are matched by their content (MD5), so the
  same EPUB added on two devices is stored once.
- **Reading position** is uploaded about 15 seconds after you stop turning pages, and when
  you close the book. When a book opens, the app checks Drive (waiting at most 3 seconds):
  - the other device read further and more recently: the book opens there;
  - the other device saved more recently but is *behind* (re-reading): the app asks
    "Go to your other place?";
  - this device is newer: its place is uploaded.
- **Deleting a book** on a device moves its Drive copy to the Drive trash, and the other
  devices remove it at their next sync. Trashing the file in Drive does the same. A file
  that disappears for good (trash emptied) is uploaded again by any device that still has it.
- **Turn off sync** (library, More) keeps every book on the device and in Drive.
- Bookmarks are not synced yet.

## Access the app asks for

The app asks for `drive.file`: it can see only files it created itself. Google rates this
scope non-sensitive, so anyone can sign in without the app being reviewed. EPUBs you copy
into the folder from a computer are **not** seen; add them on a device instead with
**Add book**, which can pick files from Google Drive.

## One-time Google Cloud setup (owner of the app)

The app contains no client ID or secret. Google recognises it by its package name and
the SHA-1 of the key that signs it, so you only register those once.

1. Open <https://console.cloud.google.com/>, and create a project (for example "REWE reader").
2. Go to **APIs & Services → Library**, search for **Google Drive API**, and click **Enable**.
3. Go to **Google Auth Platform** (<https://console.cloud.google.com/auth/overview>) and click
   **Get started**. App name: `REWE reader`; support email: yours; Audience: **External**;
   contact email: yours. Agree and **Create**. Don't upload a logo: a logo makes Google
   verify the app's branding first.
4. **Data access → Add or remove scopes**: tick `.../auth/drive.file` (or paste
   `https://www.googleapis.com/auth/drive.file`), **Update**, **Save**.
5. **Audience → Publish app → Confirm**, so any Google account can sign in. With only
   `drive.file` there is no review. (If you'd rather keep it in *Testing*, add each person
   under **Test users** instead.)
6. **Clients → Create client**: Application type **Android**; Package name
   `io.github.mockturtlesoup.rewereader`; SHA-1 certificate fingerprint: the SHA-1 of the
   release signing key (the keystore behind the `SIGNING_KEYSTORE_BASE64` secret). Print it
   with Java's `keytool`, entering the store password when asked:

   ```
   keytool -list -v -keystore rewe-reader-release.jks -alias rewereader | grep SHA1
   ```

   Paste the `SHA1:` value and click **Create**.

It can take a few minutes before sign-in works. If the app says Google sign-in "isn't set up
for this copy of the app", the package name or SHA-1 in step 6 doesn't match the APK.

The device needs Google Play services (on a Boox: Settings → Apps → enable Google Play).
