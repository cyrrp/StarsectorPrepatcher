#!/usr/bin/env bash
# Read raw class entries in the exact ScriptStore JAR order. No game or mod classes are initialized.
set -euo pipefail
game=$(realpath "${1:?Pass the RC10 mod pack directory}")
run=$(realpath "${2:?Pass a pack run directory containing loaded-mods.tsv}")
tests=$(cd "$(dirname "$0")" && pwd)
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
cd "$tmp"
jdk="$game/jdk-28+13-linux/bin"
# Same parent class path as the staged Linux launcher, without the renderer or any mod JAR.
cp=$(python3 -B - "$game" <<'PY'
from pathlib import Path
import re, sys
game = Path(sys.argv[1])
jars = re.findall(r'^CLASSPATH\+?=":?([^"]+\.jar)"', (game / "Starsector-Linux.sh").read_text(), re.MULTILINE)
print(":".join(str((game / "starsector-core" / jar).resolve(strict=True)) for jar in jars
               if Path(jar).name not in {"fr-linux.jar", "fr.jar", "fr-resource-cache-agent.jar"}))
PY
)
"$jdk/javac" -Xlint:all -Werror -proc:none -d classes \
    "$tests"/../../../../source/headless/com/starsector/prepatcher/headless/core/{StartupDevice,PluginOrder,ScriptHierarchy}.java \
    "$tests"/../../src/{RunPhase,Monitor,ResourceOrder}.java \
    "$tests"/{PackCheck,MonitorCheck}.java
"$jdk/java" -Djava.awt.headless=true -Xverify:all -XX:ActiveProcessorCount=2 -Xmx768m -cp "classes:$cp" \
    PackCheck "$game/mods" "$run" "$(realpath "$tests/../../../..")"
