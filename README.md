# GSync

An Android app for syncing multiple phone folders and their subfolders. Each folder pair has its own destination in My Drive, sync settings, status and log. It works directly with Google Drive and does not require a GSync server.

| Mode | Behavior |
| --- | --- |
| Upload Only (default) | Back up new files and phone edits. Deleting a file on the phone never deletes the Drive copy. Independent edits in Drive are reported, not overwritten. |
| Two-Way | Copy new files in either direction and apply edits made on one side since the last successful sync. If both versions changed, leave both intact. A known file or directory missing on one side is held for manual review; this version does **not** propagate deletions. |

Use **Add Android folder** for each folder, then tap a folder card. Use **Connect Google Drive**, then **Sync now** or **Sync all**. Jobs run one pair at a time. Open **Pair settings** for sync direction, filtering, background sync, and network limits. Automatic sync and the network preference apply per pair; Android schedules periodic runs roughly hourly, not on an exact clock. Use **Audio files only** for recordings. Hidden entries such as .nomedia are skipped, not erased. Removing a pair does not delete the local folder or its Drive backup.

**View log** shows how many files Android made visible, plus the stage of each transfer and any Drive error details. It stores a short history on the phone and excludes filenames, paths, credentials and account identifiers. **Copy log** lets you choose if and where to share it. If GSync can see the folder but not its recordings, export a test recording from the Recorder or Phone app to a shared folder such as Documents/Recordings and add it as its own pair.

### Large folders
The app indexes each folder on disk, then checks up to 128 distinct names at a time. It waits for complete listings before treating a name as missing or deciding that a name is unique. Each verified result is saved individually, so another run can compare against completed copies without uploading those copies again. A new run still lists the selected folder again to detect changes.

If the log shows “Reading phone folder” without “Android query returned”, the Android storage provider has not returned the listing yet. If it returns but does not reach the first entry or never completes, try selecting a smaller, shared folder (for example a month of exported recordings). Batching cannot expose files the provider does not list.

### Upgrading
Install a higher-version APK with the same package and signing certificate over the old APK. Version 0.2 migrates the current 0.1 folder pair, its Drive destination and account, and its sync settings. Android retains the existing folder grant during an in-place update. There is no automatic APK downloader.

GSync uses the app-scoped Drive permission for Upload Only. For Two-Way, it requests full Drive permission because the narrower scope can't reliably see files manually uploaded in the Drive UI. The app limits syncing to its own dedicated directory regardless of scope. New pairs share **My Drive / GSync / Folder backups**, with one named subfolder per pair. Existing paired Drive folders are reused in place, including older top-level backups; this version does not move or delete them. Clearing app data removes pair configuration, not your Drive files. This release handles regular files, not Google Docs, Sheets, Slides, or shortcuts. File data is staged in private app cache during a transfer, so have at least as much free space as your largest file. No fixed per-file size limit is imposed by GSync; Drive quota, network access and Android work time still apply.

## Google Cloud setup (required for sign-in)

1. In [Google Cloud Console](https://console.cloud.google.com/), enable **Google Drive API** and set up Google Auth Platform.
2. For an External app in testing, add your Google account as a test user. If used outside a personal test, review Google's OAuth verification obligations, particularly for the restricted full Drive scope.
3. Under **Clients**, create an **Android** OAuth client. Enter package **app.gsync** and the **SHA-1 of the certificate that signed the APK you will install**. Do not use a Web client, put credentials in source, or send them in chat. The Android client is matched by package and signing certificate.
4. Configure the scopes used by the modes you plan to test: `https://www.googleapis.com/auth/drive.file` and, for Two-Way, `https://www.googleapis.com/auth/drive`.

See [Android authorization](https://developer.android.com/identity/authorization) and [Drive scope selection](https://developers.google.com/workspace/drive/api/guides/api-specific-auth).

## Build and verify

Install JDK 17, Gradle 8.9, Android SDK Platform 35, and Android Build Tools 35.0.0. Run:

```sh
gradle testDebugUnitTest assembleDebug signingReport
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`. Use the debug variant's SHA-1 from signingReport for that APK. CI debug artifacts are for testing, not in-place updates across independently signed runs. For regular use, retain a single private signing key and do not commit it.

### Test against a scratch folder first

1. Add a small .m4a file locally, run Upload Only, and play the uploaded copy in Drive.
2. Delete the local original, sync, and confirm Drive still has the copy.
3. Use a fresh scratch pair for Two-Way. Add a local file and upload a different file directly to that pair's Drive directory. Verify both copies after a sync.
4. Change a synced file on each side before the next run. The status must report a conflict and both files must remain unchanged.
5. Delete a synced file on one side. The surviving copy must remain intact; the status should report a held deletion.
