#!/usr/bin/env bash
# shellcheck disable=SC2034
# The nightly version suffix, in ONE place (sourced by release-metadata.sh and ci-release-prepare.sh).
# Version is <MARKETING>-<NIGHTLY_WORD><NIGHTLY_SEP><N>, e.g. 3.4.0-nightly-1. For dot style set NIGHTLY_SEP=".".
# update-store-source.yml and update-store-source.py (NIGHTLY_PATTERN) (the -nightly- guard) must carry the same word.
NIGHTLY_WORD="nightly"
NIGHTLY_SEP="-"
