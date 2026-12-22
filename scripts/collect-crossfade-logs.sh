#!/usr/bin/env bash
# Interactive collector for the HomeMusic crossfade device checklist.
#
# Builds/installs the homemusic debug APK if you want, records logcat while you
# walk through the steps, and at the end writes a filtered file you can paste
# back into the chat.
#
# Usage:
#   scripts/collect-crossfade-logs.sh
#   OUT_DIR=/some/dir scripts/collect-crossfade-logs.sh
#   ADB=/path/to/adb scripts/collect-crossfade-logs.sh
#
# At every prompt:
#   Enter        -> "I am ready / I did it"
#   s + Enter    -> skip the step (or the whole build/install question)
#
# Stop at any time with Ctrl+C: the log file written so far is kept.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_DIR="$ROOT/android"
APK="$ANDROID_DIR/app/build/outputs/apk/homemusic/debug/app-homemusic-debug.apk"

OUT_DIR="${OUT_DIR:-/tmp/opencode/crossfade}"
STAMP="$(date +%Y%m%d-%H%M%S)"
LOG="$OUT_DIR/crossfade-$STAMP.log"
KEY="$OUT_DIR/crossfade-$STAMP.keylines.log"
NOTES="$OUT_DIR/crossfade-$STAMP.notes.txt"
SUMMARY="$OUT_DIR/crossfade-$STAMP.summary.txt"

ADB=("${ADB:-adb}")
LOGCAT_PID=""
STEP=0
OK=0
BAD=0
SKIPPED=0

say()  { printf '%s\n' "$*"; }
hr()   { printf '\n%s\n' "==================================================================="; }

mark() {
    local msg="STEP $STEP: $*"
    "${ADB[@]}" shell log -p d -t CrossfadeTest "$msg" >/dev/null 2>&1 || true
    printf '[%s] %s\n' "$(date +%H:%M:%S)" "$msg" >>"$NOTES" 2>/dev/null || true
}

start_logcat() {
    mkdir -p "$OUT_DIR"
    : >"$LOG"
    : >"$NOTES"
    "${ADB[@]}" logcat -c >/dev/null 2>&1 || true

    # Same tags the checklist greps for; AndroidRuntime keeps crash stacks.
    "${ADB[@]}" logcat -v time \
        '*:S' 'BaseMediaService:D' 'RGAudioProcessor:D' 'CrossfadeAudio:D' \
        'CrossfadeTest:D' 'AndroidRuntime:E' >"$LOG" 2>&1 &
    LOGCAT_PID=$!
    say "Логи пишутся в: $LOG"
}

stop_logcat() {
    if [[ -n "$LOGCAT_PID" ]]; then
        kill "$LOGCAT_PID" 2>/dev/null || true
        wait "$LOGCAT_PID" 2>/dev/null || true
        LOGCAT_PID=""
        sleep 0.3
    fi
}
trap stop_logcat EXIT
trap 'say ""; say "Прервано, лог сохранён."; exit 130' INT TERM

