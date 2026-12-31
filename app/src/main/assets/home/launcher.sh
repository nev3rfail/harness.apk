#!/system/bin/sh
#
# Do not edit: the app rewrites this file on every install. Put anything of your
# own in launcher.local.sh beside it, which is sourced below and which nothing
# here writes.
#
# What the agent needs from the platform. Paths arrive as HARNESS_ variables, so
# one copy serves every channel.

export HOME="$HARNESS_HOME"
export TMPDIR="$HARNESS_TMP"

# Android resolves names through netd, so a program carrying its own resolver
# finds no /etc/resolv.conf. The tracer redirects /etc here, and the app fills it.
export SYSCALL_SHIM_ETC="$HARNESS_ETC"

# The agent cannot open a browser, so a login is a URL it prints and someone
# taps. It draws one only for a terminal it believes does hyperlinks; this one does.
export FORCE_HYPERLINK=1

# Toybox: what there is to run without a userland.
export SHELL=/system/bin/sh

# A `claude` on PATH starts Claude Code through the script that knows how, for
# a shell, a script or another program. ~/.local/bin is where Claude Code's
# installer keeps the binary, which cannot be executed directly here, so it
# comes after ~/bin: the installer's checks find it on PATH and `claude` still
# resolves to the script.
mkdir -p "$HARNESS_HOME/bin"
ln -sfn "$HARNESS_HOME/agents/claude.sh" "$HARNESS_HOME/bin/claude"
export PATH="$HARNESS_HOME/bin:$HARNESS_HOME/.local/bin:$PATH"

if [ -x "$HARNESS_PREFIX/bin/bash" ]; then
    export PREFIX="$HARNESS_PREFIX"
    export TERMUX__PREFIX="$HARNESS_PREFIX"
    export TERMUX__ROOTFS="$HARNESS_ROOTFS"
    export TERMUX_APP__DATA_DIR="$HARNESS_DATA"
    # In the environment as well as in the wrapper, so a parent finds these too.
    export PATH="$HARNESS_PREFIX/bin:$PATH"
    # The wrapper, for the tab's shell and whatever else starts $SHELL. Claude
    # Code's Bash tool passes it over for the userland's bash, so its commands
    # run without termux-exec.
    export SHELL="$HARNESS_HOME/shell.sh"
fi

# Whether this run has no terminal is the app's to say, so it is read before
# launcher.local.sh: a HARNESS_HEADLESS_SCRIPT set there names the headless
# script and never turns a tab headless.
harness_headless="$HARNESS_HEADLESS_SCRIPT"

# The extension point, sourced with the environment assembled so it has the last
# word on any of it. Absent by default: nothing stages it, and its absence is how
# a device says it wants none.
[ -f "$HARNESS_HOME/launcher.local.sh" ] && . "$HARNESS_HOME/launcher.local.sh"

# A run with no terminal: nothing to keep open once the agent exits, so the
# launcher becomes the agent and exits with it. launcher.local.sh can name
# another headless script, as it can another HARNESS_AGENT_SCRIPT.
# HARNESS_AGENT_ARGS splits into arguments as a tab's does below, and set -f
# keeps the shell from also expanding them as globs.
if [ -n "$harness_headless" ]; then
    set -f
    exec "$HARNESS_HOME/${HARNESS_HEADLESS_SCRIPT:-$harness_headless}" $HARNESS_AGENT_ARGS
fi
unset harness_headless HARNESS_HEADLESS_SCRIPT

# Run the agent rather than become it: exec would take the pty down on its exit.
#
# HARNESS_AGENT_SCRIPT names the script that starts the agent, so a backend
# brings its own invocation. It falls back to agent.sh for a caller that names
# none.
#
# HARNESS_AGENT_ARGS is what the app asks for on behalf of a tab or a headless
# run -- which conversation to open, which id to give a new one, where its MCP
# config is, and for a headless run how it reads and writes.
# Unquoted on purpose, so it splits into arguments; nothing the app puts there
# carries a space. Empty for a session started outside the app, which leaves the
# script its own defaults.
"$HARNESS_HOME/${HARNESS_AGENT_SCRIPT:-agent.sh}" $HARNESS_AGENT_ARGS

# A status above 128 is how the shell reports a signal. Android ends a child process with signal 9
# when it trims phantom processes or reclaims memory, which the tab would
# otherwise show only as a shell where the agent was.
harness_status=$?
[ "$harness_status" -gt 128 ] && echo "harness: the agent ended on signal $((harness_status - 128))"
unset harness_status

# The session then belongs to a shell. The wrapper carries termux-exec, so it
# comes first; bash directly when the wrapper is gone; toybox with no userland.
if [ -x "$HARNESS_PREFIX/bin/bash" ]; then
    [ -x "$HARNESS_HOME/shell.sh" ] && exec "$HARNESS_HOME/shell.sh"
    exec "$HARNESS_PREFIX/bin/bash"
fi
exec /system/bin/sh
