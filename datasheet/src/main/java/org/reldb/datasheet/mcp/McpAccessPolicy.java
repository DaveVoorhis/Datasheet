package org.reldb.datasheet.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.iam.IamService.PrincipalAccessSummary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;

/**
 * Central MCP tool profile registry, descriptor narrower, and fail-closed call authorizer.
 *
 * <p>Guarantees:</p>
 * <ul>
 *     <li>Monotonic narrowing: a Datasheet manifest can never widen the resolved Site ceiling
 *         (including unauthenticated {@code --mcp-stdio}'s default {@code operator} profile or an
 *         authenticated non-admin's {@code operator} cap).</li>
 *     <li>Never escalates above IAM/RBAC when authentication is enabled.</li>
 *     <li>Never skips action/argument guards for tools granted via {@code allowTools}: guards stay
 *         active whenever {@code effectiveProfile != ADMIN}, evaluated at
 *         {@code McpProfile.max(effectiveProfile, rule.minProfile())}.</li>
 * </ul>
 */
@Slf4j
public class McpAccessPolicy {

    public static final Set<String> REPORT_READ_ACTIONS = Set.of("list", "get", "preview", "render");
    public static final Set<String> LOOKUP_READ_ACTIONS = Set.of("list", "resolve_options");
    public static final Set<String> TYPE_READ_ACTIONS = Set.of("list", "list_shared", "validate");
    public static final Set<String> FORM_OPERATOR_ACTIONS = Set.of(
            "list", "get", "related_tables", "query_subform", "suggest_write_targets",
            "list_code_behind_plugins", "invoke_event", "save_record", "delete_record");

    /**
     * Tier 3 MCP tools hidden and rejected when {@code --core-only} mode is active.
     */
    public static final Set<String> TIER3_TOOLS = Set.of(
            "manage_form",
            "manage_report",
            "manage_application",
            "translate_derived_definition");

    public record ActionCheckResult(boolean allowed, String action, String detail) {
        public static ActionCheckResult allow() {
            return new ActionCheckResult(true, null, null);
        }

        public static ActionCheckResult deny(String action, String detail) {
            return new ActionCheckResult(false, action, detail);
        }
    }

    public record ToolPolicyRule(
            String canonicalName,
            McpProfile minProfile,
            Predicate<PrincipalAccessSummary> rbacCheck,
            BiFunction<McpProfile, JsonNode, ActionCheckResult> actionCheck,
            BiFunction<McpProfile, Map<String, Object>, Map<String, Object>> descriptorNarrower) {
    }

    public record ResolvedPolicy(
            McpProfile effectiveProfile,
            Set<String> allowedTools,
            Set<String> deniedTools,
            boolean fixedDatasheet,
            boolean authEnabled,
            boolean coreOnly,
            PrincipalAccessSummary rbac,
            String datasheetId) {
    }

    public record AuthorizationDecision(
            boolean allowed,
            String reasonCode,
            String message,
            Map<String, Object> data) {

        public static AuthorizationDecision allow() {
            return new AuthorizationDecision(true, null, null, Map.of());
        }

        public static AuthorizationDecision deny(String reasonCode, String message, Map<String, Object> data) {
            return new AuthorizationDecision(false, reasonCode, message, data == null ? Map.of() : data);
        }
    }

    private static final Map<String, ToolPolicyRule> RULES = buildRules();
    private static final Set<String> KNOWN_TOOL_NAMES = Collections.unmodifiableSet(new LinkedHashSet<>(RULES.keySet()));

    public static Set<String> knownToolNames() {
        return KNOWN_TOOL_NAMES;
    }

