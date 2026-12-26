package org.reldb.datasheet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamApiToken;
import org.reldb.datasheet.iam.IamAuditEvent;
import org.reldb.datasheet.iam.IamDatabaseMigrator;
import org.reldb.datasheet.iam.IamPermission;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.iam.IamRepository;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.iam.IamRole;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.iam.IamSession;
import org.reldb.datasheet.iam.IamSnapshot;
import org.reldb.datasheet.iam.IamStorageConfig;
import org.reldb.datasheet.iam.IamUser;
import org.reldb.datasheet.iam.IamUserIdentity;
import org.reldb.datasheet.iam.IdentityProviderConfig;
import org.reldb.datasheet.server.SiteEngineServer;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests portable IAM JDBC storage across embedded SQLite and H2 PostgreSQL-mode,
 * live cross-DBMS migration, portable JSON snapshot export/import, and multi-instance
 * {@code policy_version} cache coherence.
 */
class IamStorageAndMigrationTest {

    @Test
    void crudWorksOnBothSqliteAndH2PostgresMode(@TempDir Path tempDir) {
        String h2Url = "jdbc:h2:mem:iam_crud_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        IamStorageConfig sqliteCfg = IamStorageConfig.defaults();
        IamStorageConfig h2Cfg = IamStorageConfig.defaults().withJdbc(h2Url, "sa", "", "org.h2.Driver", 4);

        try (IamRepository sqliteRepo = new IamRepository(tempDir.resolve("sqlite-node"), sqliteCfg);
             IamRepository h2Repo = new IamRepository(tempDir.resolve("h2-node"), h2Cfg)) {
            assertCrudCycle(sqliteRepo, "SQLITE");
            assertCrudCycle(h2Repo, "H2");
        }
    }

    private static void assertCrudCycle(IamRepository repo, String expectedDialect) {
        long now = System.currentTimeMillis();
        Map<String, Object> status = repo.getStorageStatus();
        assertEquals(expectedDialect, status.get("dialect"));
        assertTrue(repo.findRoleByName(IamRepository.SITE_ADMIN_ROLE_NAME).isPresent());

        IdentityProviderConfig savedProv = repo.upsertProvider(new IdentityProviderConfig(
                "keycloak-dev",
                IdentityProviderConfig.ProviderType.OIDC,
                "Keycloak Dev",
                true,
                "https://sso.example.local/realms/dev",
                null, null, null, null, null,
                "datasheet-web",
                "super-secret-value",
                "openid profile email",
                "sub", "email", "name", "realm_access.roles",
                List.of("example.local"),
                IdentityProviderConfig.ProvisioningMode.JIT_ACTIVE,
                true,
                List.of("viewer"),
                Map.of("corp-admin", List.of("site-admin")),
                Map.of("preset", "keycloak"),
                now, now));
        assertEquals("***", savedProv.redactedCopy().clientSecret());
        assertEquals("super-secret-value", repo.findProvider("keycloak-dev").orElseThrow().clientSecret());

        IamUser user = repo.createUser("usr-1", "alice", "Alice Example", "alice@example.local", IamUser.Status.ACTIVE);
        assertEquals("alice", repo.findUserByEmail("ALICE@EXAMPLE.LOCAL").orElseThrow().username());
        repo.linkIdentity(new IamUserIdentity(
                "keycloak-dev", "kc-sub-1", user.id(), "alice@example.local", true, Map.of("name", "Alice Example"), now, now));
        assertEquals(user.id(), repo.findIdentity("keycloak-dev", "kc-sub-1").orElseThrow().userId());

        IamRole analyst = repo.createRole("role_analyst", "analyst", "Read-only analyst", false);
        repo.assignUserRole(user.id(), analyst.name(), "LOCAL", "admin", null);
        assertEquals(1, repo.listRolesForUser(user.id()).size());

        long vBefore = repo.readPolicyVersion();
        IamPermission perm = repo.upsertPermission(new IamPermission(
                null, IamPermission.PrincipalType.ROLE, "analyst", "default",
                IamResourceType.DATASOURCE, "inventory", Set.of("read"), IamPermission.Effect.ALLOW,
                "Read inventory", "admin", now, null));
        assertTrue(repo.readPolicyVersion() > vBefore);
        assertEquals(1, repo.listPermissions().size());

        repo.createSession(new IamSession(
                "hash-sess-1", user.id(), "keycloak-dev", "id-tok",
                now, now, now + 60_000L, now + 30_000L, null, "127.0.0.1", "JUnit"));
        assertTrue(repo.findSession("hash-sess-1").isPresent());
        assertTrue(repo.revokeSession("hash-sess-1"));
        assertNotNull(repo.findSession("hash-sess-1").orElseThrow().revokedAt());

        IamApiToken tok = repo.createApiToken(new IamApiToken(
                "tok-1", user.id(), "CI Token", "dsat_abcd", "hash-tok-1",
                List.of("analyst"), now, null, null, null));
        assertNull(tok.redactedCopy().tokenHash());
        assertTrue(repo.findApiTokenByHash("hash-tok-1").isPresent());
        assertTrue(repo.revokeApiToken("tok-1", user.id()));

        repo.recordAuditSync(new IamAuditEvent(
                null, now, user.id(), "alice", "PERMISSION_GRANTED",
                "DATASOURCE", "inventory", "read", "OK", Map.of("role", "analyst"), "127.0.0.1"));
        List<IamAuditEvent> events = repo.listAuditEvents("PERMISSION_GRANTED", 20, 0);
        assertFalse(events.isEmpty());
        assertEquals("alice", events.getFirst().actorSubject());

        assertTrue(repo.deletePermission(perm.id()));
        assertTrue(repo.removeUserRole(user.id(), analyst.id(), null));
        assertTrue(repo.deleteRole(analyst.id()));
        assertTrue(repo.deleteProvider("keycloak-dev"));
    }

