package uk.gov.hmcts.reform.deedpoll.conformance;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Asserts the Helm chart and the application configuration still agree about where secrets arrive.
 *
 * <p>Every check here exists because the corresponding mistake is <strong>silent in a deployed
 * environment and invisible locally</strong>. {@code spring.config.import} is prefixed
 * {@code optional:}, deliberately, so that a local run with nothing mounted starts -- which also
 * means a pod whose chart mounts the vault at a path the import does not name starts perfectly
 * happily, falls back to every {@code application.yaml} default, and reports a database it cannot
 * reach. That surfaces as a 503 from readiness looking like an infrastructure fault, several layers
 * away from the one-word chart typo that caused it.
 *
 * <p>The sibling {@code hmcts/deed-poll-web} pins the same agreement in
 * {@code src/deployment-chart.test.ts}, for the same reason and after the same surprise.
 * {@code docs/plans/jenkins-pipeline-cutover.md} is the change these guard.
 */
class DeploymentChartConformanceTest {

    private static final Path CHART_DIR = Path.of("charts/deed-poll-api");
    private static final Path APPLICATION_YAML = Path.of("src/main/resources/application.yaml");
    private static final Path AGENT_CONFIG = Path.of("lib/applicationinsights.json");
    private static final Path JENKINSFILE = Path.of("Jenkinsfile_CNP");
    private static final String RETENTION = "NOTIFY_DOCUMENT_RETENTION_WEEKS";

    /**
     * A Notify value with prod's own id in the {@code prod} branch and the non-prod one in the other (2026-11-11).
     */
    private static final Pattern PROD_OWN_ID = Pattern.compile(
        "\\{\\{ if eq \\.Values\\.global\\.environment `prod` }}"
            + "([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\{\\{ else }}"
            + "([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\{\\{ end }}");

    /**
     * {@code spring.config.import: "optional:configtree:/mnt/secrets/<segment>/"}.
     */
    private static final Pattern CONFIGTREE = Pattern.compile("configtree:/mnt/secrets/([^/\"\\s]+)/");

    /**
     * {@code "${file:/mnt/secrets/<segment>/app-insights-connection-string}"}.
     */
    private static final Pattern AGENT_SECRET_FILE =
        Pattern.compile("\\$\\{file:/mnt/secrets/([^/}]+)/([^}]+)}");

    @Test
    @DisplayName("the chart is named {product}-{component}, as helmInstall resolves it from Jenkinsfile_CNP")
    void chartNameMatchesPipelineIdentity() throws IOException {
        String jenkinsfile = read(JENKINSFILE);

        String product = groovyString(jenkinsfile, "product");
        String component = groovyString(jenkinsfile, "component");

        assertThat(CHART_DIR.getFileName())
            .as("helmInstall looks for charts/${product}-${component}, so a rename here is a failed deploy")
            .hasToString(product + "-" + component);
        assertThat(chart().get("name"))
            .as("Chart.yaml name must match its directory")
            .isEqualTo(product + "-" + component);
    }

    @Test
    @DisplayName("the chart mounts the vault at the path spring.config.import reads")
    void vaultMountPathMatchesConfigtreeImport() throws IOException {
        String importedSegment = firstGroup(CONFIGTREE, read(APPLICATION_YAML),
            "application.yaml declares no configtree import of /mnt/secrets");

        assertThat(keyVaults().keySet())
            .as("the java chart mounts each keyVaults key at /mnt/secrets/<key>/, and the configtree "
                + "import names exactly one path, so a second vault would be mounted and never read")
            .containsExactly(importedSegment);
    }

    @Test
    @DisplayName("the Application Insights agent reads the same mount, and a secret the chart supplies")
    void agentConfigMatchesChart() throws IOException {
        Matcher matcher = AGENT_SECRET_FILE.matcher(read(AGENT_CONFIG));
        assertThat(matcher.find())
            .as("lib/applicationinsights.json should read its connection string from the vault mount")
            .isTrue();
        String segment = matcher.group(1);
        String secretName = matcher.group(2);

        assertThat(keyVaults()).as("the agent reads /mnt/secrets/%s/, which no keyVaults key mounts", segment)
            .containsKey(segment);
        assertThat(secretNames(segment))
            .as("the agent reads a file the chart does not fetch, so telemetry would go nowhere")
            .contains(secretName);
        assertThat(aliasOf(segment, secretName))
            .as("%s must stay un-aliased: an alias makes it an environment variable instead of the file "
                + "the agent and the configtree import both read", secretName)
            .isNull();
    }

