#!/usr/bin/env bash
# Tests for the launcher's Android-free code, on the computer: javac + java, no test framework.
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 17)}"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
"$JAVA_HOME/bin/javac" --release 11 -Xlint:-options -d "$OUT" src/dev/salih/tvhome/Entry.java src/dev/salih/tvhome/NowPick.java \
    src/dev/salih/tvhome/LogStore.java test/dev/salih/tvhome/LogStoreTest.java \
    test/dev/salih/tvhome/EntryTest.java test/dev/salih/tvhome/NowPickTest.java
"$JAVA_HOME/bin/java" -cp "$OUT" dev.salih.tvhome.EntryTest
"$JAVA_HOME/bin/java" -cp "$OUT" dev.salih.tvhome.NowPickTest
"$JAVA_HOME/bin/java" -cp "$OUT" dev.salih.tvhome.LogStoreTest
