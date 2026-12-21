#!/usr/bin/env bash
# Uses a finished DeadBean the way people do, to see that nothing was forgotten when it was packed.
# Usage: smoke-test.sh <command that starts DeadBean>
#   JDK=no        the Java that runs it is only a runtime, which cannot attach to other programs
#   WORKBENCH=no  do not open a window
set -euo pipefail

bean=("$@")
work=$(mktemp -d)
workbench=
finish() {
    if [[ $workbench ]]; then
        kill "$workbench" 2>/dev/null || true
        wait "$workbench" 2>/dev/null || true
    fi
    rm -rf "$work" || true
}
trap finish EXIT
cd "$work"
home=$work/home
# Programs on Windows want paths with a drive letter.
if command -v cygpath >/dev/null; then
    DEADBEAN_HOME=$(cygpath -m "$home")
else
    DEADBEAN_HOME=$home
fi
export DEADBEAN_HOME

fail() {
    echo "FAILED: $1" >&2
    exit 1
}

# expect <text> <arguments...>: the command succeeds and says this
expect() {
    local wanted=$1 output
    shift
    output=$("${bean[@]}" "$@" 2>&1) || { echo "$output" >&2; fail "deadbean $*"; }
    [[ $output == *"$wanted"* ]] || { echo "$output" >&2; fail "deadbean $* does not say '$wanted'"; }
    echo "ok: deadbean $*"
}

expect "DeadBean " --version
expect '"mcpServers"' connect --print

cat > Answer.jasm <<'END'
public class demo.Answer {
    public static int get() {
        push 41
        push 1
        iadd
        ireturn
    }
}
END
expect "Answer.class" assemble Answer.jasm
expect "42" run demo/Answer.class Answer.get
expect "class Answer" decompile demo/Answer.class Answer
cat > Answer.java <<'END'
package demo;

public class Answer {
    public static int get() {
        return java.util.Arrays.asList(1, 2, 3).size() + 40;
    }
}
END
expect "changed get" patch demo/Answer.class Answer.java -o Patched.class
expect "43" run Patched.class Answer.get
if [[ ${JDK:-yes} == yes ]]; then
    expect "" jvm list
fi
expect "hello" plugin new hello
expect "" plugin build hello --install
expect "hello" plugin list

# An agent on standard input and output.
talk() {
    {
        echo '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"smoke-test","version":"1"}}}'
        echo '{"jsonrpc":"2.0","method":"notifications/initialized"}'
        echo "$1"
    } | "${bean[@]}" mcp "${@:2}" 2>agent.log
}
answer=$(talk '{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"decompile","arguments":{"class":"Answer"}}}' demo/Answer.class)
[[ $answer == *'"serverInfo"'* && $answer == *'class Answer'* ]] || { echo "$answer" >&2; cat agent.log >&2; fail "the MCP server does not answer"; }
echo "ok: deadbean mcp"

# The window, which writes down where agents can reach it. Machines without a display have none.
if [[ ${WORKBENCH:-yes} == yes ]]; then
    "${bean[@]}" Patched.class >workbench.log 2>&1 &
    workbench=$!
    for ((i = 0; i < 120; i++)); do
        [[ -f $home/workbench.json ]] && break
        kill -0 "$workbench" 2>/dev/null || { cat workbench.log >&2; fail "the workbench ended"; }
        sleep 0.5
    done
    [[ -f $home/workbench.json ]] || { cat workbench.log "$home"/logs/*.log >&2 || true; fail "the workbench does not start"; }
    for ((i = 0; i < 30; i++)); do
        answer=$(talk '{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"list_workspaces","arguments":{}}}')
        [[ $answer == *Patched.class* ]] && break
        sleep 0.5
    done
    [[ $answer == *Patched.class* ]] || { echo "$answer" >&2; cat workbench.log "$home"/logs/*.log >&2 || true; fail "an agent does not see what is open in the workbench"; }
    echo "ok: the workbench shares its programs with agents"
fi
