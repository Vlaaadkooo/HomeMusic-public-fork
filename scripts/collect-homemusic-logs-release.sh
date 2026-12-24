#!/usr/bin/env bash
#
# HomeMusic - сбор диагностики для РЕЛИЗНОЙ сборки (без run-as).
# Не требует debuggable-пакета. Собирает logcat, dumpsys, версию, уведомления,
# состояние медиасессии/сети и доступные внешние файлы приложения.
# Внутренние БД/кэши Media3 (app-private) релиз не отдаёт - это ограничение Android.
#
# Использование:
#   scripts/collect-homemusic-logs-release.sh                # меню
#   scripts/collect-homemusic-logs-release.sh --snapshot     # только текущее состояние
#   HOMEMUSIC_PACKAGE=app.homemusic.selfhost ANDROID_SERIAL=... scripts/collect-homemusic-logs-release.sh
#
set -u

PKG="${HOMEMUSIC_PACKAGE:-app.homemusic.selfhost}"
ADB="${ADB:-adb}"
MODE="${1:-menu}"
STAMP="$(date +%Y%m%d-%H%M%S)"
OUT="${OUT:-/tmp/opencode/homemusic-logs-rel-$STAMP}"
LOG_PID=""

say() { printf '%s\n' "$*"; }
rule() { printf '\n%s\n' '------------------------------------------------------------'; }

cleanup() {
    if [ -n "$LOG_PID" ]; then
        kill "$LOG_PID" 2>/dev/null
        wait "$LOG_PID" 2>/dev/null
        LOG_PID=""
    fi
}
trap cleanup EXIT INT TERM

require_device() {
    if ! command -v "$ADB" >/dev/null 2>&1; then
        say "adb не найден. Установите platform-tools или задайте ADB=/path/to/adb"
        exit 1
    fi
    local devices
    devices="$("$ADB" devices | awk 'NR>1 && $2=="device" {print $1}')"
    if [ -z "$devices" ]; then
        say "Нет подключённого устройства."
        "$ADB" devices
        exit 1
    fi
    if [ -z "${ANDROID_SERIAL:-}" ] && [ "$(printf '%s\n' "$devices" | wc -l)" -gt 1 ]; then
        say "Подключено несколько устройств:"
        printf '%s\n' "$devices"
        say "Задайте нужное: ANDROID_SERIAL=<id> $0"
        exit 1
    fi
    if ! "$ADB" shell pm path "$PKG" 2>/dev/null | grep -q package; then
        say "Пакет $PKG не установлен."
        say "Задайте HOMEMUSIC_PACKAGE=<applicationId>, если пакет другой."
        exit 1
    fi
    say "Устройство: $("$ADB" shell getprop ro.product.model | tr -d '\r')"
    say "Пакет:      $PKG"
    if "$ADB" shell run-as "$PKG" true >/dev/null 2>&1; then
        say "run-as: ДОСТУПЕН (сборка debuggable?)"
    else
        say "run-as: недоступен (ожидаемо для релиза) - внутренние файлы не соберём."
    fi
}

read_enter() {
    read -r _ || return 1
}

start_capture() {
    "$ADB" logcat -c 2>/dev/null
    "$ADB" logcat -v threadtime > "$1" 2>&1 &
    LOG_PID=$!
    sleep 1
}

stop_capture() {
    if [ -n "$LOG_PID" ]; then
        sleep 1
        kill "$LOG_PID" 2>/dev/null
        wait "$LOG_PID" 2>/dev/null
        LOG_PID=""
    fi
}

collect_state() { # $1 = directory
    local dir="$1"
    mkdir -p "$dir"
    "$ADB" shell dumpsys media_session > "$dir/media_session.txt" 2>&1
    "$ADB" shell dumpsys activity services "$PKG" > "$dir/services.txt" 2>&1
    "$ADB" shell dumpsys connectivity > "$dir/connectivity.txt" 2>&1
    "$ADB" shell dumpsys notification --noredact > "$dir/notifications.txt" 2>&1 || true
    "$ADB" shell getprop ro.product.model > "$dir/device.txt" 2>&1
    "$ADB" shell getprop ro.build.version.release >> "$dir/device.txt" 2>&1
    "$ADB" shell dumpsys package "$PKG" 2>/dev/null | grep -E 'versionName|versionCode|firstInstallTime|lastUpdateTime' >> "$dir/device.txt" 2>&1
    # Внешние файлы приложения (доступны без root). Внутренний кэш Media3 здесь не будет.
    local ext
    ext="$("$ADB" shell "ls -d /sdcard/Android/data/$PKG/files 2>/dev/null" | tr -d '\r')"
    if [ -n "$ext" ]; then
        "$ADB" shell "ls -lR '$ext' 2>/dev/null" > "$dir/external_files.txt" 2>&1 || true
    fi
    # Попытка вытащить внутренние файлы, только если run-as доступен (debug);
    # для релиза эта ветка пропускается.
    if "$ADB" shell run-as "$PKG" true >/dev/null 2>&1; then
        for f in homemusic_dislike_marks.json homemusic_dislike_rows.json \
                 homemusic_play_events.json homemusic_liked_songs.json; do
            "$ADB" exec-out run-as "$PKG" cat "files/$f" > "$dir/$f" 2>/dev/null || rm -f "$dir/$f"
        done
    fi
}