    public static void validateConfiguredToolNames(McpPolicyConfig policy, String sourceLabel) {
        if (policy == null || policy.isEmpty()) {
            return;
        }
        for (String name : policy.allowTools()) {
            String canonical = McpToolRegistry.canonicalizeToolName(name);
            if (!KNOWN_TOOL_NAMES.contains(canonical)) {
                log.warn("Unknown MCP tool '{}' in allowTools from {} (ignored until registered)", name, sourceLabel);
            }
        }
        for (String name : policy.denyTools()) {
            String canonical = McpToolRegistry.canonicalizeToolName(name);
            if (!KNOWN_TOOL_NAMES.contains(canonical)) {
                log.warn("Unknown MCP tool '{}' in denyTools from {}", name, sourceLabel);
            }
        }
    }

    public static McpProfile deriveDefaultProfile(
            McpServerContext.TransportKind transport,
            boolean authEnabled,
            PrincipalAccessSummary rbac) {
        if (authEnabled) {
            if (rbac == null) {
                return McpProfile.READONLY;
            }
            if (rbac.admin()) {
                return McpProfile.ADMIN;
            }
            if (rbac.canWriteAnyData()
                    || rbac.canWriteAnyForm()
                    || rbac.canExecuteAnyUpdate()
                    || rbac.canInvokeAnyEndpoint()
                    || rbac.canWriteAnyView()) {
                return McpProfile.OPERATOR;
            }
            if (rbac.canReadAnyReport()
                    || rbac.canReadAnyUpdate()
                    || rbac.canReadAnyView()) {
                return McpProfile.ANALYST;
            }
            return McpProfile.READONLY;
        }
        return transport == McpServerContext.TransportKind.STDIO ? McpProfile.OPERATOR : McpProfile.ADMIN;
    }

    public ResolvedPolicy resolve(
            McpPolicyConfig sitePolicy,
            McpPolicyConfig datasheetPolicy,
            McpServerContext.TransportKind transport,
            boolean fixedDatasheet,
            boolean authEnabled,
            PrincipalAccessSummary rbac,
            String datasheetId) {
        return resolve(sitePolicy, datasheetPolicy, transport, fixedDatasheet, authEnabled, false, rbac, datasheetId);
    }

    public ResolvedPolicy resolve(
            McpPolicyConfig sitePolicy,
            McpPolicyConfig datasheetPolicy,
            McpServerContext.TransportKind transport,
            boolean fixedDatasheet,
            boolean authEnabled,
            boolean coreOnly,
            PrincipalAccessSummary rbac,
            String datasheetId) {
        McpPolicyConfig safeSite = sitePolicy == null ? McpPolicyConfig.empty() : sitePolicy;
        PrincipalAccessSummary safeRbac = rbac != null
                ? rbac
                : (authEnabled ? PrincipalAccessSummary.UNAUTHENTICATED : PrincipalAccessSummary.FULL_ADMIN);

        McpProfile defaultProfile = deriveDefaultProfile(transport, authEnabled, safeRbac);
        McpProfile siteProfile = safeSite.profile() != null ? safeSite.profile() : defaultProfile;

        Set<String> siteAllow = canonicalizeSet(safeSite.allowTools());
        Set<String> siteDeny = canonicalizeSet(safeSite.denyTools());
        Set<String> siteAllowedSet = buildAllowedSet(siteProfile, siteAllow, siteDeny);

        McpProfile effectiveProfile;
        Set<String> effectiveDenied;
        Set<String> effectiveAllowed;

        if (datasheetPolicy == null || datasheetPolicy.isEmpty()) {
            effectiveProfile = siteProfile;
            effectiveDenied = siteDeny;
            effectiveAllowed = siteAllowedSet;
        } else {
            McpProfile dsProfile = datasheetPolicy.profile() != null ? datasheetPolicy.profile() : siteProfile;
            effectiveProfile = McpProfile.min(siteProfile, dsProfile);

            Set<String> dsAllow = canonicalizeSet(datasheetPolicy.allowTools());
            Set<String> dsDeny = canonicalizeSet(datasheetPolicy.denyTools());

            effectiveDenied = new LinkedHashSet<>(siteDeny);
            effectiveDenied.addAll(dsDeny);

            Set<String> dsAllowedSet = buildAllowedSet(effectiveProfile, dsAllow, dsDeny);
            effectiveAllowed = new LinkedHashSet<>(siteAllowedSet);
            effectiveAllowed.retainAll(dsAllowedSet);
            effectiveAllowed.removeAll(effectiveDenied);
        }

        return new ResolvedPolicy(
                effectiveProfile,
                Collections.unmodifiableSet(effectiveAllowed),
                Collections.unmodifiableSet(effectiveDenied),
                fixedDatasheet,
                authEnabled,
                coreOnly,
                safeRbac,
                datasheetId);
    }

