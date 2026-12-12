package org.reldb.datasheet.cell.engine.catalog;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SchemaIntrospectorPrivilegeTest {

    @Test
    void recognizesAlterAndAllPrivileges() {
        assertTrue(SchemaIntrospector.isAlterPrivilege("ALTER"));
        assertTrue(SchemaIntrospector.isAlterPrivilege("alter"));
        assertTrue(SchemaIntrospector.isAlterPrivilege("ALL"));
        assertTrue(SchemaIntrospector.isAlterPrivilege("ALL PRIVILEGES"));
        assertTrue(SchemaIntrospector.isAlterPrivilege("CONTROL"));
        assertTrue(SchemaIntrospector.isAlterPrivilege("OWNERSHIP"));

        assertFalse(SchemaIntrospector.isAlterPrivilege("SELECT"));
        assertFalse(SchemaIntrospector.isAlterPrivilege("INSERT"));
        assertFalse(SchemaIntrospector.isAlterPrivilege("UPDATE"));
        assertFalse(SchemaIntrospector.isAlterPrivilege(null));
    }

    @Test
    void matchesGranteeIncludingPublicAndMysqlUserAtHost() {
        assertTrue(SchemaIntrospector.granteeMatchesUser("PUBLIC", "alice"));
        assertTrue(SchemaIntrospector.granteeMatchesUser("*", "alice"));
        assertTrue(SchemaIntrospector.granteeMatchesUser("alice", "ALICE"));
        assertTrue(SchemaIntrospector.granteeMatchesUser("'alice'@'%'", "alice@localhost"));
        assertFalse(SchemaIntrospector.granteeMatchesUser("bob", "alice"));
        assertFalse(SchemaIntrospector.granteeMatchesUser("'bob'@'localhost'", "alice@localhost"));
    }
}