    @Test
    void migratesSqliteIamDbToH2PostgresModeAndSurvivesServerRestart(@TempDir Path tempDir) throws Exception {
        Path sqliteDir = tempDir.resolve("sqlite-src");
        String targetH2Url = "jdbc:h2:mem:iam_mig_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";

        long now = System.currentTimeMillis();
        try (IamRepository src = new IamRepository(sqliteDir, IamStorageConfig.defaults())) {
            src.upsertProvider(new IdentityProviderConfig(
                    "corp-oidc", IdentityProviderConfig.ProviderType.OIDC, "Corp SSO", true,
                    "https://sso.corp.local/realms/main", null, null, null, null, null,
                    "client-1", "secret-1", "openid email profile",
                    "sub", "email", "name", "roles", List.of(),
                    IdentityProviderConfig.ProvisioningMode.APPROVAL_REQUIRED, true,
                    List.of(), Map.of(), Map.of(), now, now));
            IamUser u = src.createUser("usr-mig", "bob", "Bob Migrated", "bob@corp.local", IamUser.Status.ACTIVE);
            src.linkIdentity(new IamUserIdentity(
                    "corp-oidc", "bob-sub", u.id(), "bob@corp.local", true, Map.of(), now, now));
            IamRole role = src.createRole("role_reports", "reports-viewer", "Reports reader", false);
            src.assignUserRole(u.id(), role.name(), "LOCAL", "bootstrap", null);
            src.upsertPermission(new IamPermission(
                    "perm-mig-1", IamPermission.PrincipalType.ROLE, "reports-viewer", "*",
                    IamResourceType.REPORT, "sales-summary", Set.of("read"), IamPermission.Effect.ALLOW,
                    "View sales summary", "admin", now, null));
            src.recordAuditSync(new IamAuditEvent(
                    null, now, u.id(), "bob", "LOGIN", "PROVIDER", "corp-oidc", "login", "OK", Map.of(), "127.0.0.1"));

            IamDatabaseMigrator.TargetDbConfig target =
                    new IamDatabaseMigrator.TargetDbConfig(targetH2Url, "sa", "", "org.h2.Driver");
            Map<String, Object> testRes = IamDatabaseMigrator.testTargetConnection(target);
            assertEquals(true, testRes.get("ok"));

            IamDatabaseMigrator.IamMigrationReport report = IamDatabaseMigrator.migrate(
                    src, target, new IamDatabaseMigrator.MigrateOptions(false, true, false));
            assertTrue(report.verified(), "Expected migration row-count verification to pass");
            assertEquals("SQLITE", report.sourceDialect());
            assertEquals("H2", report.targetDialect());
            assertTrue(report.totalRowsCopied() >= 6L);
        }

        // Start a SiteEngineServer backed directly by the migrated H2 PostgreSQL-mode IAM DB
        SiteConfig h2ServerCfg = new SiteConfig("cell-h2-iam", "127.0.0.1", 0, tempDir.resolve("h2-cell"), false, null)
                .withAuth(true, "shared-secret-key-at-least-32-bytes-long", null, null, null, null)
                .withIamStorage(IamStorageConfig.defaults().withJdbc(targetH2Url, "sa", "", "org.h2.Driver", 4));
        try (SiteEngineServer server = new SiteEngineServer(h2ServerCfg)) {
            server.start();
            IamRepository migratedRepo = server.getIamService().getRepository();
            assertEquals("H2", migratedRepo.getDialect().name());
            assertEquals("secret-1", migratedRepo.findProvider("corp-oidc").orElseThrow().clientSecret());
            assertTrue(migratedRepo.findUserById("usr-mig").isPresent());
            assertTrue(migratedRepo.findRoleByName("reports-viewer").isPresent());
            assertTrue(migratedRepo.listPermissions().stream().anyMatch(p -> "perm-mig-1".equals(p.id())));
            assertFalse(migratedRepo.listAuditEvents("LOGIN", 10, 0).isEmpty());
        }
    }

