#!/system/bin/sh
# How the agent is started with no terminal, for the panel over another app.
#
# Do not edit: the app rewrites this file on every install. To start it another
# way, put a script of your own in the home and set HARNESS_HEADLESS_SCRIPT to
# its name in launcher.local.sh; the launcher runs it only for a run with no
# terminal.
#
# No --ide: the home tab's editor advertises the home, and the panel's directory
# lies under it. No --continue guard: the panel always names its conversation.

# The app reads this process's pid from the first stderr line: exec keeps the
# pid, so it is the pid of the process the app started, the tracer on x86_64.
echo "harness-pid $$" >&2

# The arguments are positional by now; the agent's own children need neither.
unset HARNESS_HEADLESS_SCRIPT HARNESS_AGENT_ARGS

# claude_exec rather than claude: this process becomes Claude Code, so the pid
# above stays the one to signal.
. "$HOME/agents/claude.profile"
claude_exec "$@"