    public boolean isToolVisible(String rawToolName, ResolvedPolicy policy) {
        if (rawToolName == null || policy == null) {
            return false;
        }
        String canonical = McpToolRegistry.canonicalizeToolName(rawToolName);
        if (policy.coreOnly() && TIER3_TOOLS.contains(canonical)) {
            return false;
        }
        if ("switch_datasheet".equals(canonical) && policy.fixedDatasheet()) {
            return false;
        }
        ToolPolicyRule rule = RULES.get(canonical);
        if (rule == null) {
            return false;
        }
        if (policy.deniedTools().contains(canonical) || !policy.allowedTools().contains(canonical)) {
            return false;
        }
        return !policy.authEnabled() || rule.rbacCheck().test(policy.rbac());
    }

    public Map<String, Object> projectToolDescriptor(McpToolRegistry.ToolSpec spec, ResolvedPolicy policy) {
        Map<String, Object> base = deepCopyDescriptor(spec.toProtocolMap());
        if (policy == null) {
            return base;
        }
        String canonical = McpToolRegistry.canonicalizeToolName(spec.name());
        ToolPolicyRule rule = RULES.get(canonical);
        if (rule == null) {
            return base;
        }
        if ("switch_datasheet".equals(canonical)) {
            base.put("annotations", readOnlyAnnotations());
            return base;
        }
        if (policy.effectiveProfile() != McpProfile.ADMIN && rule.descriptorNarrower() != null) {
            McpProfile guardProfile = McpProfile.max(policy.effectiveProfile(), rule.minProfile());
            return rule.descriptorNarrower().apply(guardProfile, base);
        }
        return base;
    }