    @Test
    void snapshotExportImportPreservesConfigAndOptionallyRedactsSecrets(@TempDir Path tempDir) throws Exception {
        long now = System.currentTimeMillis();
        IamSnapshot redacted;
        IamSnapshot full;
        try (IamRepository src = new IamRepository(tempDir.resolve("snap-src"), IamStorageConfig.defaults())) {
            src.upsertProvider(new IdentityProviderConfig(
                    "google-login", IdentityProviderConfig.ProviderType.OIDC, "Google", true,
                    "https://accounts.google.com", null, null, null, null, null,
                    "g-client", "g-secret", "openid email profile",
                    "sub", "email", "name", null, List.of("acme.org"),
                    IdentityProviderConfig.ProvisioningMode.APPROVAL_REQUIRED, true,
                    List.of(), Map.of(), Map.of(), now, now));
            IamUser u = src.createUser("usr-s1", "carol", "Carol", "carol@acme.org", IamUser.Status.ACTIVE);
            src.createRole("role_ops", "ops", "Ops team", false);
            src.assignUserRole(u.id(), "ops", "LOCAL", "admin", null);
            src.upsertPermission(new IamPermission(
                    "perm-s1", IamPermission.PrincipalType.ROLE, "ops", "*",
                    IamResourceType.DATASOURCE, "inventory", Set.of("read", "write"), IamPermission.Effect.ALLOW,
                    "Ops inventory", "admin", now, null));

            redacted = IamDatabaseMigrator.exportSnapshot(src, false, true);
            full = IamDatabaseMigrator.exportSnapshot(src, true, true);
        }

        assertEquals("***", redacted.providers().getFirst().clientSecret());
        assertEquals("g-secret", full.providers().getFirst().clientSecret());

        // Round-trip through JSON serialization
        String json = JsonSupport.MAPPER.writeValueAsString(full);
        IamSnapshot parsed = JsonSupport.MAPPER.readValue(json, IamSnapshot.class);

        try (IamRepository dst = new IamRepository(tempDir.resolve("snap-dst"), IamStorageConfig.defaults())) {
            Map<String, Object> result = IamDatabaseMigrator.importSnapshot(dst, parsed, true);
            assertNotNull(result);
            assertEquals("g-secret", dst.findProvider("google-login").orElseThrow().clientSecret());
            assertTrue(dst.findUserByEmail("carol@acme.org").isPresent());
            assertTrue(dst.listPermissions().stream().anyMatch(p -> "perm-s1".equals(p.id())));
        }
    }

