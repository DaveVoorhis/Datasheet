## Features

- Add definition of foreign keys to Schema.
- Add liquibase migration implicitly to Schema changes, i.e., all Schema changes are liquibase migrations.
- Where foreign key relationships are defined, provide automatic lookup facilities in grid.
- Provide means to define manual lookups for table columns, to appear in grid or other UI.

## Bugs

- When switching between datasource views, state like sort order is lost