# Session and file backups

In the OpenCode TUI, use **`/sessions`** (plural) to open the built-in session
picker; `/session` is not the built-in picker command. The app pins the OpenCode
SQLite database path under `home/.local/share/opencode/opencode.db` and disables
the current-project-only session filter so sessions from other project folders
remain visible. The diagnostics screen reports whether that database exists.

OpenCode Termux stores user data in the app-private `filesDir` tree. The app's
OpenCode home is `home/`, projects are in `projects/`, and saved transcript
snapshots are in `conversations/`. OpenCode's own data under
`home/.local/share` is included, which is important for restoring its session
database and session history.

## Automatic session snapshots

While a terminal session is active, the app periodically saves a readable
terminal transcript into Saved conversations. It also writes a final snapshot
when a session exits or is closed. These are recovery records; they do not
serialize a running process and cannot restart an interactive shell at its
exact previous execution point.

## Full backup

Close all running terminal sessions, then use **Export full backup (.zip)** and
save the archive to a location outside the app, such as Downloads, Documents,
an SD card, or a cloud drive. The ZIP
contains:

- `home/` — OpenCode configuration, data, and session database.
- `projects/` — project files.
- `conversations/` — saved transcript snapshots.

The Linux root filesystem and bundled native runtime are excluded because the
app can reinstall them. Individual files can also be imported from Android's
file picker into `projects/imported/`, or exported from the Projects folder to
an Android-selected destination. The archive can contain credentials, API
keys, and private project files; keep it private.

After reinstalling or clearing app data, install/open the app, choose
**Import / restore backup (.zip)**, and select the archive. Restore replaces
files with matching paths in the included folders. Close all running terminal
sessions before exporting or restoring.

**Important:** Android Clear data erases app-private files. Automatic snapshots
help with app/process interruptions, but they cannot survive Clear data by
themselves. Export the ZIP to shared storage before clearing data, then import
it afterward. A live process itself cannot be preserved by any app backup. The floating
terminal companion shows the active terminal's rendered output and can send
input; it is not a separate chat client and does not manufacture message
bubbles from terminal text.
