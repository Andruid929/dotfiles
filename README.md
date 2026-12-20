# dotfiles

A command-line tool that saves your config files under short keys and puts them back where they belong.

Save a file such as `.bashrc` once, and dotfiles keeps a copy of its contents along with where it came from. On a fresh
install, or after a bad edit, put it back with one command. It runs on Linux, macOS and Windows, anywhere Java 25 runs.

```bash
dotfiles save -f ~/.bashrc             # keep a copy of ~/.bashrc under the key "bashrc"
dotfiles list                          # see everything that's saved
dotfiles view bashrc                   # show where it lives and what's in it
dotfiles place bashrc                  # write it back to ~/.bashrc
dotfiles update bashrc                 # replace the saved copy after editing the file
```

dotfiles asks before anything it can't undo: it won't overwrite a file, replace a saved copy or delete its own data
until you answer `y`.

## Installation

dotfiles has no release yet, so build it from source. You need JDK 25 or newer and Maven 3.6.3 or newer; the build
stops with a message if either is too old.

```bash
git clone https://github.com/Andruid929/dotfiles.git
cd dotfiles
mvn package
```

This runs the tests and writes `target/dotfiles.jar`, the only file you need to keep. Copy it somewhere it won't move
and give it a short command. On Linux and macOS:

```bash
mkdir -p ~/.local/bin
cp target/dotfiles.jar ~/.local/bin/
echo "alias dotfiles='java -jar ~/.local/bin/dotfiles.jar'" >> ~/.bashrc   # or ~/.zshrc
```

On Windows, put the jar in a folder on your `PATH` with a `dotfiles.cmd` beside it holding
`@java -jar "%~dp0dotfiles.jar" %*`, where `%~dp0` is the folder the `.cmd` file is in. Open a new terminal
afterwards, then check it works with `dotfiles --version`.

## Commands

| Command | What it does |
| --- | --- |
| `save -f <file> [-k <key>]` | Save a file under a new key, made from its filename (`.bashrc` is `bashrc`) unless `-k` gives one |
| `list` | List every saved dotfile |
| `view <key>` | Show where a dotfile belongs and what's in it |
| `place <key> [-p <path>] [-c]` | Write a dotfile back to disk. `-p` places it somewhere else (a folder, `.` included, keeps the saved filename), `-c` (`--create-folders`) creates missing folders |
| `update <key> [-k <new key>] [-p <new path>] [-d]` | Re-read the file into the saved copy, rename it or change where it belongs. `-d` changes the key or path without reading |
| `remove <key>` | Forget a dotfile. The file on disk is left alone |
| `config [-s <key:value>] [-r <key\|all>]` | List, set or reset dotfiles' settings |
| `log [-r [-n <lines>]]` | Show where the log file is, and with `-r` print its last 200 lines. `-n` prints fewer, from 1 to 200 |
| `purge [-l] [-s] [-a]` | Delete dotfiles' save and log files. `-l` keeps the log, `-s` keeps the save file, `-a` deletes the whole app folder |

Every command takes `-h` for its own help. A relative path counts from the folder you run the command in.

## What it saves

- **Text files**, read and written as UTF-8. It isn't meant for binary files.
- **One file per key.** To keep a folder of configs, save each file under its own key.
- **Contents and location only.** Permissions, ownership and timestamps aren't saved.
- **No empty files**, since there would be nothing to put back.

Saved locations are kept with your home folder as `~`, so the same entry works for another user name or machine.

## Where your data is kept

Everything lives in a `dotfiles` folder inside the `Documents` folder in your home folder (even if your system has
moved Documents elsewhere, such as into OneDrive):

| File | What it holds |
| --- | --- |
| `.files` | Every saved dotfile, as JSON |
| `.config` | dotfiles' own settings |
| `events.log` | A log of what each command did |

`.files` is the only copy of your saved dotfiles, so back it up with the rest of your documents.

## Development

```bash
mvn compile                          # build
mvn test                             # run the tests
mvn test -Dtest=DotfileTest          # run one test class
java -jar target/dotfiles.jar -h     # run a packaged build
```

Day-to-day work happens on the `work` branch, which is merged into `master` through pull requests.