pick_device() {
    local -a devices=()
    mapfile -t devices < <("${ADB[@]}" devices | awk 'NR>1 && $2=="device" {print $1}')
    if (( ${#devices[@]} == 0 )); then
        say "Телефон не найден. Подключите USB, включите отладку и запустите скрипт снова."
        say "(Собрать APK без телефона можно, но логи снять не с чего.)"
        exit 1
    elif (( ${#devices[@]} > 1 )); then
        say "Найдено несколько устройств:"
        printf '  %s\n' "${devices[@]}"
        local serial
        read -r -p "Введите serial нужного: " serial
        ADB+=(-s "$serial")
    fi
    say "Устройство: $("${ADB[@]}" get-serialno)"
}

maybe_build() {
    local a
    read -r -p "Собрать debug APK сейчас? [y/N] " a
    [[ "${a:-}" =~ ^[yY] ]] || return 0
    export JAVA_HOME="$ROOT/.jdk"
    export GRADLE_USER_HOME="$ROOT/.gradle-home"
    export ANDROID_HOME="$ROOT/.android-sdk"
    export PATH="$JAVA_HOME/bin:$PATH"
    ( cd "$ANDROID_DIR" && ./gradlew assembleHomemusicDebug --console=plain ) || {
        say "Сборка упала, дальше не идём."
        exit 1
    }
}

maybe_install() {
    local a
    if [[ ! -f "$APK" ]]; then
        say "APK не найден: $APK"
        return 0
    fi
    say "APK: $APK"
    read -r -p "Установить его на телефон? [y/N] " a
    [[ "${a:-}" =~ ^[yY] ]] || return 0
    "${ADB[@]}" install -r "$APK" || {
        say "Установка не удалась (приложение debug ставится рядом с обычным)."
        exit 1
    }
}

wait_enter() {
    read -r -p "    Enter, когда сделали: " _
}

# step <title> <setup> <expectation> <line> [WAIT <line> ...]
# A literal WAIT argument inserts an "Enter when done" pause.
step() {
    local title="$1" setup="$2" expect="$3"
    shift 3
    STEP=$((STEP + 1))
    hr
    say "ШАГ $STEP. $title"
    say "Подготовка: $setup"
    say "Ожидание:  $expect"
    mark "$title"

    local a
    read -r -p "Enter, когда готовы (s - пропустить шаг): " a
    if [[ "${a:-}" =~ ^[sS]$ ]]; then
        say "Шаг $STEP пропущен."
        SKIPPED=$((SKIPPED + 1))
        printf 'STEP %-2s SKIP  %s\n' "$STEP" "$title" >>"$SUMMARY"
        return 0
    fi

    local arg
    for arg in "$@"; do
        if [[ "$arg" == WAIT ]]; then
            wait_enter
        else
            say ""
            say ">>> $arg"
            mark "$arg"
        fi
    done

    local verdict comment
    read -r -p "Шаг $STEP сработал? [y/n] " verdict
    read -r -p "Комментарий (Enter - без комментария): " comment
    if [[ "${verdict:-}" =~ ^[yY] ]]; then
        OK=$((OK + 1))
        printf 'STEP %-2s OK    %s | %s\n' "$STEP" "$title" "$comment" >>"$SUMMARY"
    else
        BAD=$((BAD + 1))
        printf 'STEP %-2s FAIL  %s | %s\n' "$STEP" "$title" "$comment" >>"$SUMMARY"
    fi
}

finish_all() {
    stop_logcat
    grep -E 'crossfade|equalizer|onAudioSessionIdChanged|go/no-go|ramp (start|end)|cancelled|handoff' \
        "$LOG" >"$KEY" 2>/dev/null || true
    "${ADB[@]}" shell dumpsys media_session >"$OUT_DIR/media_session-$STAMP.txt" 2>/dev/null || true

    hr
    say "Готово. Итог: OK=$OK FAIL=$BAD SKIP=$SKIPPED"
    say "Полный лог:       $LOG"
    say "Ключевые строки:  $KEY"
    say "Сводка шагов:     $SUMMARY"
    say "Заметки:          $NOTES"
    say ""
    say "Пришлите в чат ключевые строки (или весь лог, если он небольшой):"
    say "  cat $KEY"
}

# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------
say "HomeMusic: сбор логов кроссфейда"
say "Настройки перед прогоном: Плавные переходы вкл, Наложение треков вкл,"
say "длительность 4 с, ReplayGain выкл, эквалайзер выкл, скорость 1x, таймер сна выкл."

maybe_build

if ! command -v "${ADB[0]}" >/dev/null 2>&1; then
    say "adb не найден - APK собран, но логи снять не с чего."
    exit 0
fi

pick_device
maybe_install
start_logcat

step "Два перехода подряд (главное)" \
    "Очередь из 4+ обычных треков, ничего не нажимать." \
    "Оба стыка с наложением, без резкого обрыва." \
    "Выберите трек A и запустите воспроизведение." WAIT \
    "Дождитесь первого стыка A->B и нажмите Enter после него." WAIT \
    "Дождитесь второго стыка B->C, не нажимая ничего, и нажмите Enter." WAIT

step "Дубль трека в очереди" \
    "Один и тот же трек стоит в очереди два раза подряд." \
    "Второе вхождение играет целиком, primary уходит на него." \
    "Доиграйте до стыка и нажмите Enter после него." WAIT

step "Короткая интерлюдия" \
    "Следующий трек короче 4 секунд." \
    "Наложение не армится, либо tail ENDED уходит в промоушен; без провала в тишину." \
    "Доиграйте до стыка и нажмите Enter после него." WAIT

step "Skip во время промоушена" \
    "Играет трек, до конца ~5 секунд." \
    "Отмена промоушена, переход на выбранный трек, без возврата назад." \
    "Дождитесь начала стыка (наложения)." WAIT \
    "В течение 1-2 секунд после стыка нажмите next." WAIT

step "Skip/seek во время fade" \
    "Играет трек, идёт наложение." \
    "Отмена, громкость восстановлена, без провала звука." \
    "Во время наложения нажмите next (или потяните полосу)." WAIT

step "Пауза во время fade" \
    "Играет трек, идёт наложение." \
    "Отмена, tail освобождён; после play звук продолжается с места." \
    "Во время наложения нажмите паузу." WAIT \
    "Нажмите play и нажмите Enter." WAIT

step "Пауза-буферизация (если можно)" \
    "Слабая сеть или авиарежим на пару секунд во время наложения." \
    "Фейд НЕ отменяется, если вы не нажимали паузу." \
    "Выключите сеть на пару секунд во время наложения, затем верните." WAIT \
    "Если фейд отменился без нажатия паузы - отметьте FAIL." WAIT

step "Скорость" \
    "Играет трек, идёт наложение." \
    "Смена скорости во время фейда отменяет его; в диапазоне 0.25-2.0 фейд идёт." \
    "Во время наложения смените скорость (0.5x или 1.5x)." WAIT

step "Repeat и shuffle" \
    "Играет трек, идёт наложение." \
    "Переключение режима отменяет фейд; repeat-one в покое даёт петлю с наложением." \
    "Во время наложения переключите repeat, затем shuffle." WAIT

step "Правка очереди" \
    "Играет трек, идёт наложение." \
    "Удаление/замена следующего отменяет фейд; seek не уходит в чужой/текущий item." \
    "Во время наложения удалите следующий трек (или переставьте очередь)." WAIT

step "Ручной seek во время промоушена" \
    "Играет трек, только что произошёл стык (фаза PROMOTING)." \
    "Обычный seek отменяет; handoff-seek не отменяет." \
    "В течение 1-2 секунд после стыка перемотайте вручную." WAIT

step "Таймер сна" \
    "Кроссфейд включён. Сначала таймер на 1-2 минуты, потом отдельно «после трека»." \
    "Пока таймер активен, новые ARMING не появляются; при истечении - отмена и затухание таймера." \
    "Включите таймер на 1-2 минуты во время воспроизведения и дождитесь истечения." WAIT \
    "Затем включите «после трека» и дайте треку закончиться." WAIT

step "Эквалайзер" \
    "Открыт экран эквалайзера, играет трек." \
    "Изменения полос применяются к основной и tail-сессии; после смены типа EQ tail снова привязан." \
    "Во время наложения подвигайте полосы и смените тип эквалайзера в настройках." WAIT

step "Bluetooth и маршрут" \
    "Подключены BT-наушники или колонка." \
    "Новые session id подхвачены обеими сессиями; при Cast/UPnP нет двойного звука." \
    "Во время наложения отключите/подключите BT (или смените маршрут Cast/UPnP, если есть)." WAIT

step "Последний трек и радио" \
    "Очередь из одного трека; отдельно радио-станция." \
    "tail не создаётся, ARMING нет, по окончании - остановка." \
    "Включите последний трек очереди и дайте ему доиграть." WAIT \
    "Включите радио и нажмите Enter." WAIT

step "Фон/экран выключен, 10+ треков (долго)" \
    "Очередь из 10+ треков, экран можно выключить." \
    "Каждый стык с фейдом, тикер не засыпает." \
    "Оставьте играть и вернитесь, когда пройдёт несколько стыков." WAIT

finish_all
