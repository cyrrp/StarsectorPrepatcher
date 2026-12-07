#!/usr/bin/env bash
set -euo pipefail
unset PREPATCHER_ARGS  # Each fixture supplies its own Mikohime argument file.
MOD_ROOT="$(cd -- "$(dirname -- "$0")/.." && pwd)"
source "$MOD_ROOT/scripts/common.sh"
fixture="$(mktemp -d /tmp/prepatcher-shell.XXXXXX)"
cleanup() {
  case "$fixture" in /tmp/prepatcher-shell.*) rm -rf -- "$fixture" ;; *) return 1 ;; esac
}
trap cleanup EXIT
flat="$fixture/flat game"
split="$fixture/windows layout"
mkdir -p "$flat/mods/Test Mod/scripts" "$flat/mods/Test Mod/agent" "$split/starsector-core"
touch "$flat/starfarer.api.jar" "$flat/starfarer_obf.jar" "$split/starsector-core/starfarer.api.jar" "$split/starsector-core/starfarer_obf.jar"
[[ "$(find_game_root "$flat/mods/Test Mod")" == "$flat" ]]
[[ "$(find_game_root "$split/starsector-core")" == "$split" ]]
cp "$MOD_ROOT/StarsectorPrepatcher.sh" "$flat/mods/Test Mod/"
cp "$MOD_ROOT/scripts/common.sh" "$flat/mods/Test Mod/scripts/"
cp "$MOD_ROOT/agent/StarsectorPrepatcherAgent.jar" "$flat/mods/Test Mod/agent/"
# Real Java argument parsing of an agent path with spaces, but no game/GUI startup.
printf '%s\n' '-classpath .' '-version' > "$flat/Miko_Simple.txt"
before="$(sha256sum "$flat/Miko_Simple.txt")"
STARSECTOR_ROOT="$flat" bash "$flat/mods/Test Mod/StarsectorPrepatcher.sh" --check
STARSECTOR_ROOT="$flat" bash "$flat/mods/Test Mod/StarsectorPrepatcher.sh" > "$fixture/java-spaces.log" 2>&1
[[ "$before" == "$(sha256sum "$flat/Miko_Simple.txt")" ]]
# Player launchers need only java; isolate PATH so a developer JDK cannot hide
# an accidental javac/jar requirement in the runtime helper.
mkdir -p "$fixture/runtime/bin"
for utility in java dirname mkdir mktemp awk rm; do
  if [[ $OSTYPE == msys ]]; then
    # MSYS executable symlinks can change DLL/JRE lookup. Execute the real installed binary.
    printf '#!%s\nexec %q "$@"\n' "$BASH" "$(command -v "$utility")" > "$fixture/runtime/bin/$utility"
    chmod +x "$fixture/runtime/bin/$utility"
  else
    ln -s "$(command -v "$utility")" "$fixture/runtime/bin/$utility"
  fi
done
JAVA_HOME="$fixture/runtime" PATH="$fixture/runtime/bin" STARSECTOR_ROOT="$flat" \
  "$BASH" "$flat/mods/Test Mod/StarsectorPrepatcher.sh" > "$fixture/jre-only.log" 2>&1
# Standard Linux launcher: ./mods resolves from the flat game root, and the
# continued -classpath line is still an argument to Java, never a shell command.
java_executable="$(command -v java)"
cat > "$flat/starsector.sh" <<EOF
#!/bin/sh
"$java_executable" \\
    "-javaagent:./mods/Test Mod/agent/StarsectorPrepatcherAgent.jar" \\
    -classpath . \\
    -version
EOF
(cd "$flat" && sh ./starsector.sh > "$fixture/standard-launcher.log" 2>&1)
printf '%s\n' '-classpath .' '-javaagent:later.jar' '-version' > "$flat/Miko_Simple.txt"
if STARSECTOR_ROOT="$flat" bash "$flat/mods/Test Mod/StarsectorPrepatcher.sh" --check > "$fixture/rejected.log" 2>&1; then
  echo 'Launcher accepted an agent after its insertion point' >&2; exit 1
fi
mkdir -p "$fixture/outside"
printf '%s\n' '-classpath .' '-version' > "$flat/Miko_Simple.txt"
MSYS=winsymlinks:nativestrict ln -s "$fixture/outside" "$flat/mods/Test Mod/.build"
[[ -L "$flat/mods/Test Mod/.build" ]]
if STARSECTOR_ROOT="$flat" bash "$flat/mods/Test Mod/StarsectorPrepatcher.sh" --check > "$fixture/symlink.log" 2>&1; then
  echo 'Accepted symlinked build directory' >&2; exit 1
fi
echo 'OK shell flat/split roots, spaces, JRE-only and standard launchers, real Java argument parsing, unchanged config, agent ordering, symlink refusal'

bash "$MOD_ROOT/scripts/test-release.sh"
