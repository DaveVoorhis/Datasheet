#!/bin/sh
DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR" || exit 1
exec jre/bin/java --enable-native-access=ALL-UNNAMED -cp "lib/*" org.reldb.datasheet.cell.engine.CellEngineMain --noopen --daemon "$@"
