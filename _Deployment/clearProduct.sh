#!/bin/sh
DIR="${1:-$(cd "$(dirname "$0")" && pwd)/product}"
rm -rf "${DIR:?}"/*
