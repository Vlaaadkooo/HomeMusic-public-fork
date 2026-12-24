#!/usr/bin/env bash
#
# Compares two runs of collect-homemusic-logs.sh - typically "before the fix" and
# "after the fix" - and prints, per scenario:
#   * the verdict you recorded (matched y/n + your comment),
#   * how many error/warning lines the app log had before and after.
#
# BEFORE YOU RUN
#   * have two archives produced by collect-homemusic-logs.sh, e.g.
#       /tmp/opencode/homemusic-logs-20261223-1100.tgz   (до)
#       /tmp/opencode/homemusic-logs-20261223-1500.tgz   (после)
#   * run the same scenarios in both runs, otherwise there is nothing to compare.
#
# USAGE
#   scripts/compare-homemusic-runs.sh <before.tgz> <after.tgz>
#
set -u

BEFORE="${1:-}"
AFTER="${2:-}"

say() { printf '%s\n' "$*"; }

if [ -z "$BEFORE" ] || [ -z "$AFTER" ]; then
    say "Usage: $0 <before.tgz> <after.tgz>"
    exit 1
fi
for f in "$BEFORE" "$AFTER"; do
    [ -f "$f" ] || { say "Нет файла: $f"; exit 1; }
done

TMP="$(mktemp -d "${TMPDIR:-/tmp}/hm-compare-XXXXXX")"
trap 'rm -rf "$TMP"' EXIT

mkdir -p "$TMP/before" "$TMP/after"
tar xzf "$BEFORE" -C "$TMP/before"
tar xzf "$AFTER" -C "$TMP/after"

find_root() { # the archive holds one top directory
    find "$1" -mindepth 1 -maxdepth 1 -type d | head -n 1
}
B="$(find_root "$TMP/before")"
A="$(find_root "$TMP/after")"
if [ -z "$B" ] || [ -z "$A" ]; then
    say "Не удалось найти каталог внутри архива."
    exit 1
fi

error_lines() { # $1 = scenario dir
    local log="$1/logcat.txt"
    [ -f "$log" ] || { echo 0; return; }
    grep -cE '(^|[^A-Za-z])(E/|W/|Exception|FAILED|failed)' "$log" 2>/dev/null || true
}

say "До:    $B"
say "После: $A"

for dir in "$B"/*/; do
    name="$(basename "$dir")"
    [ -d "$A/$name" ] || continue
    say ""
    say "=== $name ==="
    if [ -f "$dir/verdict.txt" ] || [ -f "$A/$name/verdict.txt" ]; then
        say "--- вердикт до ---"
        cat "$dir/verdict.txt" 2>/dev/null || say "(нет)"
        say "--- вердикт после ---"
        cat "$A/$name/verdict.txt" 2>/dev/null || say "(нет)"
    fi
    say "Строк с ошибками/предупреждениями: до=$(error_lines "$dir") после=$(error_lines "$A/$name")"
done

say ""
say "Файлы сохранены на время работы: $TMP (удалятся при выходе)."