    @Test
    void twoInstancesInvalidatePolicyCacheViaPolicyVersion(@TempDir Path tempDir) throws Exception {
        String sharedH2 = "jdbc:h2:mem:iam_coh_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        IamStorageConfig storage = IamStorageConfig.defaults().withJdbc(sharedH2, "sa", "", "org.h2.Driver", 4);
        SiteConfig cfgA = new SiteConfig("node-a", "127.0.0.1", 0, tempDir.resolve("node-a"), false, null)
                .withAuth(true, "node-shared-secret-key-at-least-32-bytes", null, null, null, null)
                .withIamStorage(storage);
        SiteConfig cfgB = new SiteConfig("node-b", "127.0.0.1", 0, tempDir.resolve("node-b"), false, null)
                .withAuth(true, "node-shared-secret-key-at-least-32-bytes", null, null, null, null)
                .withIamStorage(storage);

        try (IamService svcA = new IamService(cfgA);
             IamService svcB = new IamService(cfgB)) {
            IamPrincipal analyst = new IamPrincipal("dan", Set.of("analyst"), Set.of(), Set.of(), Map.of(), true, false);
            assertFalse(svcB.hasDatasourcePermission(analyst, "inventory", IamAction.READ));

            IamPermission granted = svcA.grantOrDenyPermission(new IamPermission(
                    null, IamPermission.PrincipalType.ROLE, "analyst", "*",
                    IamResourceType.DATASOURCE, "inventory", Set.of("read"), IamPermission.Effect.ALLOW,
                    "Shared cache test", "admin", System.currentTimeMillis(), null), "admin");

            // Wait past POLICY_POLL_INTERVAL_MS (1500ms)
            Thread.sleep(1_700L);
            assertTrue(svcB.hasDatasourcePermission(analyst, "inventory", IamAction.READ),
                    "Instance B should observe policy_version bump and allow READ");

            svcA.revokePermission(granted.id(), "admin");
            Thread.sleep(1_700L);
            assertFalse(svcB.hasDatasourcePermission(analyst, "inventory", IamAction.READ),
                    "Instance B should observe revocation after policy_version bump");
        }
    }

    @Test
    void liquibaseIam003RenamesLegacyCellAdminRoleWithoutChecksumError(@TempDir Path tempDir) throws Exception {
        Path dbDir = tempDir.resolve("legacy-iam");
        // Seed initial schema (runs iam-001, iam-002, iam-003)
        try (IamRepository initial = new IamRepository(dbDir, IamStorageConfig.defaults())) {
            assertEquals("site-admin", initial.findRoleByName("site-admin").orElseThrow().name());
            assertEquals("role_cell_admin", initial.findRoleByName("cell-admin").orElseThrow().id());
        }

        // Roll DATABASECHANGELOG back to pre-iam-003 state with legacy 'cell-admin' role name
        Path sqliteFile = dbDir.resolve("iam.db");
        try (java.sql.Connection conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + sqliteFile);
             java.sql.Statement st = conn.createStatement()) {
            st.executeUpdate("UPDATE iam_roles SET name = 'cell-admin' WHERE id = 'role_cell_admin'");
            st.executeUpdate("DELETE FROM DATABASECHANGELOG WHERE ID = 'iam-003-rename-admin-role-to-site-admin'");
        }

        // Reopen repository — Liquibase must apply iam-003 cleanly with no checksum failure
        try (IamRepository upgraded = new IamRepository(dbDir, IamStorageConfig.defaults())) {
            assertEquals("site-admin", upgraded.findRoleByName("site-admin").orElseThrow().name());
            assertEquals("role_cell_admin", upgraded.findRoleByName("cell-admin").orElseThrow().id());
        }

        // Verify legacy 'cell-admin' role claim is recognized as admin by JwtVerifier
        String secret = "legacy-role-secret-at-least-32-bytes-long";
        String jwt = org.reldb.datasheet.iam.JwtVerifier.signHs256(secret, Map.of(
                "sub", "legacy-admin",
                "roles", List.of("cell-admin"),
                "exp", (System.currentTimeMillis() / 1000L) + 300));
        IamPrincipal verified = new org.reldb.datasheet.iam.JwtVerifier(secret, null, null, null, null).verify(jwt);
        assertTrue(verified.admin());
        assertTrue(verified.hasRole("cell-admin"));
    }
}
