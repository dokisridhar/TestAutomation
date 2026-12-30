#!/bin/sh
# Run a task with nobody at the keyboard. A question ends the run instead of waiting for an answer.
#
#   run-unattended.sh forms [--pid N | --responsibility NAME --menu "A > B" | --function NAME] [--model M]
#                           [--yes-save] [--no-save] [--no-approve] [--dry-run] [--plan] <task file>
#   run-unattended.sh web   [--model M] <plan.json>
#
# Without --pid a new Forms client is opened, and it is left open afterwards.
# Nothing is saved without --yes-save. With it, the task also approves unless --no-approve is given.
#
# Exit code: 0 done, 1 failed, 2 stopped, 3 approval not confirmed (check Forms before running again),
#            4 the machine is not ready (nothing was run), 64 wrong usage.
# Needs a logged-in, unlocked macOS desktop that nobody else is using. The sign-in comes from the usual
# configuration (APP_EBS_BASE_URL, APP_EBS_USERNAME, APP_EBS_PASSWORD or config.local.properties).

usage() { sed -n '2,13s/^# \{0,1\}//p' "$0" >&2; exit 64; }
not_ready() { echo "NOT READY: $*" >&2; exit 4; }

kind=$1
[ "$kind" = forms ] || [ "$kind" = web ] || usage
shift
start_dir=$(pwd)
cd "$(dirname "$0")/../.." || exit 4   # the project root: the agents use paths relative to it

pid= responsibility= menu= function_name= model= flags= file=
while [ $# -gt 0 ]; do
    case $1 in
        --pid|--responsibility|--menu|--function|--model)
            [ $# -ge 2 ] || usage
            case $1 in
                --pid) pid=$2 ;;
                --responsibility) responsibility=$2 ;;
                --menu) menu=$2 ;;
                --function) function_name=$2 ;;
                --model) model=$2 ;;
            esac
            shift 2 ;;
        --yes-save|--no-save|--no-approve|--dry-run|--plan) flags="$flags $1"; shift ;;
        -*) usage ;;
        *) [ -z "$file" ] || usage; file=$1; shift ;;
    esac
done
[ -n "$file" ] || usage
case $file in /*) ;; *) file=$start_dir/$file ;; esac
[ -r "$file" ] || not_ready "cannot read $file"
[ -d target/classes ] && [ -d target/lib ] || not_ready "target/classes or target/lib is missing. Build the project first."
CP="target/classes:src/test/resources:target/lib/*"
# One job at a time: they share the mouse, the keyboard and the browser.
pgrep -f 'java .*tools/assistant/(HybridAgent|WebTask|OpenForms)\.java' >/dev/null && not_ready "another run is going"
if command -v caffeinate >/dev/null; then caffeinate -dimsu -w $$ & fi   # no sleep while this runs

if [ "$kind" = web ]; then
    # A model is only asked when a step fails, so it is not required here.
    java -cp "$CP" tools/assistant/WebTask.java ${model:+--model "$model"} "$file" </dev/null
    exit $?
fi

ioreg -n Root -d1 -a | grep -q CGSSessionScreenIsLocked && not_ready "the screen is locked"
curl -s -m 5 -o /dev/null http://localhost:11434/api/tags || not_ready "Ollama is not answering on localhost:11434"

if [ -z "$pid" ]; then
    opened=$(mktemp) || exit 4
    trap 'rm -f "$opened"' EXIT
    # tee keeps the output visible while it is kept for the process id.
    java -cp "$CP" tools/assistant/OpenForms.java ${responsibility:+--responsibility "$responsibility"} \
        ${menu:+--menu "$menu"} ${function_name:+--function "$function_name"} ${model:+--model "$model"} </dev/null | tee "$opened"
    pid=$(sed -n 's/^FORMS_PID //p' "$opened" | tail -1)
    [ -n "$pid" ] || { echo "Forms did not open. Nothing was run." >&2; exit 1; }
fi

# $flags holds only the fixed words matched above, so it is left unquoted.
java -cp "$CP" tools/assistant/HybridAgent.java --pid "$pid" --unattended ${model:+--model "$model"} $flags "$file" </dev/null
