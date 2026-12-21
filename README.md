# GSync

An Android app for copying a selected phone folder and its subfolders to a dedicated folder in My Drive. It works directly with Google Drive and does not require a GSync server.

| Mode | Behavior |
| --- | --- |
| Upload Only (default) | Back up new files and phone edits. Deleting a file on the phone never deletes the Drive copy. Independent edits in Drive are reported, not overwritten. |
| Two-Way | Copy new files in either direction and apply edits made on one side since the last successful sync. If both versions changed, leave both intact. A known file or directory missing on one side is held for manual review; this version does **not** propagate deletions. |

Pick a local folder in Android's file picker, tap **Connect Google Drive**, then use **Sync now**. For regular backups, turn on **Automatic sync**. Android schedules it roughly hourly, not on an exact clock. The default is to use unmetered networks only.

GSync uses the app-scoped Drive permission for Upload Only. For Two-Way, it requests full Drive permission because the narrower scope can't reliably see files manually uploaded in the Drive UI. The app limits syncing to its own dedicated directory regardless of scope. The first local folder is paired to a newly created GSync directory; choosing a different local folder creates a separate destination. To restore the original pairing, don't unlink or clear its app data. This release handles regular files, not Google Docs, Sheets, Slides, or shortcuts. File data is staged in private app cache during a transfer, so have at least as much free space as your largest file. No fixed per-file size limit is imposed by GSync; Drive quota, network access and Android work time still apply.

## Google Cloud setup (required for sign-in)

1. In [Google Cloud Console](https://console.cloud.google.com/), enable **Google Drive API** and set up Google Auth Platform.
2. For an External app in testing, add your Google account as a test user. If used outside a personal test, review Google's OAuth verification obligations, particularly for the restricted full Drive scope.
3. Under **Clients**, create an **Android** OAuth client. Enter package **app.gsync** and the **SHA-1 of the certificate that signed the APK you will install**. Do not use a Web client, put credentials in source, or send them in chat. The Android client is matched by package and signing certificate.
4. Configure the scopes used by the modes you plan to test: `https://www.googleapis.com/auth/drive.file` and, for Two-Way, `https://www.googleapis.com/auth/drive`.

See [Android authorization](https://developer.android.com/identity/authorization) and [Drive scope selection](https://developers.google.com/workspace/drive/api/guides/api-specific-auth).

## Build and verify

Install JDK 17, Gradle 8.9, and Android SDK Platform 35. Run:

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
