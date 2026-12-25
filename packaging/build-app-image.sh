#!/usr/bin/env bash
#
# Builds the shaded jar and wraps it, together with a trimmed Java runtime, into a self-contained
# app-image (no Java needed on the user's machine), then archives it for the current OS and CPU.
#
# jpackage cannot cross-build, so run this on each OS you want a package for (the release workflow does).
# The JDK on PATH (or JAVA_HOME, outside Windows) must be 25 or newer.
#
# Usage: packaging/build-app-image.sh        (set SKIP_TESTS=1 to skip the test run)
#
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."

APP_NAME="dotfiles" # Matches the picocli command name, so this is what users type
JAR_NAME="dotfiles.jar"
MAIN_CLASS="net.druidlabs.dotfiles.Main"
MIN_JDK=25

case "$(uname -s)" in
    Linux*) os="linux" ;;
    Darwin*) os="macos" ;;
    MINGW* | MSYS* | CYGWIN*) os="windows" ;;
    *)
        echo "Unsupported OS: $(uname -s)" >&2
        exit 1
        ;;
esac

case "$(uname -m)" in
    x86_64 | amd64) arch="x64" ;;
    aarch64 | arm64) arch="arm64" ;;
    *) arch="$(uname -m)" ;;
esac

#On Windows JAVA_HOME is a backslash path that breaks PATH here, setup-java already puts the JDK on PATH
if [[ $os != "windows" && -n "${JAVA_HOME:-}" ]]; then
    export PATH="$JAVA_HOME/bin:$PATH"
fi

jdk_major="$(jpackage --version | tr -d '\r' | cut -d. -f1)"

if ((jdk_major < MIN_JDK)); then
    echo "JDK $MIN_JDK or newer is required, found JDK $jdk_major" >&2
    exit 1
fi

#Git Bash on Windows may check mvnw out with CRLF line endings, so use the .cmd wrapper there
if [[ $os == "windows" ]]; then
    mvn_cmd="./mvnw.cmd"
else
    mvn_cmd="./mvnw"
fi

echo "==> Building the shaded jar"
"$mvn_cmd" -B clean package ${SKIP_TESTS:+-DskipTests}

#The version is baked into the jar manifest from the pom, so ask the jar instead of parsing the pom
version="$(java -jar "target/$JAR_NAME" --version | tr -d '\r')"

#The release workflow sets this from the Git tag, so a tag that disagrees with the pom never gets released
if [[ -n "${EXPECTED_VERSION:-}" ]]; then
    if [[ $version != "$EXPECTED_VERSION" ]]; then
        echo "The pom is at version $version but the release tag says $EXPECTED_VERSION" >&2
        exit 1
    fi

    if [[ $version == *-SNAPSHOT ]]; then
        echo "The pom is at a snapshot version, $version" >&2
        exit 1
    fi
fi

#jpackage only takes numeric versions on Windows and macOS, so a snapshot build is packaged as the release it leads
#to. The archive name keeps the real version
app_version="${version%-SNAPSHOT}"

echo "==> Packaging version $version for $os-$arch"

#jdeps lists the JDK modules the app (and its dependencies) use, so the bundled runtime stays small
modules="$(jdeps --multi-release "$jdk_major" --ignore-missing-deps --print-module-deps "target/$JAR_NAME" | tr -d '\r')"

#Reflection hides these from jdeps. Without jdk.localedata, non-English locales fall back to root number formats.
#Without jdk.charsets, a console using an extended code page (such as Cp949) is not recognised and the output breaks
modules="$modules,jdk.localedata,jdk.charsets"
echo "==> Runtime modules: $modules"

#jpackage copies everything in --input, so give it a folder holding only the shaded jar
rm -rf target/jpackage-input target/dist
mkdir -p target/jpackage-input target/dist
cp "target/$JAR_NAME" target/jpackage-input/

jpackage_args=(
    --type app-image
    --name "$APP_NAME"
    --app-version "$app_version"
    --vendor "Druid Labs"
    --description "Saves config files under short keys and puts them back"
    --input target/jpackage-input
    --main-jar "$JAR_NAME"
    --main-class "$MAIN_CLASS"
    --add-modules "$modules"
    --dest target/dist
)

#Without this the Windows launcher is a GUI program and prints nothing to the terminal
if [[ $os == "windows" ]]; then
    jpackage_args+=(--win-console)
fi

echo "==> Running jpackage"
jpackage "${jpackage_args[@]}"

case "$os" in
    linux)
        entry="$APP_NAME"
        launcher="target/dist/$APP_NAME/bin/$APP_NAME"
        ;;
    macos)
        entry="$APP_NAME.app"
        launcher="target/dist/$APP_NAME.app/Contents/MacOS/$APP_NAME"
        ;;
    windows)
        entry="$APP_NAME"
        launcher="target/dist/$APP_NAME/$APP_NAME.exe"
        ;;
esac

#Smoke test: runs the launcher in a throwaway home, so it loads picocli, Jackson, logback, the config and the start of
#the sync code on the bundled runtime without ever touching a real setup. The launcher takes no JVM flags, so the
#home goes through JAVA_TOOL_OPTIONS, and on Windows the sync folder comes from LOCALAPPDATA instead
echo "==> Smoke testing $launcher"
smoke_home="$(mktemp -d)"
trap 'rm -rf "$smoke_home"' EXIT

if [[ $os == "windows" ]]; then
    smoke_home_java="$(cygpath -w "$smoke_home")"
    export LOCALAPPDATA="$smoke_home_java\\AppData\\Local"
else
    smoke_home_java="$smoke_home"
fi

export JAVA_TOOL_OPTIONS="-Duser.home=$smoke_home_java"

#Runs one launcher command and checks its exit code, showing its output either way
expect_exit() {
    local expected="$1"
    shift

    local actual=0
    "$launcher" "$@" || actual=$?

    if ((actual != expected)); then
        echo "'$APP_NAME $*' exited $actual, expected $expected" >&2
        exit 1
    fi
}

reported="$("$launcher" --version | tr -d '\r')"

if [[ $reported != "$version" ]]; then
    echo "Launcher reported '$reported', expected '$version'" >&2
    exit 1
fi

echo "smoke=1" > "$smoke_home/.smokerc"
expect_exit 0 save -f "$smoke_home_java/.smokerc"
expect_exit 0 list
expect_exit 0 config
expect_exit 2 status #No sync provider set, which the user has to fix

listed="$("$launcher" list)"

if [[ $listed != *smokerc* ]]; then
    echo "'$APP_NAME list' doesn't show the dotfile the smoke test saved" >&2
    exit 1
fi

unset JAVA_TOOL_OPTIONS

archive_base="$APP_NAME-$version-$os-$arch"

if [[ $os == "windows" ]]; then
    archive="$archive_base.zip"
    #The JDK's jar tool writes plain zips, unlike Compress-Archive which fails when launched from PowerShell 7
    jar --create --file "target/dist/$archive" --no-manifest -C target/dist "$entry"
else
    archive="$archive_base.tar.gz" #tar keeps the launcher's executable bit, which zip tools often drop
    tar -czf "target/dist/$archive" -C target/dist "$entry"
fi

#The plain jar is released too, for anyone who already has Java, and is taken from the Linux build
if [[ $os == "linux" ]]; then
    cp "target/$JAR_NAME" target/dist/
fi

echo "==> Done: target/dist/$archive"
