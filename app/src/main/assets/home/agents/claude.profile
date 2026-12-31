# Claude Code as shell functions: `claude` and `claude_exec`. Sourced, not run.
#
# Do not edit: the app rewrites this file on every install. Which agent a tab
# runs, and with what, is agent.sh's to say; another agent is another profile
# in this directory that defines a function of its own.
#
# ~/.bashrc sources every *.profile here, so the tab's bash has the functions,
# and so does the Bash tool: Claude Code's shell snapshot sources ~/.bashrc and
# keeps the functions it defines. The snapshot keeps functions and not
# variables, so each function reads the environment when it runs and sets
# nothing at the top level. Both run under /system/bin/sh (mksh) and bash.
#
# The binary is ~/.local/bin/claude, which is where Claude Code's own installer
# and its updater keep it. It is musl and asks for a loader at /lib, which
# Android does not have, so the loader runs as a program, with the binary as its
# first argument. On x86_64 the tracer goes in front: Android's seccomp
# allowlist covers only the *at syscalls bionic uses, and the binary calls the
# legacy ones where the ABI still has them. aarch64 never had them, so
# HARNESS_SHIM is empty there.
#
# Claude Code reads its own executable as the loader, and runs that under a
# tool's name (`exec -a ugrep`, `rg`, `bfs`) or with its own flags and no
# program in front. HARNESS_LOADER_PROGRAM names the program for those runs:
# the loader loads it and passes every argument and argv[0] through. Run by a
# path with that same program first, as here, the loader takes it as the
# program, so this invocation also suits a loader without that rule.

# Becomes Claude Code: the calling shell is replaced, and its pid is Claude
# Code's (the tracer's on x86_64). For a script that hands its process over:
# agent.sh, headless.sh, whose pid the app signals, and ~/bin/claude. An exec
# that fails returns its status rather than falling through to the next one,
# which on x86_64 would start Claude Code without the tracer.
#
# `function name` rather than `name()`, so an alias of the same name defined
# before the profile is sourced is not expanded into the definition.
function claude_exec {
    # A shell that runs this carries the wrapper's preload, which is bionic and
    # cannot relocate against Claude Code's musl.
    unset LD_PRELOAD

    # The symlink rather than the file it names, so a start after an update
    # runs the update, and a version the updater removes is never named.
    export HARNESS_LOADER_PROGRAM="$HOME/.local/bin/claude"

    if [ -n "$HARNESS_SHIM" ]; then
        exec "$HARNESS_SHIM" "$HARNESS_LOADER" "$HARNESS_LOADER_PROGRAM" "$@" || return
    fi
    exec "$HARNESS_LOADER" "$HARNESS_LOADER_PROGRAM" "$@" || return
}

# Runs Claude Code as a child and returns its status. The exec happens in a
# subshell, so an interactive shell that calls this outlives it.
function claude {
    (claude_exec "$@")
}