ask_verdict() {
    local dir="$1" answer note
    printf 'Совпало с ожидаемым? [y/n]: '
    read -r answer || answer="?"
    printf 'Комментарий (что видели; пусто - пропустить): '
    read -r note || note=""
    {
        echo "matched=${answer:-?}"
        echo "note=${note:-}"
        echo "time=$(date -Is)"
    } > "$dir/verdict.txt"
}

run_scenario() {
    local id="$1" title="$2" steps="$3" expected="$4"
    local dir="$OUT/$id"
    rule
    say "Сценарий: $title"
    say ""
    say "Что нужно сделать:"
    printf '%s\n' "$steps"
    say ""
    say "Ожидаемый результат (правильное поведение):"
    printf '%s\n' "$expected"
    say ""
    say "Сейчас лог будет очищен и начнётся запись."
    say "Нажмите Enter, чтобы начать (Ctrl-D - выйти):"
    read_enter || { say "Выход."; exit 0; }
    mkdir -p "$dir"
    start_capture "$dir/logcat.txt"
    say ""
    say ">>> Идёт запись. Повторите сценарий на телефоне."
    say ">>> Когда закончите, нажмите Enter здесь (телефон не отключайте):"
    read_enter || true
    stop_capture
    collect_state "$dir"
    say ""
    say "Данные сохранены: $dir"
    ask_verdict "$dir"
}

scenario_stale_download() {
    run_scenario "stale-stream-download" "Старая версия трека в «Миксе дня» и неудачная загрузка" \
"1. Откройте «Микс дня», дождитесь, пока список загрузится.
2. Включите трек «Капкан» (Katanacss • Inspace) и дайте ему поиграть 10-15 сек.
3. Не останавливая, запустите загрузку всего микса (или только этого трека).
4. Дождитесь уведомления «Загрузка завершена...» / «Не удалось загрузить N трек».
5. Откройте экран загрузок, посмотрите, есть ли зелёный значок у трека.
6. Повторите шаги 2-5 ещё раз, чтобы увидеть, меняется ли результат." \
"Трек играет актуальную (без цензуры) версию, а не старую.
Загрузка завершается без ошибок, трек получает зелёный значок.
При повторе не появляется «Не удалось загрузить 1 трек»."
}

scenario_snapshot() {
    local dir="$OUT/snapshot"
    mkdir -p "$dir"
    say "Снимаю текущее состояние (без записи сценария)..."
    "$ADB" logcat -d -v threadtime > "$dir/logcat.txt" 2>&1
    collect_state "$dir"
    say "Сохранено: $dir"
}

show_menu() {
    while true; do
        rule
        say "Выберите сценарий:"
        say "  1) Старая версия трека и неудачная загрузка (наш баг)"
        say "  s) Снимок текущего состояния"
        say "  q) Завершить и упаковать"
        printf '> '
        read -r choice || break
        case "$choice" in
            1) scenario_stale_download ;;
            s|S) scenario_snapshot ;;
            q) break ;;
            *) say "Нет такого пункта." ;;
        esac
    done
}

finish() {
    if [ -d "$OUT" ]; then
        tar czf "$OUT.tgz" -C "$(dirname "$OUT")" "$(basename "$OUT")"
        say ""
        say "Архив: $OUT.tgz"
        say "Перед отправкой откройте его: в логах могут быть адреса серверов и названия треков"
        say "(пароли и токены туда не попадают)."
    fi
}

require_device
if [ "$MODE" = "--snapshot" ]; then
    scenario_snapshot
    finish
    exit 0
fi
show_menu
finish
