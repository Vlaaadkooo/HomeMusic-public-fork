#!/usr/bin/env bash
#
# HomeMusic - guided collection of diagnostics for the reported bugs.
#
# BEFORE YOU RUN
#   * Phone connected (USB with "USB debugging", or adb over Wi-Fi).
#   * The DEBUG build is installed (applicationId app.homemusic.selfhost.debug).
#     If it is not, install it first:
#       adb install -r android/app/build/outputs/apk/homemusic/debug/app-homemusic-debug.apk
#   * `adb devices` shows exactly one device, or you set ANDROID_SERIAL=<id>.
#   * You do NOT need to type anything in the app before starting: every scenario
#     tells you what to do and when.
#
# WHAT IT DOES
#   For each scenario it prints the steps and the expected result, clears logcat,
#   starts recording, waits while you reproduce the bug, stops on Enter, saves the
#   logs and the safe app files, then asks whether what you saw matched the
#   expected result. The expected result describes CORRECT behaviour - on the
#   current build it may well not match, and "n" plus a comment is exactly the
#   useful answer.
#
# OUTPUT
#   /tmp/opencode/homemusic-logs-<date>/<scenario>/  (logcat, dumpsys, app files)
#   /tmp/opencode/homemusic-logs-<date>.tgz          (everything packed)
#   Nothing from shared_prefs is copied: it holds tokens and passwords.
#
# USAGE
#   scripts/collect-homemusic-logs.sh                 # interactive menu
#   scripts/collect-homemusic-logs.sh --snapshot     # dump the current state only
#   HOMEMUSIC_PACKAGE=... ANDROID_SERIAL=... scripts/collect-homemusic-logs.sh
#
set -u

PKG="${HOMEMUSIC_PACKAGE:-app.homemusic.selfhost.debug}"
ADB="${ADB:-adb}"
MODE="${1:-menu}"
STAMP="$(date +%Y%m%d-%H%M%S)"
OUT="${OUT:-/tmp/opencode/homemusic-logs-$STAMP}"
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
        say "adb not found. Install Android platform-tools or set ADB=/path/to/adb"
        exit 1
    fi
    local devices
    devices="$("$ADB" devices | awk 'NR>1 && $2=="device" {print $1}')"
    if [ -z "$devices" ]; then
        say "Нет подключённого устройства."
        say "Подключите телефон, включите «Отладка по USB» и подтвердите ключ на экране."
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
        say "Пакет $PKG не установлен на устройстве."
        say "Установите debug-сборку или задайте HOMEMUSIC_PACKAGE=<applicationId>."
        say "  adb install -r android/app/build/outputs/apk/homemusic/debug/app-homemusic-debug.apk"
        exit 1
    fi
    say "Устройство: $("$ADB" shell getprop ro.product.model | tr -d '\r')"
    say "Пакет:      $PKG"
    if ! "$ADB" shell run-as "$PKG" true >/dev/null 2>&1; then
        say ""
        say "ВНИМАНИЕ: run-as недоступен - сборка не debuggable. Логи и dumpsys соберутся,"
        say "          но внутренние файлы приложения (метки, outbox, кэши) - нет."
    fi
}

read_enter() {
    # returns 1 on EOF (Ctrl-D), so a non-interactive run cannot hang
    read -r _ || return 1
}

start_capture() { # $1 = log file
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
    for f in homemusic_dislike_marks.json homemusic_dislike_rows.json \
             homemusic_play_events.json homemusic_liked_songs.json; do
        "$ADB" exec-out run-as "$PKG" cat "files/$f" > "$dir/$f" 2>/dev/null || rm -f "$dir/$f"
    done
    "$ADB" exec-out run-as "$PKG" sh -c \
        'for f in files/homemusic_favorites_*.json; do echo "### $f"; cat "$f"; echo; done' \
        > "$dir/favorites.txt" 2>/dev/null || true
    "$ADB" shell getprop ro.product.model > "$dir/device.txt" 2>&1
    "$ADB" shell getprop ro.build.version.release >> "$dir/device.txt" 2>&1
    "$ADB" shell dumpsys package "$PKG" 2>/dev/null | grep -E 'versionName|versionCode' >> "$dir/device.txt" 2>&1
}

