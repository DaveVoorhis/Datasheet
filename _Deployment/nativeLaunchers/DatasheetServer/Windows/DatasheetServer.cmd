@echo off
cd /d "%~dp0"
"jre\bin\java.exe" -Dfile.encoding=UTF-8 -cp "lib\*" org.reldb.datasheet.cell.engine.CellEngineMain --noopen --daemon %*
