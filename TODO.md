## Features

- Provide sidebar search and optional grouping within forms, views and reports to help manage large quantities of these. The code behind the forms and reports should automatically be packaged based on the groupings, and should show as groups in the sidebar.
- On the ERD entities, the attribute names should align horizontally
- Rename "engine" subproject to "datasheet" and "engine" package to "datasheet"?
- Move all org.reldb.datasheet.cell.engine.* classes except CellEngineMain to "server" package and rename CellEngineMain to Datasheet.
- Package refactoring: org.reldb.datasheet.cell.engine -> org.reldb.datasheet; org.reldb.datasheet.cell.sdk -> org.reldb.datasheet.sdk

## Bugs

- Content for "Try" on "rest:cell-directory / Operations" opens halfway down the content area. It should fill the content area below the Location bar.