    @Test
    @DisplayName("every secret alias the chart sets is a placeholder application.yaml actually reads")
    void everySecretAliasIsRead() throws IOException {
        String applicationYaml = read(APPLICATION_YAML);
        List<String> unread = new ArrayList<>();

        keyVaults().forEach((vault, secrets) -> secrets.forEach(secret -> {
            String alias = (String) secret.get("alias");
            if (alias != null && !applicationYaml.contains("${" + alias)) {
                unread.add(alias);
            }
        }));

        assertThat(unread)
            .as("an alias nothing reads is either a typo or a leftover -- the property it was meant to "
                + "supply silently keeps its default")
            .isEmpty();
    }

    @Test
    @DisplayName("every plain environment value the chart sets is a placeholder application.yaml reads")
    void everyEnvironmentValueIsRead() throws IOException {
        String applicationYaml = read(APPLICATION_YAML);

        assertThat(environment().keySet())
            .isNotEmpty()
            .allSatisfy(name -> assertThat(applicationYaml)
                .as("the chart sets %s, which application.yaml never reads", name)
                .contains("${" + name));
    }

    @Test
    @DisplayName("no values.template.yaml: it would overwrite the chart defaults rather than override them")
    void overrideTemplatesAreEnvironmentScoped() {
        assertThat(CHART_DIR.resolve("values.template.yaml"))
            .as("the pipeline renders values.template.yaml over values.yaml, discarding every default in "
                + "it -- including keyVaults. Name it values.${environment}.template.yaml, which renders "
                + "to its own file and is appended to helm's -f list instead")
            .doesNotExist();
        assertThat(CHART_DIR.resolve("values.aat.template.yaml"))
            .as("aat is where this service first deploys; without an override template the pipeline "
                + "cannot set the image or the ingress host")
            .exists();
    }

    @Test
    void storageGuardReceivesTheDeploymentEnvironment() throws IOException {
        assertThat(environment()).containsEntry("ENVIRONMENT_NAME", "{{ .Values.global.environment }}");
        assertThat(read(APPLICATION_YAML)).contains("environment-name: ${ENVIRONMENT_NAME:}");
    }

    @Test
    @DisplayName("prod inherits no non-prod Notify identifier: each renders a placeholder, nothing, or its own id")
    void prodInheritsNoNonProdNotifyIdentifier() throws IOException {
        Map<String, Object> notify = new TreeMap<>(environment());
        notify.keySet().removeIf(name -> !name.startsWith("NOTIFY_"));
        notify.remove(RETENTION);   // a number of weeks, not an identifier: retentionIsOneNumberEverywhere

        // A plain DEED_POLL_PLACEHOLDER is a template no environment has yet, so prod's too. Since 2026-11-11 prod's
        // own Notify service exists, and a template may carry a prod id of its own: it must differ from the non-prod
        // one, because a prod Live key cannot use another service's template.
        assertThat(notify).isNotEmpty().allSatisfy((name, value) -> assertThat(String.valueOf(value))
            .as("%s is a non-prod value; prod must render it as DEED_POLL_PLACEHOLDER, empty or its own id", name)
            .satisfiesAnyOf(
                v -> assertThat(v).isEqualTo("DEED_POLL_PLACEHOLDER"),
                v -> assertThat(v).startsWith("{{ if eq .Values.global.environment `prod` }}DEED_POLL_PLACEHOLDER"
                    + "{{ else }}"),
                v -> assertThat(v).startsWith("{{ if ne .Values.global.environment `prod` }}")
                    .doesNotContain("{{ else }}"),
                v -> {
                    Matcher own = PROD_OWN_ID.matcher(v);
                    assertThat(own.matches()).as("prod's own id, then the non-prod one").isTrue();
                    assertThat(own.group(1)).as("prod's id differs from the non-prod one")
                        .isNotEqualTo(own.group(2));
                }));
    }

    @Test
    @DisplayName("prod gets the cdam store: DocumentStoreEnvironmentGuard refuses the filesystem one there")
    void prodUsesTheCdamStore() throws IOException {
        assertThat(environment()).containsEntry("DOCUMENT_STORE",
            "{{ if eq .Values.global.environment `prod` }}cdam{{ else }}filesystem{{ end }}");
    }

