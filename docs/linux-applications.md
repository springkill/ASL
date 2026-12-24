# Linux Capsules

A Linux capsule is a Shroot distribution installed as its own Android application.
To create one from an installed environment,
open **Console > New session > Shroot environments**, select an environment,
then **Install Linux as an application**. Android confirms installation. Opening
the installed application requests confirmation before importing its backup.

The Android launcher keeps the environment's chosen name. When the guest's
`os-release` names an installed logo, MagicDesk uses it for the APK,
the environment picker and terminals opened from that picker. The picker can
also show the distribution's own display name. Missing artwork falls back to
the MagicDesk icon. MagicDesk resolves PNG, SVG and compressed SVG artwork
from the guest's icon themes and pixmaps. Reading it does not start Linux.

Each package owns a native Shroot bundle, mksh, an interactive terminal and a
private store under its own Android UID. It needs neither MagicDesk nor Shizuku
to run. Closing the terminal window retains its session; **End session** stops
that session, and the notification's **Stop** action stops the application's
owned service and processes. Android process and battery policies still apply.

The phone Control Panel shows **Process limit**. When it is on, Android can
stop child processes in larger Linux workloads. Tap the status (or the warning
when packaging a capsule) for the system setting. Changing it affects all
apps; it is optional and does not prevent low-memory kills. Without Shell,
MagicDesk can show a readable explicit value and open Android's developer
options. **Unknown** means MagicDesk could not determine the effective setting.

## Data And Updates

The APK contains the runtime, not the distribution's files. When MagicDesk
installs the app, it grants it access to the initial backup. Import creates a
private copy; changes in the capsule do not change the source environment.

**To move a capsule to another device:**

1. In the capsule, end the Linux session, then choose **Export APK and backup**
   and select a folder. It receives the installed, signed APK and a fresh
   `.tar.zst` backup including guest files and inode metadata.
2. Copy both files to the other device and install the APK.
3. Open the installed app, tap **Import backup** and select the `.tar.zst`
   file. MagicDesk is not needed on the receiving device. Reconnect Android
   folders there if needed; Android does not transfer document grants.

Exporting the same source identity again updates the same signed package. An
update replaces its bundled runtime without importing over its private store.
Package replacement stops that application's processes; stored files remain.
Uninstalling it deletes its Android-private data. Keep a Shroot backup before
uninstalling or clearing application data. End the terminal session, then choose
**Export backup** and a destination in Android's document picker. Export and
import use the same OCI archive as the Shroot CLI and preserve guest metadata.
The exported file can also be loaded with `docker load -i linux-backup.tar.zst`. Both operations
work without MagicDesk; cancellation releases the owned archive process,
streams and private temporary files.

Different packages have different Android UIDs. Guest root does not grant
access to another package's private files. Shroot's logical guest credentials
are not a substitute for this outer Android sandbox.

## Network Access

When packaging a Linux APK, clear **Allow network access** to omit both Android
permissions (`INTERNET` and `ACCESS_LOCAL_NETWORK`). Android then denies direct
IP sockets to the whole application UID, not just one Linux session. To change
this ceiling, update the same signed APK; it keeps its Linux data. Explicitly
connected services or document providers still act with their own permissions.

For a network-enabled APK, choose **Network** in its terminal menu. In MagicDesk,
select a User or Shell environment under **Shroot environments > Network**.
**Android network** is the native default. **Network with port forwarding** can
expose a Linux TCP or UDP service: for example, phone port `8080` to Linux port
`80`. Each rule listens on IPv4 loopback unless **Allow connections from other
devices** is selected. Loopback is local to the phone, not private to one app.
Android 17's local-network permission is separate: a forwarding rule does not
grant LAN access. **No external network** selects Shroot's private loopback;
it is a launch policy, not Android permission revocation.

Saving affects new process trees only. An explicitly supplied CLI `--network`
replaces the saved mode and port rules for that launch. Two launches cannot
reserve the same host port and protocol at once.

## USB Devices

On a device with USB host support, choose **USB devices** from the Capsule
menu. Select models or all authorized devices. Clear the selection to turn
sharing off, which is the default. The Capsule saves this choice for future
sessions. Restart the Linux session to change its selection.

