#!/bin/sh
git config core.hooksPath .githooks
git config commit.template .gitmessage
echo "git hooks and commit template enabled."
