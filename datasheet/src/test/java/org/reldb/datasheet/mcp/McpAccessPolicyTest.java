package org.reldb.datasheet.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.iam.IamPermission;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.server.SiteEngineServer;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpAccessPolicyTest {

    @Test
    void bijectiveToolCoverageAndExactProfileCounts(@TempDir Path tempDir) {
        SiteConfig cfg = new SiteConfig("policy-unit", "127.0.0.1", 0, tempDir, false, null);
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            McpToolRegistry registry = server.getMcpService().getToolRegistry();
            Set<String> registered = registry.registeredToolNames();
            Set<String> known = McpAccessPolicy.knownToolNames();
            assertEquals(63, registered.size());
            assertEquals(registered, known, "McpAccessPolicy rules must cover every registered tool bijectively");

            McpAccessPolicy policy = server.getMcpService().getAccessPolicy();

            // readonly: 11 unpinned, 10 pinned, all readOnlyHint=true
            McpAccessPolicy.ResolvedPolicy roUnpinned = policy.resolve(
                    McpPolicyConfig.ofProfile(McpProfile.READONLY), null,
                    McpServerContext.TransportKind.HTTP, false, false,
                    IamService.PrincipalAccessSummary.FULL_ADMIN, "default");
            List<Map<String, Object>> roList = registry.listToolDescriptors(policy, roUnpinned);
            assertEquals(11, roList.size());
            for (Map<String, Object> desc : roList) {
                @SuppressWarnings("unchecked")
                Map<String, Object> ann = (Map<String, Object>) desc.get("annotations");
                assertEquals(Boolean.TRUE, ann.get("readOnlyHint"), "Tool must be readOnlyHint=true: " + desc.get("name"));
            }

            McpAccessPolicy.ResolvedPolicy roPinned = policy.resolve(
                    McpPolicyConfig.ofProfile(McpProfile.READONLY), null,
                    McpServerContext.TransportKind.HTTP, true, false,
                    IamService.PrincipalAccessSummary.FULL_ADMIN, "default");
            assertEquals(10, registry.listToolDescriptors(policy, roPinned).size());

            // analyst: 18 unpinned, 17 pinned
            McpAccessPolicy.ResolvedPolicy analyst = policy.resolve(
                    McpPolicyConfig.ofProfile(McpProfile.ANALYST), null,
                    McpServerContext.TransportKind.HTTP, false, false,
                    IamService.PrincipalAccessSummary.FULL_ADMIN, "default");
            assertEquals(18, registry.listToolDescriptors(policy, analyst).size());

            // operator: 27 unpinned, 26 pinned
            McpAccessPolicy.ResolvedPolicy op = policy.resolve(
                    McpPolicyConfig.ofProfile(McpProfile.OPERATOR), null,
                    McpServerContext.TransportKind.HTTP, false, false,
                    IamService.PrincipalAccessSummary.FULL_ADMIN, "default");
            assertEquals(27, registry.listToolDescriptors(policy, op).size());

            // admin: 63 unpinned, 62 pinned
            McpAccessPolicy.ResolvedPolicy admin = policy.resolve(
                    McpPolicyConfig.ofProfile(McpProfile.ADMIN), null,
                    McpServerContext.TransportKind.HTTP, false, false,
                    IamService.PrincipalAccessSummary.FULL_ADMIN, "default");
            assertEquals(63, registry.listToolDescriptors(policy, admin).size());
            McpAccessPolicy.ResolvedPolicy adminPinned = policy.resolve(
                    McpPolicyConfig.ofProfile(McpProfile.ADMIN), null,
                    McpServerContext.TransportKind.HTTP, true, false,
                    IamService.PrincipalAccessSummary.FULL_ADMIN, "default");
            assertEquals(62, registry.listToolDescriptors(policy, adminPinned).size());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void narrowsSchemasAnnotationsAndReEnforcesGuardsFailClosed(@TempDir Path tempDir) {
        SiteConfig cfg = new SiteConfig("policy-narrow", "127.0.0.1", 0, tempDir, false, null);
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            McpToolRegistry registry = server.getMcpService().getToolRegistry();
            McpAccessPolicy policy = server.getMcpService().getAccessPolicy();

            // Analyst narrowing
            McpAccessPolicy.ResolvedPolicy analyst = policy.resolve(
                    McpPolicyConfig.ofProfile(McpProfile.ANALYST), null,
                    McpServerContext.TransportKind.HTTP, false, false,
                    IamService.PrincipalAccessSummary.FULL_ADMIN, "default");
            Map<String, Map<String, Object>> analystByName = indexByName(registry.listToolDescriptors(policy, analyst));

            Map<String, Object> rptDesc = analystByName.get("manage_report");
            assertEquals(List.of("list", "get", "preview", "render"), actionEnumOf(rptDesc));
            assertFalse(propertiesOf(rptDesc).containsKey("outputPath"));
            assertEquals(Boolean.TRUE, annotationsOf(rptDesc).get("readOnlyHint"));
            assertEquals(Boolean.FALSE, annotationsOf(rptDesc).get("destructiveHint"));

            assertEquals(List.of("list", "resolve_options"), actionEnumOf(analystByName.get("manage_column_lookup")));
            assertEquals(Boolean.TRUE, annotationsOf(analystByName.get("manage_column_lookup")).get("readOnlyHint"));
            assertEquals(List.of("list", "list_shared", "validate"), actionEnumOf(analystByName.get("manage_datasheet_types")));
            assertEquals(Boolean.TRUE, annotationsOf(analystByName.get("manage_datasheet_types")).get("readOnlyHint"));

            for (String boolTool : List.of("execute_update", "create_derived_datasource", "create_update")) {
                Map<String, Object> d = analystByName.get(boolTool);
                assertEquals(Boolean.TRUE, annotationsOf(d).get("readOnlyHint"), boolTool);
                assertEquals(Boolean.FALSE, annotationsOf(d).get("destructiveHint"), boolTool);
                String flag = "execute_update".equals(boolTool) ? "dryRun" : "previewOnly";
                Map<String, Object> schema = (Map<String, Object>) d.get("inputSchema");
                assertTrue(((List<String>) schema.get("required")).contains(flag), boolTool);
            }

            // Fail-closed analyst authorizeCall
            assertDenied(policy.authorizeCall("manage_report", json("{\"action\":\"delete\"}"), analyst), "ACTION_NOT_PERMITTED");
            assertDenied(policy.authorizeCall("manage_report", json("{\"action\":\"render\",\"outputPath\":\"x.html\"}"), analyst), "ACTION_NOT_PERMITTED");
            assertDenied(policy.authorizeCall("manage_report", json("{\"action\":\"render\",\"outputPath\":123}"), analyst), "ACTION_NOT_PERMITTED");
            assertDenied(policy.authorizeCall("manage_report", json("{\"action\":\"  \"}"), analyst), "ACTION_NOT_PERMITTED");
            assertDenied(policy.authorizeCall("manage_report", json("{\"action\":42}"), analyst), "ACTION_NOT_PERMITTED");
            assertDenied(policy.authorizeCall("manage_report", json("{}"), analyst), "ACTION_NOT_PERMITTED");
            assertTrue(policy.authorizeCall("manage_report", json("{\"action\":\" LIST \"}"), analyst).allowed());
            assertTrue(policy.authorizeCall("manage_report", json("{\"action\":\"render\",\"outputPath\":\"  \"}"), analyst).allowed());
            assertDenied(policy.authorizeCall("manage_column_lookup", json("{\"action\":\"set\"}"), analyst), "ACTION_NOT_PERMITTED");
            assertDenied(policy.authorizeCall("manage_datasheet_types", json("{\"action\":\"register\"}"), analyst), "ACTION_NOT_PERMITTED");
            assertDenied(policy.authorizeCall("execute_update", json("{\"id\":\"u1\",\"dryRun\":false}"), analyst), "ACTION_NOT_PERMITTED");
            assertDenied(policy.authorizeCall("execute_update", json("{\"id\":\"u1\"}"), analyst), "ACTION_NOT_PERMITTED");
            assertDenied(policy.authorizeCall("execute_update", json("{\"id\":\"u1\",\"dryRun\":\"true\"}"), analyst), "ACTION_NOT_PERMITTED");
            assertDenied(policy.authorizeCall("execute_update", json("{\"id\":\"u1\",\"dryRun\":1}"), analyst), "ACTION_NOT_PERMITTED");
            assertTrue(policy.authorizeCall("execute_update", json("{\"id\":\"u1\",\"dryRun\":true}"), analyst).allowed());
            assertDenied(policy.authorizeCall("create_derived_datasource", json("{\"id\":\"v1\",\"previewOnly\":\"true\"}"), analyst), "ACTION_NOT_PERMITTED");
            assertDenied(policy.authorizeCall("create_update", json("{\"id\":\"u1\",\"previewOnly\":false}"), analyst), "ACTION_NOT_PERMITTED");

            // Operator narrowing
            McpAccessPolicy.ResolvedPolicy op = policy.resolve(
                    McpPolicyConfig.ofProfile(McpProfile.OPERATOR), null,
                    McpServerContext.TransportKind.HTTP, true, false,
                    IamService.PrincipalAccessSummary.FULL_ADMIN, "default");
            Map<String, Map<String, Object>> opByName = indexByName(registry.listToolDescriptors(policy, op));
            assertEquals(List.of("list", "get", "related_tables", "query_subform", "suggest_write_targets",
                    "list_code_behind_plugins", "invoke_event", "save_record", "delete_record"),
                    actionEnumOf(opByName.get("manage_form")));
            assertEquals(Boolean.FALSE, annotationsOf(opByName.get("manage_form")).get("readOnlyHint"));
            assertEquals(Boolean.TRUE, annotationsOf(opByName.get("manage_form")).get("destructiveHint"));
            assertEquals(Boolean.FALSE, annotationsOf(opByName.get("execute_update")).get("readOnlyHint"));
            assertTrue(policy.authorizeCall("execute_update", json("{\"id\":\"u1\",\"dryRun\":false}"), op).allowed());
            assertEquals(Boolean.TRUE, annotationsOf(opByName.get("manage_report")).get("readOnlyHint"));
            assertFalse(propertiesOf(opByName.get("manage_report")).containsKey("outputPath"));
            assertDenied(policy.authorizeCall("manage_report", json("{\"action\":\"delete\"}"), op), "ACTION_NOT_PERMITTED");
            assertDenied(policy.authorizeCall("manage_form", json("{\"action\":\"create\"}"), op), "ACTION_NOT_PERMITTED");
            assertDenied(policy.authorizeCall("manage_form", json("{\"action\":\"delete\"}"), op), "ACTION_NOT_PERMITTED");
            assertDenied(policy.authorizeCall("manage_form", json("{\"action\":\"scaffold_code_behind\"}"), op), "ACTION_NOT_PERMITTED");
            assertDenied(policy.authorizeCall("create_table", json("{}"), op), "PROFILE_EXCLUDED");
            assertEquals("admin", policy.authorizeCall("create_table", json("{}"), op).data().get("requiredProfile"));
            assertDenied(policy.authorizeCall("switch_datasheet", json("{\"id\":\"x\"}"), op), "ACTION_NOT_PERMITTED");
        }
    }

    @Test
    void allowToolsNeverSkipsGuardsAndManifestNeverWidensResolvedCeiling() {
        McpAccessPolicy policy = new McpAccessPolicy();

        // { profile: readonly, allowTools: [manage_report] } still narrows manage_report at max(READONLY, ANALYST)=ANALYST
        McpAccessPolicy.ResolvedPolicy roPlusReport = policy.resolve(
                new McpPolicyConfig(McpProfile.READONLY, List.of("manage_report"), List.of()), null,
                McpServerContext.TransportKind.HTTP, false, false,
                IamService.PrincipalAccessSummary.FULL_ADMIN, "default");
        assertTrue(policy.isToolVisible("manage_report", roPlusReport));
        assertDenied(policy.authorizeCall("manage_report", json("{\"action\":\"delete\"}"), roPlusReport), "ACTION_NOT_PERMITTED");
        assertDenied(policy.authorizeCall("manage_report", json("{\"action\":\"render\",\"outputPath\":\"out.html\"}"), roPlusReport), "ACTION_NOT_PERMITTED");
        assertTrue(policy.authorizeCall("manage_report", json("{\"action\":\"list\"}"), roPlusReport).allowed());

        // denyTools overrides both profile and allowTools; legacy alias get_cell_info canonicalizes to get_site_info
        McpAccessPolicy.ResolvedPolicy deniedAlias = policy.resolve(
                new McpPolicyConfig(McpProfile.ADMIN, List.of("get_cell_info"), List.of("get_site_info")), null,
                McpServerContext.TransportKind.HTTP, false, false,
                IamService.PrincipalAccessSummary.FULL_ADMIN, "default");
        assertDenied(policy.authorizeCall("get_cell_info", json("{}"), deniedAlias), "TOOL_DENIED");
        assertDenied(policy.authorizeCall("get_site_info", json("{}"), deniedAlias), "TOOL_DENIED");

        // Site CLI readonly + manifest admin/allowTools stays capped at readonly
        McpAccessPolicy.ResolvedPolicy cliWins = policy.resolve(
                new McpPolicyConfig(McpProfile.READONLY, List.of(), List.of("query_sql")),
                new McpPolicyConfig(McpProfile.ADMIN, List.of("create_table", "query_sql"), List.of()),
                McpServerContext.TransportKind.HTTP, false, false,
                IamService.PrincipalAccessSummary.FULL_ADMIN, "locked");
        assertEquals(McpProfile.READONLY, cliWins.effectiveProfile());
        assertDenied(policy.authorizeCall("create_table", json("{}"), cliWins), "PROFILE_EXCLUDED");
        assertDenied(policy.authorizeCall("query_sql", json("{\"sql\":\"SELECT 1\"}"), cliWins), "TOOL_DENIED");

        // Unauthenticated stdio (default OPERATOR) + manifest admin/allowTools stays capped at operator
        McpAccessPolicy.ResolvedPolicy stdioCapped = policy.resolve(
                McpPolicyConfig.empty(),
                new McpPolicyConfig(McpProfile.ADMIN, List.of("create_table"), List.of()),
                McpServerContext.TransportKind.STDIO, false, false,
                IamService.PrincipalAccessSummary.FULL_ADMIN, "default");
        assertEquals(McpProfile.OPERATOR, stdioCapped.effectiveProfile());
        assertDenied(policy.authorizeCall("create_table", json("{}"), stdioCapped), "PROFILE_EXCLUDED");

        // Unauthenticated HTTP (default ADMIN) + manifest readonly/denyTools tightens cleanly
        McpAccessPolicy.ResolvedPolicy httpNarrowed = policy.resolve(
                McpPolicyConfig.empty(),
                new McpPolicyConfig(McpProfile.READONLY, List.of(), List.of("query_sql")),
                McpServerContext.TransportKind.HTTP, false, false,
                IamService.PrincipalAccessSummary.FULL_ADMIN, "locked");
        assertEquals(McpProfile.READONLY, httpNarrowed.effectiveProfile());
        assertDenied(policy.authorizeCall("query_sql", json("{}"), httpNarrowed), "TOOL_DENIED");
        assertDenied(policy.authorizeCall("insert_row", json("{}"), httpNarrowed), "PROFILE_EXCLUDED");
    }

    @Test
    void rbacIntersectionCapsNonAdminAlterAndHonorsExplicitDeny(@TempDir Path tempDir) {
        SiteConfig cfg = new SiteConfig("policy-rbac", "127.0.0.1", 0, tempDir, false, null)
                .withAuth(true, "test-secret-key-at-least-32-bytes-long!", null, null, "iss", "aud");
        try (IamService iam = new IamService(cfg)) {
            McpAccessPolicy policy = new McpAccessPolicy();

            // 1. Read-only principal -> derives readonly
            IamPrincipal reader = new IamPrincipal("reader", Set.of("reader-role"), Set.of(), Set.of(), Map.of(), true, false);
            iam.grantOrDenyPermission(new IamPermission(
                    "p1", IamPermission.PrincipalType.ROLE, "reader-role", "*",
                    IamResourceType.TABLE, "inventory:Inventory", Set.of("read"), IamPermission.Effect.ALLOW,
                    null, "test", 0L, null), "test");
            IamService.PrincipalAccessSummary readerSummary = iam.summarizePrincipalAccess(reader, "default");
            assertTrue(readerSummary.canReadAnyData());
            assertFalse(readerSummary.canInsertAnyData());
            assertEquals(McpProfile.READONLY, McpAccessPolicy.deriveDefaultProfile(McpServerContext.TransportKind.HTTP, true, readerSummary));

            // Explicit DENY overrides ALLOW on matching scope
            iam.grantOrDenyPermission(new IamPermission(
                    "p1-deny", IamPermission.PrincipalType.ROLE, "reader-role", "*",
                    IamResourceType.TABLE, "inventory:Inventory", Set.of("read"), IamPermission.Effect.DENY,
                    null, "test", 0L, null), "test");
            iam.grantOrDenyPermission(new IamPermission(
                    "p-upd-allow", IamPermission.PrincipalType.ROLE, "reader-role", "*",
                    IamResourceType.UPDATE, "*", Set.of("read"), IamPermission.Effect.ALLOW,
                    null, "test", 0L, null), "test");
            iam.grantOrDenyPermission(new IamPermission(
                    "p-upd-deny", IamPermission.PrincipalType.ROLE, "reader-role", "*",
                    IamResourceType.UPDATE, "*", Set.of("read"), IamPermission.Effect.DENY,
                    null, "test", 0L, null), "test");
            IamService.PrincipalAccessSummary deniedSummary = iam.summarizePrincipalAccess(reader, "default");
            assertFalse(deniedSummary.canReadAnyData());
            assertFalse(deniedSummary.canReadAnyUpdate());

            // 2. Report reader -> derives analyst
            IamPrincipal rptReader = new IamPrincipal("rpt", Set.of("rpt-role"), Set.of(), Set.of(), Map.of(), true, false);
            iam.grantOrDenyPermission(new IamPermission(
                    "p-rpt", IamPermission.PrincipalType.ROLE, "rpt-role", "*",
                    IamResourceType.REPORT, "r1", Set.of("read"), IamPermission.Effect.ALLOW,
                    null, "test", 0L, null), "test");
            assertEquals(McpProfile.ANALYST,
                    McpAccessPolicy.deriveDefaultProfile(McpServerContext.TransportKind.HTTP, true,
                            iam.summarizePrincipalAccess(rptReader, "default")));

            // 3. Insert-only principal -> derives operator, exposes insert_row, hides update_row/delete_row
            IamPrincipal inserter = new IamPrincipal("ins", Set.of("ins-role"), Set.of(), Set.of(), Map.of(), true, false);
            iam.grantOrDenyPermission(new IamPermission(
                    "p-ins", IamPermission.PrincipalType.ROLE, "ins-role", "*",
                    IamResourceType.TABLE, "inventory:Inventory", Set.of("insert"), IamPermission.Effect.ALLOW,
                    null, "test", 0L, null), "test");
            IamService.PrincipalAccessSummary insSummary = iam.summarizePrincipalAccess(inserter, "default");
            McpAccessPolicy.ResolvedPolicy insPolicy = policy.resolve(
                    McpPolicyConfig.empty(), null, McpServerContext.TransportKind.HTTP, false, true, insSummary, "default");
            assertEquals(McpProfile.OPERATOR, insPolicy.effectiveProfile());
            assertTrue(policy.isToolVisible("insert_row", insPolicy));
            assertFalse(policy.isToolVisible("update_row", insPolicy));
            assertFalse(policy.isToolVisible("delete_row", insPolicy));

            // 4. Delegated non-admin ALTER principal (read+alter only) -> derives readonly (tightest);
            //    and read+write+alter -> capped at operator even if manifest asks for admin
            IamPrincipal alterUser = new IamPrincipal("alt", Set.of("alter-role"), Set.of(), Set.of(), Map.of(), true, false);
            iam.grantOrDenyPermission(new IamPermission(
                    "p-alt", IamPermission.PrincipalType.ROLE, "alter-role", "*",
                    IamResourceType.DATASOURCE, "inventory", Set.of("read", "alter"), IamPermission.Effect.ALLOW,
                    null, "test", 0L, null), "test");
            IamService.PrincipalAccessSummary altSummary = iam.summarizePrincipalAccess(alterUser, "default");
            McpAccessPolicy.ResolvedPolicy altDefault = policy.resolve(
                    McpPolicyConfig.empty(),
                    new McpPolicyConfig(McpProfile.ADMIN, List.of("create_table"), List.of()),
                    McpServerContext.TransportKind.HTTP, false, true, altSummary, "default");
            assertEquals(McpProfile.READONLY, altDefault.effectiveProfile());
            assertFalse(policy.isToolVisible("create_table", altDefault));
            assertDenied(policy.authorizeCall("create_table", json("{}"), altDefault), "PROFILE_EXCLUDED");

            IamPrincipal writeAlterUser = new IamPrincipal("walt", Set.of("walt-role"), Set.of(), Set.of(), Map.of(), true, false);
            iam.grantOrDenyPermission(new IamPermission(
                    "p-walt", IamPermission.PrincipalType.ROLE, "walt-role", "*",
                    IamResourceType.DATASOURCE, "inventory", Set.of("read", "write", "alter"), IamPermission.Effect.ALLOW,
                    null, "test", 0L, null), "test");
            IamService.PrincipalAccessSummary waltSummary = iam.summarizePrincipalAccess(writeAlterUser, "default");
            McpAccessPolicy.ResolvedPolicy waltDefault = policy.resolve(
                    McpPolicyConfig.empty(),
                    new McpPolicyConfig(McpProfile.ADMIN, List.of("create_table"), List.of()),
                    McpServerContext.TransportKind.HTTP, false, true, waltSummary, "default");
            assertEquals(McpProfile.OPERATOR, waltDefault.effectiveProfile());
            assertFalse(policy.isToolVisible("create_table", waltDefault));
            assertDenied(policy.authorizeCall("create_table", json("{}"), waltDefault), "PROFILE_EXCLUDED");

            // Explicit --mcp-profile admin exposes delegated create_table but NEVER escalates to admin-only tools
            McpAccessPolicy.ResolvedPolicy altAdmin = policy.resolve(
                    McpPolicyConfig.ofProfile(McpProfile.ADMIN), null,
                    McpServerContext.TransportKind.HTTP, false, true, altSummary, "default");
            assertTrue(policy.isToolVisible("create_table", altAdmin));
            assertFalse(policy.isToolVisible("create_datasheet", altAdmin));
            assertFalse(policy.isToolVisible("manage_code_workspace", altAdmin));
            assertDenied(policy.authorizeCall("create_datasheet", json("{}"), altAdmin), "RBAC_FORBIDDEN");

            // 5. JWT "*" with DB explicit DENY must NOT short-circuit to FULL_ADMIN
            IamPrincipal starJwt = new IamPrincipal("star", Set.of("star-role"), Set.of("*"), Set.of(), Map.of(), true, false);
            iam.grantOrDenyPermission(new IamPermission(
                    "p-star-deny-write", IamPermission.PrincipalType.ROLE, "star-role", "*",
                    IamResourceType.DATASOURCE, "*", Set.of("write"), IamPermission.Effect.DENY,
                    null, "test", 0L, null), "test");
            IamService.PrincipalAccessSummary starDenied = iam.summarizePrincipalAccess(starJwt, "default");
            assertFalse(starDenied.admin(), "JWT '*' with explicit DENY must not return FULL_ADMIN");
            assertTrue(starDenied.canReadAnyData());
            assertFalse(starDenied.canInsertAnyData());
            assertFalse(starDenied.canUpdateAnyData());
            assertFalse(starDenied.canDeleteAnyData());

            // 6. JWT control-plane write claims must NOT grant canWriteAnyData
            IamPrincipal sysWriteJwt = new IamPrincipal("sysw", Set.of(), Set.of(
                    "table:site:system:Hooks:insert",
                    "datasource:site:system:write"), Set.of(), Map.of(), true, false);
            IamService.PrincipalAccessSummary sysWriteSum = iam.summarizePrincipalAccess(sysWriteJwt, "default");
            assertFalse(sysWriteSum.canInsertAnyData());
            assertFalse(sysWriteSum.canUpdateAnyData());
            assertFalse(sysWriteSum.canDeleteAnyData());

            // 7. JWT table/update/view/form/report/app/endpoint claims honor explicit DB DENY
            IamPrincipal granularJwt = new IamPrincipal("gran", Set.of("gran-role"), Set.of(
                    "table:inventory:Inventory:update",
                    "update:u1:write",
                    "view:v1:write",
                    "form:f1:write",
                    "report:r1:alter",
                    "application:a1:alter",
                    "endpoint:GET:/items:invoke"), Set.of(), Map.of(), true, false);
            iam.grantOrDenyPermission(new IamPermission(
                    "p-gran-d1", IamPermission.PrincipalType.ROLE, "gran-role", "*",
                    IamResourceType.TABLE, "inventory:Inventory", Set.of("update"), IamPermission.Effect.DENY,
                    null, "test", 0L, null), "test");
            iam.grantOrDenyPermission(new IamPermission(
                    "p-gran-d2", IamPermission.PrincipalType.ROLE, "gran-role", "*",
                    IamResourceType.UPDATE, "u1", Set.of("write"), IamPermission.Effect.DENY,
                    null, "test", 0L, null), "test");
            iam.grantOrDenyPermission(new IamPermission(
                    "p-gran-d3", IamPermission.PrincipalType.ROLE, "gran-role", "*",
                    IamResourceType.VIEW, "v1", Set.of("write"), IamPermission.Effect.DENY,
                    null, "test", 0L, null), "test");
            iam.grantOrDenyPermission(new IamPermission(
                    "p-gran-d4", IamPermission.PrincipalType.ROLE, "gran-role", "*",
                    IamResourceType.FORM, "f1", Set.of("write"), IamPermission.Effect.DENY,
                    null, "test", 0L, null), "test");
            iam.grantOrDenyPermission(new IamPermission(
                    "p-gran-d5", IamPermission.PrincipalType.ROLE, "gran-role", "*",
                    IamResourceType.REPORT, "r1", Set.of("alter"), IamPermission.Effect.DENY,
                    null, "test", 0L, null), "test");
            iam.grantOrDenyPermission(new IamPermission(
                    "p-gran-d6", IamPermission.PrincipalType.ROLE, "gran-role", "*",
                    IamResourceType.APPLICATION, "a1", Set.of("alter"), IamPermission.Effect.DENY,
                    null, "test", 0L, null), "test");
            iam.grantOrDenyPermission(new IamPermission(
                    "p-gran-d7", IamPermission.PrincipalType.ROLE, "gran-role", "*",
                    IamResourceType.ENDPOINT, "GET:/items", Set.of("invoke"), IamPermission.Effect.DENY,
                    null, "test", 0L, null), "test");
            IamService.PrincipalAccessSummary granSum = iam.summarizePrincipalAccess(granularJwt, "default");
            assertFalse(granSum.canUpdateAnyData());
            assertFalse(granSum.canExecuteAnyUpdate());
            assertFalse(granSum.canWriteAnyView());
            assertFalse(granSum.canWriteAnyForm());
            assertFalse(granSum.canAlterAnyReport());
            assertFalse(granSum.canAlterAnyApp());
            assertFalse(granSum.canInvokeAnyEndpoint());

            // 8. DB DATASOURCE:write grants canDeleteAnyData even when DATASOURCE:delete is denied;
            //    DB DATASOURCE:delete alone grants canDeleteAnyDatasource, NOT canDeleteAnyData
            IamPrincipal dsWriteUser = new IamPrincipal("dsw", Set.of("dsw-role"), Set.of(), Set.of(), Map.of(), true, false);
            iam.grantOrDenyPermission(new IamPermission(
                    "p-dsw-allow", IamPermission.PrincipalType.ROLE, "dsw-role", "*",
                    IamResourceType.DATASOURCE, "inventory", Set.of("write"), IamPermission.Effect.ALLOW,
                    null, "test", 0L, null), "test");
            iam.grantOrDenyPermission(new IamPermission(
                    "p-dsw-deny-dsdel", IamPermission.PrincipalType.ROLE, "dsw-role", "*",
                    IamResourceType.DATASOURCE, "inventory", Set.of("delete"), IamPermission.Effect.DENY,
                    null, "test", 0L, null), "test");
            IamService.PrincipalAccessSummary dswSum = iam.summarizePrincipalAccess(dsWriteUser, "default");
            assertTrue(dswSum.canDeleteAnyData());
            assertFalse(dswSum.canDeleteAnyDatasource());

            IamPrincipal dsDelUser = new IamPrincipal("dsd", Set.of("dsd-role"), Set.of(), Set.of(), Map.of(), true, false);
            iam.grantOrDenyPermission(new IamPermission(
                    "p-dsd-allow", IamPermission.PrincipalType.ROLE, "dsd-role", "*",
                    IamResourceType.DATASOURCE, "inventory", Set.of("delete"), IamPermission.Effect.ALLOW,
                    null, "test", 0L, null), "test");
            IamService.PrincipalAccessSummary dsdSum = iam.summarizePrincipalAccess(dsDelUser, "default");
            assertFalse(dsdSum.canDeleteAnyData());
            assertTrue(dsdSum.canDeleteAnyDatasource());
        }
    }

    @Test
    void siteConfigParsesMcpFlagsWithCliEnvSysPropPrecedence() {
        Properties props = new Properties();
        props.setProperty("datasheet.mcp.profile", "readonly");
        props.setProperty("datasheet.mcp.tools.allow", "manage_report");
        props.setProperty("datasheet.mcp.tools.deny", "query_sql");

        SiteConfig fromProps = SiteConfig.from(new String[0], Map.of(), props);
        assertEquals(McpProfile.READONLY, fromProps.mcpPolicy().profile());
        assertEquals(List.of("manage_report"), fromProps.mcpPolicy().allowTools());
        assertEquals(List.of("query_sql"), fromProps.mcpPolicy().denyTools());

        SiteConfig fromEnv = SiteConfig.from(new String[0], Map.of(
                "DATASHEET_MCP_PROFILE", "analyst",
                "DATASHEET_MCP_TOOLS_ALLOW", "insert_row, update_row",
                "DATASHEET_MCP_TOOLS_DENY", "delete_row"), props);
        assertEquals(McpProfile.ANALYST, fromEnv.mcpPolicy().profile());
        assertEquals(List.of("insert_row", "update_row"), fromEnv.mcpPolicy().allowTools());
        assertEquals(List.of("delete_row"), fromEnv.mcpPolicy().denyTools());

        SiteConfig fromCli = SiteConfig.from(new String[]{
                "--mcp-profile", "operator",
                "--mcp-tools-allow=create_table",
                "--mcp-tools-deny", "manage_report"
        }, Map.of("DATASHEET_MCP_PROFILE", "readonly"), props);
        assertEquals(McpProfile.OPERATOR, fromCli.mcpPolicy().profile());
        assertEquals(List.of("create_table"), fromCli.mcpPolicy().allowTools());
        assertEquals(List.of("manage_report"), fromCli.mcpPolicy().denyTools());

        assertThrows(IllegalArgumentException.class,
                () -> SiteConfig.from(new String[]{"--mcp-profile", "bogus"}, Map.of(), new Properties()));
    }

    private static void assertDenied(McpAccessPolicy.AuthorizationDecision decision, String expectedReason) {
        assertFalse(decision.allowed(), "Expected denial (" + expectedReason + ") but got allow");
        assertEquals(expectedReason, decision.reasonCode(), "Unexpected reason: " + decision);
    }

    private static JsonNode json(String raw) {
        try {
            return JsonSupport.MAPPER.readTree(raw);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static Map<String, Map<String, Object>> indexByName(List<Map<String, Object>> list) {
        Map<String, Map<String, Object>> map = new java.util.LinkedHashMap<>();
        for (Map<String, Object> item : list) {
            map.put(String.valueOf(item.get("name")), item);
        }
        return map;
    }

    @SuppressWarnings("unchecked")
    private static List<String> actionEnumOf(Map<String, Object> desc) {
        Map<String, Object> actionProp = (Map<String, Object>) propertiesOf(desc).get("action");
        return (List<String>) actionProp.get("enum");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> propertiesOf(Map<String, Object> desc) {
        Map<String, Object> schema = (Map<String, Object>) desc.get("inputSchema");
        return (Map<String, Object>) schema.get("properties");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> annotationsOf(Map<String, Object> desc) {
        return (Map<String, Object>) desc.get("annotations");
    }
}