    public AuthorizationDecision authorizeCall(String rawToolName, JsonNode arguments, ResolvedPolicy policy) {
        String canonical = McpToolRegistry.canonicalizeToolName(rawToolName);
        ToolPolicyRule rule = RULES.get(canonical);
        if (rule == null) {
            return AuthorizationDecision.deny(
                    "PROFILE_EXCLUDED",
                    "Tool '" + canonical + "' has no MCP access policy rule",
                    errorData("PROFILE_EXCLUDED", canonical, policy, null, null));
        }

        if (policy.coreOnly() && TIER3_TOOLS.contains(canonical)) {
            return AuthorizationDecision.deny(
                    "CORE_ONLY_MODE",
                    "Tool '" + canonical + "' is disabled in --core-only mode",
                    errorData("CORE_ONLY_MODE", canonical, policy, null, "Tier 3 presentation tool disabled"));
        }

        if ("switch_datasheet".equals(canonical) && policy.fixedDatasheet()) {
            return AuthorizationDecision.deny(
                    "ACTION_NOT_PERMITTED",
                    "Tool 'switch_datasheet' is not permitted on a pinned datasheet MCP session",
                    errorData("ACTION_NOT_PERMITTED", canonical, policy, "switch_datasheet",
                            "MCP session is pinned to datasheet '" + policy.datasheetId() + "'"));
        }

        if (policy.deniedTools().contains(canonical)) {
            return AuthorizationDecision.deny(
                    "TOOL_DENIED",
                    "Tool '" + canonical + "' is explicitly denied by MCP policy",
                    errorData("TOOL_DENIED", canonical, policy, null, null));
        }

        if (!policy.allowedTools().contains(canonical)) {
            Map<String, Object> data = errorData("PROFILE_EXCLUDED", canonical, policy, null, null);
            data.put("requiredProfile", rule.minProfile().wireName());
            return AuthorizationDecision.deny(
                    "PROFILE_EXCLUDED",
                    "Tool '" + canonical + "' is not permitted under active MCP profile '"
                            + policy.effectiveProfile().wireName() + "' (requires '"
                            + rule.minProfile().wireName() + "')",
                    data);
        }

        if (policy.authEnabled() && !rule.rbacCheck().test(policy.rbac())) {
            return AuthorizationDecision.deny(
                    "RBAC_FORBIDDEN",
                    "Forbidden: caller lacks RBAC permission to invoke tool '" + canonical + "'",
                    errorData("RBAC_FORBIDDEN", canonical, policy, null, null));
        }

        if (policy.effectiveProfile() != McpProfile.ADMIN && rule.actionCheck() != null) {
            McpProfile guardProfile = McpProfile.max(policy.effectiveProfile(), rule.minProfile());
            ActionCheckResult check = rule.actionCheck().apply(guardProfile, arguments);
            if (!check.allowed()) {
                Map<String, Object> data = errorData(
                        "ACTION_NOT_PERMITTED", canonical, policy, check.action(), check.detail());
                return AuthorizationDecision.deny(
                        "ACTION_NOT_PERMITTED",
                        "Tool '" + canonical + "' action/arguments not permitted under MCP profile '"
                                + policy.effectiveProfile().wireName() + "': " + check.detail(),
                        data);
            }
        }

        return AuthorizationDecision.allow();
    }