Use **Grant access** to authorize a connected device for this Capsule.
MagicDesk's own grants do not apply. A matching device becomes visible
in an already enabled session. USB needs neither an internet permission
nor a connection to MagicDesk. Settings and grants are not part of a Linux
backup. See [USB access and limits](shroot.md#usb-devices).

## Android Folders

In a Linux APK, choose **Android folders** from the terminal menu. In MagicDesk
choose **Console > New session > Shroot environments**, select the User or Shell
environment, then **Android folders**. Select a directory in Android's picker
and choose **Read only** or **Read and write**. Write access is available only
when the provider grants it. Repeat to connect additional folders.

New Linux sessions mount each tree at the path shown, for example
`/mnt/android/Projects`. This is a live view, not an import. The saved choice
survives a restart; it is private to the Android package and selected environment,
and is not part of a Linux backup. A revoked grant makes that mount inaccessible;
it does not prevent the other mounts or Linux from starting. Select the folder
again to renew its grant.
Use `umount '/mnt/android/Projects'` for the current Linux namespace. To stop
mounting a folder in future sessions, select its row in **Android folders** and
choose **Forget**. Neither action deletes provider files.

**Between independent Capsules.** In the receiving Capsule, open **Android
folders**. In the file picker, open the locations menu, choose the other
Capsule and select a subdirectory such as `Projects`. Grant access, then select
**Read only** or **Read and write**. The next terminal sees the selected
folder under `/mnt/android`. Use **Forget** in the receiver to remove its
connection. The source Capsule keeps its files and its home entry in Files.
The two APKs have separate Android identities and need no running ASL session.
An environment cannot connect its own home back to itself, in a Capsule or in
MagicDesk; the home of another environment can be connected. For an older Capsule,
export an update from the same source and install it over the existing app.

These mounts expose documents, not a POSIX backing store for a distribution.
Provider capabilities determine which edits are possible. Atomic replacement,
recursive deletion through `rmdir`, Unix ownership and executable files are not
provided. A provider returning a non-seekable descriptor may not support random IO.

### Phone Storage

Linux does not see the phone's shared storage unless you choose it for that
environment. For a single folder, prefer **Connect folder**; Android's picker
does not offer the storage root or **Download**. To use the whole primary shared
storage of the current Android profile, select **Phone storage (/sdcard)** in
**Android folders** and choose **Read only** or **Read and write**. The setting
is off by default and applies to new sessions of this environment. It mounts the
storage itself, without a document provider. Android does not allow executable
files there, and its `/storage/emulated/0` paths are reached through `/sdcard`.

User environments require Android's **All files access** for MagicDesk. Each
Linux Capsule needs its own grant. Android grants the entire app read and write
access, even when the Linux mount is read-only. **Off** removes the mount from
future launches; revoke the app permission separately in Android Settings.
Shell uses the existing command service's access, not an app permission.
Android restrictions on private files still apply.

If the selected storage is unavailable, the launch fails rather than writing to
a local Linux directory under the same name. Restore access or choose **Off**.
The mounted files and permission are not included in Linux backups.

## File-Creation Mask

Android starts app and shell processes with the creation mask `077`. The
`shroot` command in MagicDesk consoles and every launch made through it
(`run`, `exec`, `login` and `--store`) start Linux with the usual login mask
`022` instead, so new files are `644` and directories `755`. Set a different
mask in the Linux shell profile or with `umask` inside a session. Shroot passes
the mask it was started with to the guest; other `shroot` commands keep the
caller's mask.

## Linux Files In Android

Android's **Files** app lists each installed User environment as a location
titled with the environment name. A Shell environment appears while the Shell executor is
running. A standalone Capsule exported with this version adds its own location
after a successful Linux restore. The location opens the home directory of
the environment's default Linux user. Android can browse,
open, copy in and out, create, rename, move within the environment and delete
there, and **Show hidden files** in **Files** reveals dotfiles. The files
remain in the Linux environment; Android receives descriptors for the same files
Linux uses, not copies.

`LinuxHomeProvider` implements this view for ASL and standalone Capsules. It starts
`libmagicdesk_guest_files.so --documents` in the selected environment through
`shroot exec`, with the APK's native library directory mounted read-only at
`/tmp/magicdesk-helpers`, and exchanges requests over an authenticated private
socket. Paths are resolved inside Linux, so symbolic links follow the guest's
view. A dangling link is listed but cannot be opened. The Capsule file helper
does not attach folders from its terminal. The helper stops after five
minutes without requests. An idle helper does not block an operation that needs
the environment to itself: Capsule export and backup, and `shroot backup`,
`remove`, `resolver`, `maintain` and `relocate-library` or `magicdesk linux dns`
in a MagicDesk console or through `guest.start`, first close the helper of that
environment and wait for its exit. A file operation in progress must finish
first; the command then reports that Linux files are in use. The location
becomes available again once the operation ends. Descriptors that Android apps
already hold stay open, so close editors before a backup.
Deleting a top-level system directory such as `/usr` is refused. Termux
environments are not offered.

Some file managers show only local storage. **Android folders** prefers a
system picker that can browse document providers and otherwise opens the
default picker. If background startup is restricted, open the source Capsule
once and reopen the picker.

## Optional MagicDesk Connection

To show a graphical program from a separate Linux APK:

1. In the **Linux APK**, open **⋮ > Connect to MagicDesk**. Choose **Audio + new X11 display**
   and tap **Connect**. MagicDesk provides the screen, keyboard data and sound.
   No Termux, Shizuku, second Linux installation or managed Desktop is needed.
2. In the **Linux APK**, save any work in the old terminal, choose **End session**,
   then **New terminal**. Run the installed graphical program there. No manual
   `DISPLAY` or socket configuration is needed.
3. In **MagicDesk**, long-press the console icon in Control Panel, open **Graphical sessions**,
   select the display named after the Linux APK, and open its viewer.

The consent dialog also offers ready X11/Wayland sessions and **Audio only**.
The new display closes with its connection; a borrowed display remains running.
Existing terminals keep their original environment. The connection grants neither
host shell commands nor arbitrary host file access. X11 clients sharing a display share X11's display authority;
select a separate graphical session for mutually untrusted clients.
The capsule mounts its connection credentials read-only in Linux. The host
does not share its own authorization directory.

**Android apps inside Linux.** In MagicDesk, turn on **Settings > Linux graphics >
Android apps in Linux desktops** first. When connecting, choose a new X11 or Wayland
display or an existing whole desktop, then select **Request Android windows**. Start
your Linux desktop in the connected terminal. In the focused viewer, choose
**Android Apps** from the Linux menu or run `magicdesk-android` in that desktop. Confirm
the capsule package and the Android app before sharing its window. Only this feature
needs the privileged service, not the Linux desktop. It works independently of web
access and MCP.

For Wayland, start the desktop compositor in the capsule. Connecting to a MagicDesk
server does not connect to a compositor running inside another Linux environment. Open
the command from a terminal inside the desktop so that it inherits the compositor's
socket.

The [window controls and permissions](graphics.md#android-windows-in-linux) apply to this
connection only. Ending the connected terminal, disconnecting or turning the setting off
closes its Android windows. The capsule does not inherit the host's Android app list or
file paths. If the option is missing on a whole desktop although the setting is on,
[update the capsule APK](#data-and-updates) from the original environment; its private
Linux files stay in place.

**Disconnect from MagicDesk** revokes the connection's endpoints and accepted
graphics streams. It does not stop Linux or unrelated host clients. Closing the
selected graphics server or losing either Android process also releases the
connection. Linux remains usable without reconnecting. Android document grants
remain separate from audio/graphics permission.

For package updates on **No external network**, select **No audio or display**
and **Temporary web access**. Other network profiles keep their own connectivity.
The new terminal has a private Linux loopback HTTP proxy, also used for HTTPS
tunnels. Package managers that honor `http_proxy` and `https_proxy` can use
public IPv4 mirrors on ports 80 and 443. Local addresses and non-default
network routes are excluded. No Android network permission is added to the
capsule. This is web access for programs in the session, not a package-only
allowlist. Disconnecting closes existing streams as well as new admission.

**Allow authorized MCP clients** is independent of internet, audio and display.
The next terminal uses the guest's `dbus-run-session`; select its session ID
from `linux.list` in MagicDesk. Standard MCP permissions apply to AT-SPI2,
raw D-Bus and guest commands. AT-SPI2 also needs an accessibility bus and a
participating application in that Linux session. On minimal Alpine, install
`dbus at-spi2-core gsettings-desktop-schemas` to start the accessibility bus. Ending the terminal or
disconnecting invalidates its automation handles.

## Implementation Boundary

- `guest-template` owns the generated application's Android lifecycle, private
  data, terminal and optional client connection. It runs native executables;
  the syscall runtime is never loaded into ART.
- `terminal-runtime` contains the shared terminal renderer, input contract,
  PTY framing and caller-owned native relay.
- `connection-runtime` contains Binder endpoint admission and revocable Unix
  stream ownership. Sockets are accepted under the executor's UID, checked and
  transferred as descriptors. Ordinary protocol IO is direct, not a Java proxy.
- `LinuxConnections` owns the grants for audio, graphics, Android windows, temporary web access and MCP.
  `GraphicalConnection` borrows an existing protocol server, not its executor,
  display, viewer or command authorization.
- The standalone [Shroot project](https://github.com/mekhontsev/shroot) owns
  storage, backup/import and Linux execution. Android packaging is not part of
  its runtime or C management API.

The Binder contract is an internal integration interface, not a stable public
ABI. Runtime and persistent-storage compatibility are governed independently
by Shroot's native admission contract.

## Verification

Device acceptance on Android 16 / ARM64 covers two generated, non-debuggable
Alpine packages with distinct Android UIDs. Checks include independent file
changes, hardlink metadata, denied guest access to the other package's private
path, same-package runtime updates without reimport, document-picker backup and
restore, and Activity recreation while the picker is open. Closing a window
retains its PTY; ending a session or stopping its notification releases its owned
process tree without stopping the other package.

The generated application and Linux both cold-start with MagicDesk force-stopped.
Optional cross-UID checks cover X11 and Wayland offscreen rendering/input,
X11 authentication and read-only credentials, PipeWire/Pulse playback, denied
consent and connection revocation without terminating Linux. These are delivery
and integration checks, not the full distribution matrix or API 34 device
coverage. Android package sandboxing remains the isolation boundary.

A separate two-UID Android 16 fixture checks that Android denies the capsule
a direct IP socket, Alpine installs packages with temporary web access, and a
subsequent MCP-only terminal exposes its accessibility bus until disconnect.
