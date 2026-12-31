#!/system/bin/sh
# Which agent a tab runs, and with what. This file is yours: the app writes it
# when it is absent or still a copy the app shipped, so an edit stands and
# deleting it brings back the shipped one.
#
# The agents themselves are app-owned profiles under ~/agents, rewritten on every
# install, each defining shell functions. To run another agent, drop in a
# profile that defines its own function, source it here and call it.

# --continue reopens the most recent conversation in this directory, which is the
# one the app resolves for a tab it opens itself. With nothing to continue it
# exits, so it is passed only once a transcript exists. Arguments given on the
# command line skip the guard and reach the agent as they are.
if [ "$#" -eq 0 ]; then
    # The agent files a project under its working directory with '/', '\', '.'
    # and ':' folded to '-', and names each transcript for the conversation it
    # holds. That directory also holds memory and a subdirectory per session, so
    # a *.jsonl in it is the only thing that says there is a conversation to
    # continue. The folding is ${var//pat/rep}, a ksh extension that Android's
    # /system/bin/sh has because it is mksh.
    project=$(pwd)
    project=${project//\//-}
    project=${project//\\/-}
    project=${project//./-}
    project=${project//:/-}
    # An unmatched glob comes back as the pattern itself, so the test is whether
    # the first word names a file. Taking the positional parameters is safe:
    # this branch is reached only when there are none.
    set -- "$HOME/.claude/projects/$project"/*.jsonl
    if [ -e "$1" ]; then
        set -- --continue
    else
        set --
    fi
fi

# claude_exec rather than claude: this process becomes Claude Code, so nothing
# waits between the launcher and it.
. "$HOME/agents/claude.profile"
claude_exec --ide "$@"
