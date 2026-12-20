@echo off
cd /d "%~dp0"
"jre\bin\java.exe" --enable-native-access=ALL-UNNAMED -Dfile.encoding=UTF-8 -cp "lib\*" org.reldb.datasheet.cell.engine.CellEngineMain --noopen --daemon %*