ask_verdict() { # $1 = directory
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

run_scenario() { # $1 id, $2 title, $3 steps, $4 expected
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
    say "Записано в $dir/verdict.txt"
}

scenario_dislike() {
    run_scenario "dislike-state" "👎 и ♥ - лишние треки и зависшее состояние" \
"1. Откройте «Микс дня» или плейлист с 3+ треками, один из которых скачан.
2. Включите «Оффлайн режим» в настройках (или доведите до недоступности сервера).
3. Поставьте 👎 треку A, перелистните на B, затем на C, вернитесь на A.
4. Поставьте ♥ треку B, перелистните на C и обратно.
5. Повторите шаги 3-4 в онлайне." \
"👎 горит только у того трека, которому он поставлен; ♥ - только у лайкнутого.
После перелистывания кнопки показывают состояние НОВОГО трека, не предыдущего.
Поведение одинаково в онлайне и оффлайне, без «зависаний»."
}

scenario_list() {
    run_scenario "dislikes-list" "«Не нравятся» - список пуст или неполный" \
"1. Убедитесь, что на сервере есть хотя бы один дизлайк (поставьте его с другого
   устройства или в веб-Хабе).
2. Откройте «Не нравятся» в онлайне: запомните, что показано.
3. Включите «Оффлайн режим» и откройте «Не нравятся» снова.
4. Снимите 👎 с одной строки, откройте экран заново." \
"Список одинаков в онлайне и оффлайне, строки с названием и исполнителем.
Снятая метка исчезает и не возвращается после перезапуска.
Список не выглядит как очередь отправки (в оффлайне может добавиться
пометка «ждёт отправки», но серверные строки остаются)."
}

scenario_download() {
    run_scenario "download-errors" "Ошибки загрузки - какой трек и почему" \
"1. Запустите загрузку микса/плейлиста (меню трека или страница плейлиста).
2. Сделайте так, чтобы один трек упал: отключите сеть на середине или
   скачайте плейлист с треком, удалённым с сервера.
3. Дождитесь уведомления «Загрузка завершена... ошибок: N».
4. Откройте уведомление / экран загрузок." \
"В уведомлении указано, какой трек не скачался.
Есть экран со списком ошибок: трек, причина, «Повторить», «Поделиться логом».
Ничего не теряется после перезапуска приложения."
}

scenario_playback() {
    run_scenario "playback-local" "Воспроизведение скачанного трека" \
"1. Включите скачанный трек (значок загрузки у него зелёный).
2. Не останавливая воспроизведение, сделайте сервер недоступным:
   остановите Navidrome/Hub или включите «Оффлайн режим».
3. Переключите на другой скачанный трек, потом на третий.
4. Повторите шаг 3 в онлайне и сравните." \
"Скачанный трек играет сразу с локального файла в любом состоянии сети,
без зависания на 0:12 и без буферизации с сервера.
Переключение не «зависает» на потоковой попытке."
}

show_menu() {
    while true; do
        rule
        say "Выберите сценарий:"
        say "  1) 👎 и ♥ - лишние треки и зависшее состояние"
        say "  2) «Не нравятся» - список пуст или неполный"
        say "  3) Ошибки загрузки - какой трек и почему"
        say "  4) Воспроизведение скачанного трека"
        say "  a) все сценарии по порядку"
        say "  q) завершить и упаковать"
        printf '> '
        read -r choice || break
        case "$choice" in
            1) scenario_dislike ;;
            2) scenario_list ;;
            3) scenario_download ;;
            4) scenario_playback ;;
            a) scenario_dislike; scenario_list; scenario_download; scenario_playback ;;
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

snapshot() {
    local dir="$OUT/snapshot"
    mkdir -p "$dir"
    say "Снимаю текущее состояние..."
    "$ADB" logcat -d -v threadtime > "$dir/logcat.txt" 2>&1
    collect_state "$dir"
    say "Сохранено: $dir"
}

require_device
mkdir -p "$OUT"
say ""
say "Данные этой сессии: $OUT"

if [ "$MODE" = "--snapshot" ]; then
    snapshot
    finish
    exit 0
fi

rule
say "Проверьте до начала:"
say "  * телефон подключён, adb его видит;"
say "  * установлена debug-сборка $PKG;"
say "  * вы знаете, какой баг воспроизводите."
say ""
say "Нажмите Enter, чтобы перейти к меню (Ctrl-D - выйти):"
read_enter || { say "Выход."; exit 0; }

show_menu
finish