    private static Map<String, Object> errorData(
            String reason,
            String tool,
            ResolvedPolicy policy,
            String action,
            String detail) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("reason", reason);
        data.put("tool", tool);
        if (policy != null) {
            if (policy.effectiveProfile() != null) {
                data.put("activeProfile", policy.effectiveProfile().wireName());
            }
            if (policy.datasheetId() != null) {
                data.put("datasheetId", policy.datasheetId());
            }
        }
        if (action != null && !action.isBlank()) {
            data.put("action", action);
        }
        if (detail != null && !detail.isBlank()) {
            data.put("detail", detail);
        }
        return data;
    }

    private static Set<String> canonicalizeSet(List<String> names) {
        if (names == null || names.isEmpty()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String name : names) {
            if (name != null && !name.isBlank()) {
                out.add(McpToolRegistry.canonicalizeToolName(name.trim().toLowerCase(Locale.ROOT)));
            }
        }
        return Collections.unmodifiableSet(out);
    }

    private static Set<String> buildAllowedSet(McpProfile profile, Set<String> allow, Set<String> deny) {
        Set<String> out = new LinkedHashSet<>();
        for (ToolPolicyRule rule : RULES.values()) {
            if (profile.includes(rule.minProfile())) {
                out.add(rule.canonicalName());
            }
        }
        for (String name : allow) {
            if (RULES.containsKey(name)) {
                out.add(name);
            }
        }
        out.removeAll(deny);
        return out;
    }

    // ==================== Rule Construction ====================

    private static Map<String, ToolPolicyRule> buildRules() {
        Map<String, ToolPolicyRule> m = new LinkedHashMap<>();

        // --- READONLY (11 tools on /mcp & stdio, 10 on fixed-datasheet /datasheets/:dsId/mcp) ---
        add(m, "get_site_info", McpProfile.READONLY, PrincipalAccessSummary::authenticated);
        add(m, "list_datasheets", McpProfile.READONLY, PrincipalAccessSummary::authenticated);
        add(m, "switch_datasheet", McpProfile.READONLY, PrincipalAccessSummary::authenticated);
        add(m, "list_datasources", McpProfile.READONLY, PrincipalAccessSummary::canReadAnyDatasheet);
        add(m, "list_tables", McpProfile.READONLY, p -> p.canReadAnyData() || p.canReadAnyDatasheet());
        add(m, "get_table_schema", McpProfile.READONLY, p -> p.canReadAnyData() || p.canReadAnyView());
        add(m, "list_rows", McpProfile.READONLY, p -> p.canReadAnyData() || p.canReadAnyView());
        add(m, "get_row", McpProfile.READONLY, p -> p.canReadAnyData() || p.canReadAnyView());
        add(m, "query_sql", McpProfile.READONLY, PrincipalAccessSummary::canReadAnyData);
        add(m, "list_updates", McpProfile.READONLY, PrincipalAccessSummary::canReadAnyUpdate);
        add(m, "list_endpoints", McpProfile.READONLY, PrincipalAccessSummary::canReadAnyDatasheet);

        // --- ANALYST (+7 = 18 tools max) ---
        add(m, "translate_derived_definition", McpProfile.ANALYST, p -> p.canReadAnyData() || p.canReadAnyView());

        add(m, "create_derived_datasource", McpProfile.ANALYST,
                p -> p.canReadAnyData() || p.canReadAnyView(),
                (guardProfile, args) -> requireStrictTrueFlag(args, "previewOnly", guardProfile),
                (guardProfile, desc) -> narrowRequiredTrueBoolean(desc, "previewOnly",
                        " [Profile '" + guardProfile.wireName() + "': previewOnly=true required]"));

        add(m, "create_update", McpProfile.ANALYST,
                p -> p.canReadAnyUpdate() && p.canReadAnyData(),
                (guardProfile, args) -> requireStrictTrueFlag(args, "previewOnly", guardProfile),
                (guardProfile, desc) -> narrowRequiredTrueBoolean(desc, "previewOnly",
                        " [Profile '" + guardProfile.wireName() + "': previewOnly=true required]"));

        add(m, "execute_update", McpProfile.ANALYST,
                PrincipalAccessSummary::canReadAnyUpdate,
                (guardProfile, args) -> guardProfile == McpProfile.ANALYST
                        ? requireStrictTrueFlag(args, "dryRun", guardProfile)
                        : ActionCheckResult.allow(),
                (guardProfile, desc) -> guardProfile == McpProfile.ANALYST
                        ? narrowRequiredTrueBoolean(desc, "dryRun", " [Profile 'analyst': dryRun=true required]")
                        : desc);

        add(m, "manage_report", McpProfile.ANALYST,
                PrincipalAccessSummary::canReadAnyReport,
                (guardProfile, args) -> {
                    ActionCheckResult act = requireAllowedAction(args, REPORT_READ_ACTIONS, "manage_report");
                    if (!act.allowed()) {
                        return act;
                    }
                    if (args != null && args.has("outputPath") && !args.get("outputPath").isNull()) {
                        JsonNode outNode = args.get("outputPath");
                        if (!outNode.isTextual() || !outNode.asText().isBlank()) {
                            return ActionCheckResult.deny(
                                    act.action(),
                                    "outputPath file export is disabled under profile '" + guardProfile.wireName() + "'");
                        }
                    }
                    return ActionCheckResult.allow();
                },
                (guardProfile, desc) -> {
                    narrowActionEnum(desc, List.of("list", "get", "preview", "render"));
                    removeOutputPathProperty(desc);
                    appendDescription(desc, " [Profile '" + guardProfile.wireName()
                            + "': read/preview/render only; file export disabled]");
                    desc.put("annotations", readOnlyAnnotations());
                    return desc;
                });

        add(m, "manage_column_lookup", McpProfile.ANALYST,
                PrincipalAccessSummary::canReadAnyData,
                (_, args) -> requireAllowedAction(args, LOOKUP_READ_ACTIONS, "manage_column_lookup"),
                (guardProfile, desc) -> {
                    narrowActionEnum(desc, List.of("list", "resolve_options"));
                    appendDescription(desc, " [Profile '" + guardProfile.wireName() + "': read/resolve actions only]");
                    desc.put("annotations", readOnlyAnnotations());
                    return desc;
                });

        add(m, "manage_datasheet_types", McpProfile.ANALYST,
                PrincipalAccessSummary::canReadAnyDatasheet,
                (_, args) -> requireAllowedAction(args, TYPE_READ_ACTIONS, "manage_datasheet_types"),
                (guardProfile, desc) -> {
                    narrowActionEnum(desc, List.of("list", "list_shared", "validate"));
                    appendDescription(desc, " [Profile '" + guardProfile.wireName() + "': list/validate actions only]");
                    desc.put("annotations", readOnlyAnnotations());
                    return desc;
                });

        // --- OPERATOR (+9 = 27 tools max) ---
        add(m, "insert_row", McpProfile.OPERATOR, PrincipalAccessSummary::canInsertAnyData);
        add(m, "update_row", McpProfile.OPERATOR, PrincipalAccessSummary::canUpdateAnyData);
        add(m, "delete_row", McpProfile.OPERATOR, PrincipalAccessSummary::canDeleteAnyData);
        add(m, "list_pending_changes", McpProfile.OPERATOR, p -> p.canReadAnyData() || p.canWriteAnyData());
        add(m, "get_pending_change", McpProfile.OPERATOR, p -> p.canReadAnyData() || p.canWriteAnyData());
        add(m, "invoke_endpoint", McpProfile.OPERATOR, PrincipalAccessSummary::canInvokeAnyEndpoint);
        add(m, "invoke_rest_action", McpProfile.OPERATOR, PrincipalAccessSummary::canWriteAnyData);
        add(m, "refresh_derived_datasource", McpProfile.OPERATOR, PrincipalAccessSummary::canWriteAnyView);

        add(m, "manage_form", McpProfile.OPERATOR,
                p -> p.canReadAnyForm() || p.canWriteAnyForm(),
                (_, args) -> requireAllowedAction(args, FORM_OPERATOR_ACTIONS, "manage_form"),
                (guardProfile, desc) -> {
                    narrowActionEnum(desc, List.of(
                            "list", "get", "related_tables", "query_subform", "suggest_write_targets",
                            "list_code_behind_plugins", "invoke_event", "save_record", "delete_record"));
                    appendDescription(desc,
                            " [Profile '" + guardProfile.wireName() + "': read and record actions only; form design/delete disabled]");
                    Map<String, Object> ann = new LinkedHashMap<>();
                    ann.put("readOnlyHint", false);
                    ann.put("destructiveHint", true);
                    desc.put("annotations", ann);
                    return desc;
                });

        // --- ADMIN (+36 = 63 tools max) ---
        // Workspace & Backup/Transfer (5)
        add(m, "create_datasheet", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "mount_datasheet", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "backup_datasheet", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "restore_datasheet", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "transfer_datasheet", McpProfile.ADMIN, PrincipalAccessSummary::admin);

        // Datasource Admin (9)
        add(m, "create_sqlite_datasource", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "register_sql_datasource", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "register_rest_datasource", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "register_programmatic_datasource", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "register_file_datasource", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "import_openapi_datasource", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "edit_datasource", McpProfile.ADMIN, PrincipalAccessSummary::canAlterAnySchema);
        add(m, "rename_datasource", McpProfile.ADMIN, p -> p.canAlterAnySchema() || p.canAlterAnyView() || p.admin());
        add(m, "unregister_datasource", McpProfile.ADMIN, PrincipalAccessSummary::canDeleteAnyDatasource);

        // Schema, DDL, Migrations, SQL Views & Procedures (7)
        add(m, "create_table", McpProfile.ADMIN, PrincipalAccessSummary::canAlterAnySchema);
        add(m, "add_column", McpProfile.ADMIN, PrincipalAccessSummary::canAlterAnySchema);
        add(m, "manage_table_schema", McpProfile.ADMIN, p -> p.canAlterAnySchema() || p.canDeleteAnyDatasource());
        add(m, "manage_schema_migrations", McpProfile.ADMIN, p -> p.admin() || p.canReadAnyData());
        add(m, "migrate_database_or_table", McpProfile.ADMIN, p -> p.admin() || p.canAlterAnySchema());
        add(m, "manage_sql_views", McpProfile.ADMIN, p -> p.admin() || p.canAlterAnySchema() || p.canReadAnyData());
        add(m, "manage_stored_procedures", McpProfile.ADMIN, p -> p.admin() || p.canAlterAnySchema() || p.canReadAnyData());

        // Derived View & Update Authoring (4)
        add(m, "update_derived_datasource", McpProfile.ADMIN, PrincipalAccessSummary::canAlterAnyView);
        add(m, "delete_derived_datasource", McpProfile.ADMIN, PrincipalAccessSummary::canAlterAnyView);
        add(m, "update_update", McpProfile.ADMIN, PrincipalAccessSummary::canAlterAnyUpdate);
        add(m, "delete_update", McpProfile.ADMIN, PrincipalAccessSummary::canAlterAnyUpdate);

        // Resource Sharing & Endpoint Authoring (4)
        add(m, "expose_resource", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "discover_peer_resources", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "link_ds_resource", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "manage_endpoint", McpProfile.ADMIN, PrincipalAccessSummary::admin);

        // Code, Hooks, Git, Workers & 2PC (6)
        add(m, "manage_plugin_hook", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "git_file", McpProfile.ADMIN, p -> p.admin() || p.canReadAnyGit());
        add(m, "build_git_artifact", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "manage_workers", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "manage_transactions", McpProfile.ADMIN, PrincipalAccessSummary::admin);
        add(m, "manage_code_workspace", McpProfile.ADMIN, PrincipalAccessSummary::admin);

        // Tier 3 Application Lifecycle (1)
        add(m, "manage_application", McpProfile.ADMIN, p -> p.canReadAnyApp() || p.canAlterAnyApp());

        return Collections.unmodifiableMap(m);
    }

    private static void add(
            Map<String, ToolPolicyRule> map,
            String name,
            McpProfile minProfile,
            Predicate<PrincipalAccessSummary> rbacCheck) {
        map.put(name, new ToolPolicyRule(name, minProfile, rbacCheck, null, null));
    }

    private static void add(
            Map<String, ToolPolicyRule> map,
            String name,
            McpProfile minProfile,
            Predicate<PrincipalAccessSummary> rbacCheck,
            BiFunction<McpProfile, JsonNode, ActionCheckResult> actionCheck,
            BiFunction<McpProfile, Map<String, Object>, Map<String, Object>> descriptorNarrower) {
        map.put(name, new ToolPolicyRule(name, minProfile, rbacCheck, actionCheck, descriptorNarrower));
    }

    // ==================== Fail-Closed Argument Guards ====================

    private static ActionCheckResult requireAllowedAction(JsonNode args, Set<String> allowedActions, String toolName) {
        if (args == null || !args.isObject() || !args.has("action")) {
            return ActionCheckResult.deny(null, "Missing required 'action' string for '" + toolName + "'");
        }
        JsonNode actionNode = args.get("action");
        if (actionNode == null || !actionNode.isTextual()) {
            return ActionCheckResult.deny(null, "'action' must be a non-blank string for '" + toolName + "'");
        }
        String normalized = actionNode.asText().trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return ActionCheckResult.deny(null, "'action' must not be blank for '" + toolName + "'");
        }
        if (!allowedActions.contains(normalized)) {
            return ActionCheckResult.deny(normalized,
                    "Action '" + normalized + "' is not allowed; permitted actions: " + allowedActions);
        }
        return new ActionCheckResult(true, normalized, null);
    }

    private static ActionCheckResult requireStrictTrueFlag(JsonNode args, String flagName, McpProfile guardProfile) {
        if (args == null || !args.isObject() || !args.has(flagName)) {
            return ActionCheckResult.deny(flagName,
                    "'" + flagName + ": true' (JSON boolean) is required under profile '"
                            + guardProfile.wireName() + "'");
        }
        JsonNode flagNode = args.get(flagName);
        if (flagNode == null || !flagNode.isBoolean() || !flagNode.booleanValue()) {
            return ActionCheckResult.deny(flagName,
                    "'" + flagName + "' must be strict JSON boolean true under profile '"
                            + guardProfile.wireName() + "'");
        }
        return ActionCheckResult.allow();
    }

    // ==================== Descriptor Deep-Copy & Narrowing ====================

    private static Map<String, Object> readOnlyAnnotations() {
        Map<String, Object> ann = new LinkedHashMap<>();
        ann.put("readOnlyHint", true);
        ann.put("destructiveHint", false);
        ann.put("idempotentHint", true);
        return ann;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> deepCopyDescriptor(Map<String, Object> src) {
        return (Map<String, Object>) deepCopyValue(src);
    }

    private static Object deepCopyValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((k, v) -> copy.put(String.valueOf(k), deepCopyValue(v)));
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object item : list) {
                copy.add(deepCopyValue(item));
            }
            return copy;
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> narrowRequiredTrueBoolean(
            Map<String, Object> desc, String flagName, String note) {
        Map<String, Object> schema = (Map<String, Object>) desc.computeIfAbsent("inputSchema", _ -> new LinkedHashMap<>());
        Map<String, Object> props = (Map<String, Object>) schema.computeIfAbsent("properties", _ -> new LinkedHashMap<>());
        Map<String, Object> flagProp = (Map<String, Object>) props.computeIfAbsent(flagName, _ -> new LinkedHashMap<>());
        flagProp.put("type", "boolean");
        flagProp.put("enum", List.of(Boolean.TRUE));
        flagProp.put("default", Boolean.TRUE);
        List<String> req = new ArrayList<>((List<String>) schema.getOrDefault("required", List.of()));
        if (!req.contains(flagName)) {
            req.add(flagName);
        }
        schema.put("required", req);
        appendDescription(desc, note);
        desc.put("annotations", readOnlyAnnotations());
        return desc;
    }

    @SuppressWarnings("unchecked")
    private static void narrowActionEnum(Map<String, Object> desc, List<String> allowed) {
        Map<String, Object> schema = (Map<String, Object>) desc.get("inputSchema");
        if (schema == null) {
            return;
        }
        Map<String, Object> props = (Map<String, Object>) schema.get("properties");
        if (props == null) {
            return;
        }
        Map<String, Object> actionProp = (Map<String, Object>) props.get("action");
        if (actionProp != null) {
            actionProp.put("enum", new ArrayList<>(allowed));
        }
    }

    @SuppressWarnings("unchecked")
    private static void removeOutputPathProperty(Map<String, Object> desc) {
        Map<String, Object> schema = (Map<String, Object>) desc.get("inputSchema");
        if (schema == null) {
            return;
        }
        Map<String, Object> props = (Map<String, Object>) schema.get("properties");
        if (props != null) {
            props.remove("outputPath");
        }
        Object reqObj = schema.get("required");
        if (reqObj instanceof List<?> reqList) {
            List<Object> filtered = new ArrayList<>(reqList);
            filtered.remove("outputPath");
            schema.put("required", filtered);
        }
    }

    private static void appendDescription(Map<String, Object> desc, String suffix) {
        String existing = String.valueOf(desc.getOrDefault("description", ""));
        desc.put("description", existing + suffix);
    }
}
