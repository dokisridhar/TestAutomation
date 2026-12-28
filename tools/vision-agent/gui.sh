#!/bin/sh
# Start, stop and restart the Test Automation Assistant web page (AgentGui).
#   tools/vision-agent/gui.sh start|stop|restart|status
# Options after "start" or "restart" go to AgentGui, for example: gui.sh start --port 8766

cd "$(dirname "$0")/../.." || exit 1   # the project root: AgentGui uses paths relative to it

LOG=target/vision-agent/gui.log
SERVER='java .*vision-agent/AgentGui\.java'
AGENT='java .*vision-agent/HybridAgent\.java .*--plan'   # a run started from the page

running() { pgrep -f "$SERVER" >/dev/null; }
address() { grep -o 'http://127[^ ]*' "$LOG" 2>/dev/null | tail -1; }

start() {
    if running; then
        echo "Already running: $(address)"
        return 0
    fi
    if [ ! -d target/classes ] || [ ! -d target/lib ]; then
        echo "target/classes or target/lib is missing. Build the project first."
        return 1
    fi
    mkdir -p target/vision-agent
    : > "$LOG"
    chmod 600 "$LOG"   # it holds the page's access token
    nohup java -cp "target/classes:src/test/resources:target/lib/*" tools/vision-agent/AgentGui.java "$@" >> "$LOG" 2>&1 &
    pid=$!
    for _ in $(seq 60); do
        if [ -n "$(address)" ]; then
            echo "Started (process $pid). Open: $(address)"
            command -v open >/dev/null && open "$(address)"
            return 0
        fi
        kill -0 "$pid" 2>/dev/null || break
        sleep 0.5
    done
    echo "It did not start. Last lines of $LOG:"
    tail -15 "$LOG"
    return 1
}

stop() {
    if pgrep -f "$AGENT" >/dev/null; then
        echo "Ending the run that is in progress. Check the Forms window afterwards."
        pkill -f "$AGENT"
    fi
    if ! running; then
        echo "Not running."
        return 0
    fi
    pkill -f "$SERVER"
    for _ in $(seq 20); do
        running || { echo "Stopped."; return 0; }
        sleep 0.25
    done
    echo "It did not stop. Process: $(pgrep -f "$SERVER" | tr '\n' ' ')"
    return 1
}

action=$1
[ $# -gt 0 ] && shift
case $action in
    start)   start "$@" ;;
    stop)    stop ;;
    restart) stop && start "$@" ;;
    status)  if running; then echo "Running: $(address)"; else echo "Not running."; fi ;;
    *)       echo "usage: $0 start|stop|restart|status"; exit 2 ;;
esac
