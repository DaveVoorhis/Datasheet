package org.reldb.datasheet;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.iam.IdentityProviderConfig;
import org.reldb.datasheet.iam.JwtVerifier;
import org.reldb.datasheet.server.CellEngineServer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Playwright UI tests for multi-provider sign-in modal, RBAC Administration Console tabs,
 * live grant/revoke workflow, IAM storage status, and capability-filtered sidebar.
 */
class IamAdminUiPlaywrightTest {

    private static final String SECRET = "playwright-iam-admin-secret-at-least-32-bytes";

    private static Playwright playwright;
    private static Browser browser;

    @BeforeAll
    static void launchBrowser() {
        playwright = Playwright.create();
        browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
    }

    @AfterAll
    static void closeBrowser() {
        if (browser != null) browser.close();
        if (playwright != null) playwright.close();
    }

    @Test
    void verifiesProviderLoginModalRbacAdminTabsAndNonAdminSidebarFiltering(@TempDir Path tempDir) throws Exception {
        CellConfig cfg = new CellConfig("cell-ui-iam", "127.0.0.1", 0, tempDir.resolve("cell"), true, null)
                .withAuth(true, SECRET, null, null, "https://ui.issuer", "ds");
        long now = Instant.now().getEpochSecond();
        String adminTok = JwtVerifier.signHs256(SECRET, Map.of(
                "sub", "ui-admin", "iss", "https://ui.issuer", "aud", "ds", "exp", now + 600, "roles", List.of("admin")));
        String readerTok = JwtVerifier.signHs256(SECRET, Map.of(
                "sub", "ui-reader", "iss", "https://ui.issuer", "aud", "ds", "exp", now + 600, "roles", List.of("viewer")));

        try (CellEngineServer server = new CellEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            // Seed one OIDC provider, two forms, and limited grant for role:viewer
            server.getIamService().getRepository().upsertProvider(new IdentityProviderConfig(
                    "keycloak-demo", IdentityProviderConfig.ProviderType.OIDC, "Keycloak SSO", true,
                    "https://sso.example.com/realms/demo", null, null, null, null, null,
                    "datasheet-ui", null, "openid profile email",
                    "sub", "email", "name", "realm_access.roles", List.of(),
                    IdentityProviderConfig.ProvisioningMode.JIT_ACTIVE, false,
                    List.of(), Map.of(), Map.of("preset", "keycloak"), now * 1000L, now * 1000L));

            post(http, base + "/datasheets/default/api/v1/forms", adminTok, Map.of(
                    "id", "visible-form", "title", "Visible Form", "datasourceId", "inventory", "tableName", "Inventory"));
            post(http, base + "/datasheets/default/api/v1/forms", adminTok, Map.of(
                    "id", "secret-form", "title", "Secret Form", "datasourceId", "inventory", "tableName", "Inventory"));
            post(http, base + "/api/v1/iam/permissions", adminTok, Map.of(
                    "principalType", "ROLE", "principalId", "viewer", "datasheetId", "*",
                    "resourceType", "FORM", "resourceId", "visible-form", "actions", List.of("read"), "effect", "ALLOW"));

            // 1. Admin context: verify dynamic SSO button, collapsible token input, and 6-tab RBAC Admin modal
            try (BrowserContext adminCtx = browser.newContext();
                 Page page = adminCtx.newPage()) {
                page.navigate(base + "/");
                assertThat(page.locator("#auth-modal")).isVisible();
                assertThat(page.locator(".auth-provider-btn")).containsText("Sign in with Keycloak SSO");

                // Expand collapsible Bearer token section and sign in as admin
                page.locator("#auth-token-details > summary").click();
                page.locator("#auth-token-input").fill(adminTok);
                page.locator("#auth-save-btn").click();
                assertThat(page.locator("#auth-modal")).isHidden();
                assertThat(page.locator("#auth-status-btn")).containsText("ui-admin");

                // Reopen IAM modal -> click Administer RBAC…
                page.locator("#auth-status-btn").click();
                assertThat(page.locator("#auth-admin-btn")).isVisible();
                page.locator("#auth-admin-btn").click();
                assertThat(page.locator("#iam-admin-modal")).isVisible();

                // Providers tab lists Keycloak SSO
                assertThat(page.locator("#iam-pane-providers")).containsText("keycloak-demo");

                // Users tab loads
                page.locator("[data-iam-tab='users']").click();
                assertThat(page.locator("#iam-pane-users")).containsText("Invite / Create User");

                // Roles & Grants tab: create role, grant permission, then revoke it
                page.locator("[data-iam-tab='roles']").click();
                page.locator("#iam-role-name").fill("qa-role");
                page.locator("#iam-role-create-btn").click();
                assertThat(page.locator("#iam-pane-roles")).containsText("qa-role");

                page.locator("#iam-perm-pid").fill("qa-role");
                page.locator("#iam-perm-rid").fill("inventory");
                page.locator("#iam-perm-save-btn").click();
                assertThat(page.locator("#iam-pane-roles")).containsText("ROLE:qa-role");

                page.locator("tr:has-text('ROLE:qa-role') [data-revoke-perm]").first().click();
                assertThat(page.locator("#iam-admin-status")).containsText("revoked");

                // Storage & Migration tab displays SQLite dialect
                page.locator("[data-iam-tab='storage']").click();
                assertThat(page.locator("#iam-pane-storage")).containsText("SQLITE");

                // Audit Log tab displays events
                page.locator("[data-iam-tab='audit']").click();
                assertThat(page.locator("#iam-pane-audit")).containsText("PERMISSION_GRANTED");
            }

            // 2. Non-admin viewer context: sidebar hides secret-form and hides creation buttons
            try (BrowserContext viewerCtx = browser.newContext();
                 Page vPage = viewerCtx.newPage()) {
                vPage.addInitScript("localStorage.setItem('datasheet.authToken', " + JsonSupport.MAPPER.writeValueAsString(readerTok) + ");");
                vPage.navigate(base + "/");
                assertThat(vPage.locator("#auth-status-btn")).containsText("ui-reader");
                assertThat(vPage.locator("#forms-nav")).containsText("Visible Form");
                String formsText = vPage.locator("#forms-nav").textContent();
                assertNotNull(formsText);
                assertFalse(formsText.contains("Secret Form"), "Non-admin sidebar must hide secret-form: " + formsText);
                assertTrue(vPage.locator("#connect-sql-btn").isHidden(), "Non-admin should not see create SQL datasource button");
                assertTrue(vPage.locator("#add-form-btn").isHidden(), "Non-admin should not see create Form button");
            }
        }
    }

    private static void post(HttpClient http, String url, String bearer, Object body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + bearer)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertTrue(res.statusCode() >= 200 && res.statusCode() < 300,
                "POST " + url + " failed: " + res.statusCode() + " " + res.body());
    }
}