    @Test
    @DisplayName("the document retention is one whole number of weeks Notify accepts, prod included")
    void retentionIsOneNumberEverywhere() throws IOException {
        // Steve, 2026-11-11: 26 weeks in every environment until the Delivery Manager's settings own the number.
        assertThat(String.valueOf(environment().get(RETENTION))).isEqualTo("26");
    }

    @ParameterizedTest
    @ValueSource(strings = {"values.yaml", "values.aat.template.yaml", "values.preview.template.yaml"})
    @DisplayName("no values file sets STAFF_GATE_MODE, retired with report mode: it would read as a switch that "
        + "still works")
    void noValuesFileSetsTheRetiredStaffGateMode(String file) throws IOException {
        assertThat(read(CHART_DIR.resolve(file)))
            .as("%s must not set STAFF_GATE_MODE: the caseworker staff rule has no mode since OWASP plan 01 "
                + "Task 12, so the setting would do nothing", file)
            .doesNotContain("STAFF_GATE_MODE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"values.yaml", "values.aat.template.yaml", "values.preview.template.yaml"})
    @DisplayName("no values file activates application deletion: the worker and the SDK's Retain and Dispose task are "
        + "switched on per environment in flux, after the rollout evidence, never in the chart")
    void noValuesFileActivatesApplicationDeletion(String file) throws IOException {
        assertThat(read(CHART_DIR.resolve(file)))
            .as("%s must not set the application deletion switches: activation is a per-environment flux change "
                + "after docs/APPLICATION-DELETION.md's rehearsal, and a preview would act on AAT's database", file)
            .doesNotContain("APPLICATION_DELETION_WORKER_ENABLED")
            .doesNotContain("CCD_DECENTRALISEDRUNTIME_RETAINANDDISPOSE_MODE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"values.yaml", "values.aat.template.yaml", "values.preview.template.yaml"})
    @DisplayName("no values file sets the document deletion sweep or its budget: the yaml defaults hold everywhere")
    void noValuesFileConfiguresDocumentDeletion(String file) throws IOException {
        assertThat(read(CHART_DIR.resolve(file)))
            .as("%s must not set DOCUMENT_DELETION_*: the recovery sweep only resumes admitted requests and is on by "
                + "default, and switching it off leaves them InProgress; a budget change is a reviewed yaml change",
                file)
            .doesNotContain("DOCUMENT_DELETION_");
    }

    @Test
    @DisplayName("document deletion's recovery sweep is on by default, and is not application deletion's switch")
    void documentDeletionRecoveryDefaultsOn() throws IOException {
        assertThat(read(APPLICATION_YAML))
            .contains("enabled: ${DOCUMENT_DELETION_RECOVERY_ENABLED:true}")
            .contains("request-budget: ${DOCUMENT_DELETION_REQUEST_BUDGET:20s}")
            .contains("lease: ${DOCUMENT_DELETION_RECOVERY_LEASE:PT2M}");
    }

    @Test
    @DisplayName("application deletion is off unless configured: the worker defaults false and the SDK task off")
    void applicationDeletionDefaultsOff() throws IOException {
        assertThat(read(APPLICATION_YAML))
            .contains("enabled: ${APPLICATION_DELETION_WORKER_ENABLED:false}")
            .contains("mode: ${CCD_DECENTRALISEDRUNTIME_RETAINANDDISPOSE_MODE:off}");
    }

    @Test
    @DisplayName("prod creates no cases until it is re-enabled separately; every other environment can")
    void prodCreatesNoCases() throws IOException {
        assertThat(environment()).containsEntry("CASE_CREATION_ENABLED",
            "{{ if eq .Values.global.environment `prod` }}false{{ else }}true{{ end }}");
    }

    @Test
    @DisplayName("every environment's reference serials start at 50001, and so does a deployment that forgets to say")
    void referenceSerialsStartAtTheFloor() throws IOException {
        assertThat(environment()).containsEntry("REFERENCE_SERIAL_FLOOR", "50001");
        assertThat(read(APPLICATION_YAML)).contains("reference-serial-floor: ${REFERENCE_SERIAL_FLOOR:50001}");
    }

    @Test
    @DisplayName("prod converts through docmosis.platform.hmcts.net; every other environment through its own host")
    void eachEnvironmentConvertsThroughItsOwnDocmosisHost() throws IOException {
        assertThat(environment()).containsEntry("DOCMOSIS_URL",
            "{{ if eq .Values.global.environment `prod` }}https://docmosis.platform.hmcts.net{{ else }}"
                + "https://docmosis.{{ .Values.global.environment }}.platform.hmcts.net{{ end }}");
        assertThat(aliasOf("deed-poll", "docmosis-access-key")).isEqualTo("DOCMOSIS_ACCESS_KEY");
    }

    @Test
    @SuppressWarnings("unchecked")
    void previewNamesItsEnvironmentExplicitly() throws IOException {
        Map<String, Object> values = new Yaml().loadAs(
            read(CHART_DIR.resolve("values.preview.template.yaml")), Map.class);
        Map<String, Object> java = (Map<String, Object>) values.get("java");
        Map<String, Object> environment = (Map<String, Object>) java.get("environment");
        assertThat(environment).containsEntry("ENVIRONMENT_NAME", "preview");
    }

    @Test
    void citizenConfirmationTemplateIsSetOutsideProdOnly() throws IOException {
        // Non-prod's template (Steve, 2026-12-13). Prod has none yet, so it stays unprovisioned and skips.
        assertThat(read(CHART_DIR.resolve("values.yaml"))).contains(
            "NOTIFY_TEMPLATE_CITIZEN_CONFIRMATION: '{{ if eq .Values.global.environment `prod` }}"
                + "DEED_POLL_PLACEHOLDER{{ else }}2569180c-cceb-440f-b280-e0c9577683f9{{ end }}'");
    }

    @Test
    void fourSheetGazetteTemplateKeepsTheIdsFourSheetBatchesWereSentWith() throws IOException {
        // A batch sent with four sheets is resent as sent, under the template it was sent with (plan 20261215).
        assertThat(environment()).containsEntry("NOTIFY_TEMPLATE_GAZETTE_FOUR_SHEETS",
            "{{ if eq .Values.global.environment `prod` }}0d9e83bf-b128-43e7-a800-a7a18b42d3b4{{ else }}"
                + "00596d55-0954-427d-ac95-d049166a1fab{{ end }}");
        // The three-sheet templates (Steve, 2026-12-15): never the four-sheet ones, which lack minors_spreadsheet.
        assertThat(environment()).containsEntry("NOTIFY_TEMPLATE_GAZETTE",
            "{{ if eq .Values.global.environment `prod` }}dfaf7a34-4b5f-4ee4-b1f5-c2bbc354a690{{ else }}"
                + "475e0aab-ac81-417a-9dde-2e05ee6a3034{{ end }}");
    }

    @Test
    @SuppressWarnings("unchecked")
    void previewTurnsOffTheTimersThatWouldActOnAatData() throws IOException {
        // A preview runs against AAT's database before merge, so its sweep and Master email jobs must not run.
        Map<String, Object> values = new Yaml().loadAs(
            read(CHART_DIR.resolve("values.preview.template.yaml")), Map.class);
        Map<String, Object> java = (Map<String, Object>) values.get("java");
        Map<String, Object> environment = (Map<String, Object>) java.get("environment");
        assertThat(environment)
            .containsEntry("REFERRAL_UNASSIGN_ENABLED", "false")
            .containsEntry("MASTER_EMAILS_ENABLED", "false")
            .containsEntry("CITIZEN_CONFIRMATION_DRAIN_ENABLED", "false");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> chart() throws IOException {
        return new Yaml().loadAs(read(CHART_DIR.resolve("Chart.yaml")), Map.class);
    }

    /**
     * The chart's {@code java.keyVaults} block: vault name to its list of secrets.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, List<Map<String, Object>>> keyVaults() throws IOException {
        Map<String, Object> java = javaValues();
        Map<String, Map<String, Object>> vaults =
            (Map<String, Map<String, Object>>) java.get("keyVaults");
        assertThat(vaults).as("charts/deed-poll-api/values.yaml declares no keyVaults block").isNotNull();

        Map<String, List<Map<String, Object>>> secretsByVault = new LinkedHashMap<>();
        vaults.forEach((vault, body) ->
            secretsByVault.put(vault, (List<Map<String, Object>>) body.get("secrets")));
        return secretsByVault;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> environment() throws IOException {
        Map<String, Object> environment = (Map<String, Object>) javaValues().get("environment");
        return environment == null ? Map.of() : environment;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> javaValues() throws IOException {
        Map<String, Object> values = new Yaml().loadAs(read(CHART_DIR.resolve("values.yaml")), Map.class);
        Map<String, Object> java = (Map<String, Object>) values.get("java");
        assertThat(java).as("values.yaml must key its overrides on the java subchart").isNotNull();
        return java;
    }

    private static List<String> secretNames(String vault) throws IOException {
        return keyVaults().get(vault).stream().map(secret -> (String) secret.get("name")).toList();
    }

    private static String aliasOf(String vault, String secretName) throws IOException {
        return keyVaults().get(vault).stream()
            .filter(secret -> secretName.equals(secret.get("name")))
            .findFirst()
            .map(secret -> (String) secret.get("alias"))
            .orElse(null);
    }

    /**
     * Reads {@code def <name> = "value"} out of the Jenkinsfile.
     */
    private static String groovyString(String jenkinsfile, String name) {
        return firstGroup(Pattern.compile("def\\s+" + name + "\\s*=\\s*\"([^\"]+)\""), jenkinsfile,
            "Jenkinsfile_CNP declares no " + name);
    }

    @Test
    @DisplayName("the payment stand-in is off in every environment the chart deploys to")
    void paymentStandInIsOffEverywhere() throws IOException {
        assertThat(environment()).containsEntry("CITIZEN_PAYMENT_STAND_IN", "false");
        assertThat(read(APPLICATION_YAML)).contains("stand-in: ${CITIZEN_PAYMENT_STAND_IN:false}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"values.aat.template.yaml", "values.preview.template.yaml"})
    @DisplayName("no override template sets the payment stand-in: values.yaml's one expression is the only place")
    void noOverrideTemplateSetsThePaymentStandIn(String file) throws IOException {
        assertThat(read(CHART_DIR.resolve(file))).doesNotContain("CITIZEN_PAYMENT_STAND_IN");
    }

    @Test
    @DisplayName("the GOV.UK Pay key arrives only from the vault, and application.yaml defaults it to nothing")
    void govUkPayKeyComesFromTheVaultOnly() throws IOException {
        assertThat(aliasOf("deed-poll", "govuk-pay-api-key")).isEqualTo("GOVUK_PAY_API_KEY");
        assertThat(environment()).doesNotContainKey("GOVUK_PAY_API_KEY");
        assertThat(read(APPLICATION_YAML)).contains("api-key: ${GOVUK_PAY_API_KEY:}");
    }

    @Test
    @DisplayName("GOV.UK Pay's return URL is web's page outside prod, and empty in prod")
    void govUkPayReturnUrlIsEmptyInProd() throws IOException {
        assertThat(environment()).containsEntry("CITIZEN_PAYMENT_RETURN_URL",
            "{{ if eq .Values.global.environment `prod` }}{{ else }}https://deed-poll-web.{{ .Values.global.environment "
                + "}}.platform.hmcts.net/payment-return{{ end }}");
        assertThat(environment()).containsEntry("GOVUK_PAY_URL", "https://publicapi.payments.service.gov.uk");
    }

    @ParameterizedTest
    @ValueSource(strings = {"values.aat.template.yaml", "values.preview.template.yaml"})
    @DisplayName("no override template sets a GOV.UK Pay value: values.yaml is the only place")
    void noOverrideTemplateSetsGovUkPay(String file) throws IOException {
        assertThat(read(CHART_DIR.resolve(file))).doesNotContain("GOVUK_PAY", "CITIZEN_PAYMENT_RETURN_URL");
    }

    private static String firstGroup(Pattern pattern, String haystack, String describeFailure) {
        Matcher matcher = pattern.matcher(haystack);
        assertThat(matcher.find()).as(describeFailure).isTrue();
        return matcher.group(1);
    }

    private static String read(Path path) throws IOException {
        assertThat(path)
            .as("expected to run from the project directory, where %s is; working directory is %s",
                path, Path.of("").toAbsolutePath())
            .exists();
        return Files.readString(path);
    }
}
