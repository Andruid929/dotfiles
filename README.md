# dotfiles

A command-line tool that saves your config files under short keys and puts them back where they belong.

Save a file such as `.bashrc` once, and dotfiles keeps a copy of its contents along with where it came from. On a fresh
install, or after a bad edit, put it back with one command. To keep several machines alike, push your saved dotfiles to
your own Google Drive and pull them on the others.

It's tested on Linux and Windows. macOS is experimental: its tests pass there and it's written to work (the folders it
uses are listed below), but nobody has used it on a Mac yet, so please report anything that goes wrong.

```bash
dotfiles save -f ~/.bashrc             # keep a copy of ~/.bashrc under the key "bashrc"
dotfiles list                          # see everything that's saved
dotfiles view bashrc                   # show where it lives and what's in it
dotfiles place bashrc                  # write it back to ~/.bashrc
dotfiles update bashrc                 # replace the saved copy after editing the file
```

dotfiles asks before anything it can't undo: it won't overwrite a file, replace a saved copy or delete its own data
until you answer `y`. The sync commands never ask: like git, they refuse anything that would lose changes and say what
to run instead.

dotfiles stores everything you save as plain text and encrypts nothing, so think twice before saving files that hold
secrets (see [Secrets](#secrets)).

## Installation

Each [release](https://github.com/Andruid929/dotfiles/releases/latest) has a download for each system that comes with
its own Java runtime, so there's nothing else to install, and the plain jar for anyone who already has Java 25 or newer:

| System | File |
| --- | --- |
| Linux (Intel/AMD) | `dotfiles-<version>-linux-x64.tar.gz` |
| Windows (Intel/AMD) | `dotfiles-<version>-windows-x64.zip` |
| macOS (Apple Silicon, experimental) | `dotfiles-<version>-macos-arm64.tar.gz` |
| Any system with Java 25 or newer | `dotfiles.jar` |

To check a download, get `SHA256SUMS.txt` from the same release and run `sha256sum -c --ignore-missing SHA256SUMS.txt`
beside it (on macOS `shasum -a 256 -c --ignore-missing SHA256SUMS.txt`); on Windows,
`certutil -hashfile <file> SHA256` prints the hash to compare with that file's line in it.

Then make the `dotfiles` command available from anywhere, and check it works with `dotfiles --version` in a new
terminal. To update later, delete the old folder and unpack the new download in its place: your saved dotfiles aren't
in it. On macOS, run the `xattr` line below again afterwards, since the new download has the quarantine flag too.

### Linux

Unpack it somewhere permanent and link the launcher into a folder on your `PATH`:

```bash
mkdir -p ~/.local/opt ~/.local/bin
tar -xzf dotfiles-<version>-linux-x64.tar.gz -C ~/.local/opt
ln -s ~/.local/opt/dotfiles/bin/dotfiles ~/.local/bin/dotfiles
```

If a new terminal says the command isn't found, log out and back in: on Debian and Ubuntu, `~/.local/bin` is only
added to your `PATH` at login, and only if it already existed then.

### macOS (experimental)

The app isn't signed, so macOS blocks a downloaded copy until its quarantine flag is removed:

```bash
mkdir -p ~/.local/opt
tar -xzf dotfiles-<version>-macos-arm64.tar.gz -C ~/.local/opt
xattr -dr com.apple.quarantine ~/.local/opt/dotfiles.app
echo 'alias dotfiles="$HOME/.local/opt/dotfiles.app/Contents/MacOS/dotfiles"' >> ~/.zshrc
```

dotfiles keeps its data in your Documents folder, so macOS may ask whether your terminal can access it.

### Windows

Unpack the zip somewhere permanent, such as `C:\Tools`, then add the unpacked `dotfiles` folder (the one holding
`dotfiles.exe`) to your `PATH`: open **Edit environment variables for your account**, select **Path**, choose **New**
and enter the folder's location. The app isn't signed, so SmartScreen may warn the first time it runs: choose
**More info**, then **Run anyway**. The first `dotfiles login` makes Windows ask whether to allow network access, since
the login waits for Google's reply on your computer; either answer works.

### With Java (the plain jar)

Keep `dotfiles.jar` somewhere it won't move and give it a short command. On Linux and macOS:

```bash
mkdir -p ~/.local/bin
cp ~/Downloads/dotfiles.jar ~/.local/bin/
echo "alias dotfiles='java -jar ~/.local/bin/dotfiles.jar'" >> ~/.bashrc   # or ~/.zshrc
```

On Windows, put the jar in a folder on your `PATH` with a `dotfiles.cmd` beside it holding
`@java -jar "%~dp0dotfiles.jar" %*`, where `%~dp0` is the folder the `.cmd` file is in.

### Building from source

You need JDK 25 or newer and Maven 3.6.3 or newer; the build stops with a message if either is too old.

```bash
git clone https://github.com/Andruid929/dotfiles.git
cd dotfiles
mvn package
```

This runs the tests and writes `target/dotfiles.jar`, which you set up as the plain jar above.
`packaging/build-app-image.sh` builds the download for the system it runs on.

## Commands

| Command | What it does |
| --- | --- |
| `save -f <file> [-k <key>] [--template]` | Save a file under a new key, made from its filename (`.bashrc` is `bashrc`) unless `-k` gives one. `--template` saves it as a [template](#templates) |
| `list [--templates]` | List every saved dotfile, marking templates. `--templates` lists only those |
| `view <key>` | Show where a dotfile belongs and what's in it |
| `place <key> [-p <path>] [-c]` | Write a dotfile back to disk. `-p` places it somewhere else (a folder, `.` included, keeps the saved filename; a template needs `-p`, and it's always a folder), `-c` (`--create-folders`) creates missing folders |
| `update <key> [-k <new key>] [-p <new path>] [-d] [--[no-]template]` | Re-read the file into the saved copy, rename it or change where it belongs. `-d` changes the key or path without reading. `--template` and `--no-template` make it a template or an ordinary dotfile again, changing nothing else when given alone |
| `remove <key>` | Forget a dotfile. The file on disk is left alone |
| `config [-s <key:value>] [-r <key\|all>]` | List, set or reset dotfiles' settings |
| `log [-r] [-n <lines>]` | Show where the log file is, and with `-r` print its last 200 lines. `-n` prints that many instead, from 1 to 200, with or without `-r` |
| `purge [-l] [-s] [-a]` | Delete dotfiles' save and log files. `-l` keeps the log, `-s` keeps the save file, `-a` deletes the whole app folder |

Every command takes `-h` for its own help. A relative path counts from the folder you run the command in.

## Templates

Some files have no one home: a `.gitignore` or an `.editorconfig` you copy into each new project. Save one as a
template, and `place` puts it wherever you say rather than back where it came from:

```bash
dotfiles save -f ~/projects/app/.gitignore --template   # keep it under the key "gitignore"
cd ~/projects/new-app
dotfiles place gitignore -p .                           # write .gitignore here
```

`place` refuses a template without `-p`, and for a template `-p` is always a folder, which gets the saved filename
(`-c` creates it if it's missing). Everything else works as for any dotfile: a template still remembers the file it
was saved from, so `update gitignore` re-reads that file, and `update -p` changes which file that is. To turn a saved
dotfile into a template, or back, use `update <key> --template` or `--no-template`.

Versions before 1.2.0 load a template as an ordinary dotfile, so a bare `place` there writes it back to the file it
was saved from.

## Syncing with Google Drive (optional)

Everything above works offline, with no account: sync is only for keeping several machines alike, and dotfiles never
goes online until you set it up.

Sync uses a Google Cloud OAuth client of your own, so your dotfiles only ever go to your own Drive, as plain text like
everything dotfiles saves, and dotfiles can only see the files it created there. Create the client once, by following
the [Google Drive setup guide](docs/google-drive-setup.md), and keep the file it gives you. Then, on each machine you
sync, choose Google Drive and log in with that file:

```bash
dotfiles config --set SyncProvider:GDrive
dotfiles login --credentials ~/Downloads/client_secret_<id>.apps.googleusercontent.com.json
```

| Command | What it does |
| --- | --- |
| `login [-c <path>] [-f]` | Log in to the sync provider in your browser. `-c` (`--credentials`) adds the client file first, `-f` replaces a different one already in place |
| `logout [-f]` | Revoke dotfiles' access and forget the login. `-f` only forgets it, for when the revoke can't reach the provider |
| `status [--fetch]` | Show the sync setup and whether this machine's dotfiles changed since the last sync. `--fetch` also compares them with Drive's copy and says whether to push or pull |
| `push [-f]` | Upload this machine's dotfiles to Drive |
| `pull [-f]` | Replace this machine's dotfiles with Drive's |
| `undo` | Undo the last push or pull |

`push` and `pull` refuse when the other side has changes they would replace: a push after another machine pushed, or a
pull after you saved something here. They list what differs and name the command to run, with `-f` (`--force`) to go
ahead anyway. Neither ever replaces the other side with nothing: `push` refuses when nothing is saved here, and `pull`
when Drive's copy is empty, even with `-f`.

`undo` puts back what the last push or pull replaced, and refuses if that side has changed since. It goes back one step:
undoing again does nothing until the next push or pull.

Logging out on one machine revokes the login for every machine using the same client, so use `logout -f` on a machine
you're only retiring.

## What it saves

- **Text files**, read and written as UTF-8. It isn't meant for binary files.
- **One file per key.** To keep a folder of configs, save each file under its own key.
- **Contents and location only.** Permissions, ownership and timestamps aren't saved.
- **No empty files**, since there would be nothing to put back.

Saved locations are kept with your home folder as `~`, so the same entry works for another user name or machine.

## How it compares

dotfiles copies each file's contents into one save file and writes them back when you ask: no git repository to
manage and no symlinks, and sync goes to your own Google Drive. It suits a handful of config files kept alike on a few
machines. For more than that, another tool is the better choice:

- **chezmoi** keeps your dotfiles in a git repository and applies them to your home folder. Its templates change a
  file's contents per machine, and it can encrypt files and read from password managers. Choose it for many machines
  that differ, or to keep your dotfiles in git. (Its templates aren't dotfiles' [templates](#templates), which are
  files you copy into any folder.)
- **yadm** is git with your home folder as the work tree, plus per-machine alternates, templates and encryption.
- **rcm**, **GNU Stow** and **dotbot** keep your dotfiles in a folder, usually a git repository, and symlink them into
  place, so editing a file edits the repository.
- **Mackup** backs up application settings to a synced folder such as Dropbox, Google Drive or iCloud, and knows where
  many apps keep theirs.

The others are older and widely used, and chezmoi supports macOS outright, where dotfiles is still experimental.
dotfiles is new and maintained by one person in their free time. What it doesn't do: encryption, per-machine
differences within a file, a history beyond one `undo`, or sync anywhere but Google Drive.

## Where your data is kept

Everything lives in a `dotfiles` folder inside the `Documents` folder in your home folder (even if your system has
moved Documents elsewhere, such as into OneDrive):

| File | What it holds |
| --- | --- |
| `.files` | Every saved dotfile, as JSON |
| `.config` | dotfiles' own settings |
| `events.log` | A log of what each command did |
| `.sync` | What the last push or pull did, so the next one knows what changed and `undo` knows what to put back |
| `backups/` | What the last push or pull replaced, as `<hash>.json`, kept for `undo` |

Unless you sync, `.files` is the only copy of your saved dotfiles, so back it up with the rest of your documents.

The sync login and client file are kept apart from these, so `purge` never deletes them: in `~/.config/dotfiles` on
Linux, `~/Library/Application Support/dotfiles` on macOS and `%LOCALAPPDATA%\dotfiles` on Windows. `logout` removes the
login and keeps the client file.

If `undo` can't be used, copying the backup over `.files` puts this machine's dotfiles back as they were before the last
pull. Don't edit the backup first: `undo` checks that it still matches its name.

## Secrets

dotfiles doesn't encrypt or hide anything. Saving a file that holds secrets, such as a `.netrc`, API tokens, `.pgpass`,
SSH or GPG keys or a `.env` file, is at your own risk. A plain-text copy of it ends up in:

- `.files`, and in `backups/` after a push or pull
- `dotfiles/dotfiles.json` on your Google Drive once you push, readable by anything with access to that account

## Development

```bash
mvn compile                          # build
mvn test                             # run the tests
mvn test -Dtest=DotfileTest          # run one test class
java -jar target/dotfiles.jar -h     # run a packaged build
```

Day-to-day work happens on the `fixes` branch, which is merged into `master` through pull requests.

## Licence

dotfiles is a personal project, maintained in my free time.

Copyright (C) 2026 Andruid929. Licensed under the GNU Affero General Public License, version 3 or (at your option) any
later version (`AGPL-3.0-or-later`); see [LICENSE](LICENSE). You can use, change and share it; a changed version you
share, or run for others over a network, has to come with its source under the same licence.

The jar also contains its dependencies, each under its own licence: they're listed in `THIRD-PARTY.txt` inside the
jar, with their notices in `META-INF/NOTICE` and the full texts in `META-INF/licenses/`. The downloads for each system
also bundle a Java runtime, OpenJDK, licensed under the GPL version 2 with the Classpath Exception; its licences are in
the runtime's `legal` folder (`lib/runtime/legal/` on Linux, `runtime\legal\` on Windows, under
`dotfiles.app/Contents/runtime/` on macOS).
