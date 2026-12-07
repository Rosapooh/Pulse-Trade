package com.ome.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Static checks on the deployment files (compose, nginx, Dockerfiles, Prometheus, Grafana, CI).
 * They can't replace building the images, but they catch what usually breaks a deployment:
 * ports, hostnames and paths that disagree between files, missing health checks, secrets with
 * defaults, containers running as root, and known nginx pitfalls.
 */
class InfrastructureConfigTest {

    private static final Path ROOT = Path.of("..");
    private static Map<String, Object> compose;
    private static Map<String, Object> services;
    private static String nginx;

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void load() throws IOException {
        compose = yaml("docker-compose.yml");
        services = (Map<String, Object>) compose.get("services");
        nginx = read("frontend/nginx.conf");
    }

    private static String read(String path) throws IOException {
        return Files.readString(ROOT.resolve(path));
    }

    private static Map<String, Object> yaml(String path) throws IOException {
        return new Yaml().load(read(path));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> service(String name) {
        return (Map<String, Object>) services.get(name);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> env(String service) {
        return (Map<String, Object>) service(service).get("environment");
    }

    @SuppressWarnings("unchecked")
    private static List<String> ports(String service) {
        return (List<String>) service(service).getOrDefault("ports", List.of());
    }

    /** The application's HTTP port, from application.yml (default ${PORT:${SERVER_PORT:8080}}). */
    private static String backendPort() throws IOException {
        Matcher m = Pattern.compile("port: \\$\\{(?:PORT:\\$\\{)?SERVER_PORT:(\\d+)}").matcher(read("backend/src/main/resources/application.yml"));
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    // ---------------------------------------------------------------- render (single service)

    @Nested
    class Render {

        @Test
        void blueprintBuildsTheSingleServiceImageWithADatabaseAndSecrets() throws IOException {
            String blueprint = read("render.yaml");
            assertThat(blueprint).contains("dockerfilePath: ./render.Dockerfile", "healthCheckPath: /actuator/health",
                    "property: connectionString", "generateValue: true", "value: health,info", "value: never");
            assertThat(blueprint).doesNotContainPattern("PASSWORD\\s+value:"); // passwords are never committed
        }

        @Test
        void imageServesTheWebsiteAndConvertsTheDatabaseUrl() throws IOException {
            assertThat(read("render.Dockerfile")).contains("COPY --from=web /web/dist backend/src/main/resources/static",
                    "COPY deploy/render/start.sh");
            assertThat(read("deploy/render/start.sh")).contains("export DB_URL=\"jdbc:postgresql://");
            assertThat(read(".dockerignore")).doesNotContainPattern("(?m)^frontend/$"); // the image build needs it
            assertThat(read("backend/src/main/java/com/ome/config/SecurityConfig.java"))
                    .contains("\"/\", \"/index.html\", \"/assets/**\", \"/favicon.svg\"");
        }
    }

    // ---------------------------------------------------------------- compose

    @Nested
    class Compose {

        @Test
        void hasTheWholeStack() {
            assertThat(services).containsOnlyKeys("postgres", "backend", "frontend", "prometheus", "grafana");
        }

        @Test
        @SuppressWarnings("unchecked")
        void startsInDependencyOrderOnHealthNotJustOnStart() {
            Map<String, Object> backendDeps = (Map<String, Object>) service("backend").get("depends_on");
            Map<String, Object> frontendDeps = (Map<String, Object>) service("frontend").get("depends_on");
            assertThat((Map<String, Object>) backendDeps.get("postgres")).containsEntry("condition", "service_healthy");
            assertThat((Map<String, Object>) frontendDeps.get("backend")).containsEntry("condition", "service_healthy");
            assertThat(service("postgres")).containsKey("healthcheck");
        }

        @Test
        void secretsHaveNoDefaultsAndFailFastWhenMissing() {
            assertThat(env("postgres").get("POSTGRES_PASSWORD").toString()).startsWith("${DB_PASSWORD:?");
            assertThat(env("backend").get("DB_PASSWORD").toString()).startsWith("${DB_PASSWORD:?");
            assertThat(env("backend").get("JWT_SECRET").toString()).startsWith("${JWT_SECRET:?");
            assertThat(env("backend").get("OME_SECURITY_USERS_0_PASSWORD").toString()).startsWith("${OME_USER_0_PASSWORD:?");
            assertThat(env("grafana").get("GF_SECURITY_ADMIN_PASSWORD").toString()).startsWith("${GRAFANA_ADMIN_PASSWORD:?");
        }

        @Test
        void backendTalksToThePostgresServiceAndDatabase() {
            assertThat(env("backend")).containsEntry("SPRING_PROFILES_ACTIVE", "prod");
            assertThat(env("backend").get("DB_URL").toString())
                    .isEqualTo("jdbc:postgresql://postgres:5432/" + env("postgres").get("POSTGRES_DB"));
        }

        @Test
        void onlyNginxIsReachableFromOtherMachines() {
            for (String internal : List.of("postgres", "backend", "prometheus", "grafana")) {
                assertThat(ports(internal)).as(internal).allMatch(p -> p.startsWith("127.0.0.1:"));
            }
            assertThat(ports("frontend")).singleElement().satisfies(p -> assertThat(p).doesNotStartWith("127.0.0.1"));
        }

        @Test
        void thirdPartyImagesArePinned() {
            for (String name : List.of("postgres", "prometheus", "grafana")) {
                String image = service(name).get("image").toString();
                assertThat(image).as(name).contains(":").doesNotEndWith(":latest");
            }
        }

        @Test
        void browserOriginMatchesThePublishedNginxPort() {
            // FRONTEND_ORIGIN feeds CORS + WebSocket allowed origins; it must be the URL users open.
            assertThat(env("backend").get("FRONTEND_ORIGIN").toString()).isEqualTo("${PUBLIC_URL:-http://localhost}");
            assertThat(ports("frontend")).containsExactly("${HTTP_PORT:-80}:8080"); // default port 80 ↔ http://localhost
        }

        @Test
        void givesTheEngineTimeToDrainOnShutdown() {
            assertThat(service("backend").get("stop_grace_period").toString()).isEqualTo("30s");
        }

        @Test
        void exampleEnvFileDefinesEveryRequiredVariable() throws IOException {
            String example = read(".env.example");
            Matcher m = Pattern.compile("\\$\\{([A-Z0-9_]+):\\?").matcher(read("docker-compose.yml"));
            while (m.find()) {
                assertThat(example).as(m.group(1)).containsPattern("(?m)^" + m.group(1) + "=");
            }
            // bcrypt hashes contain '$': they must be single-quoted or compose would interpolate them.
            assertThat(example).containsPattern("(?m)^OME_USER_0_PASSWORD='\\{bcrypt}\\$2a\\$");
        }
    }

    // ---------------------------------------------------------------- nginx

    @Nested
    class Nginx {

        @Test
        void proxiesToTheBackendServiceAndPort() throws IOException {
            assertThat(nginx).contains("server backend:" + backendPort() + ";");
            assertThat(nginx).containsPattern("location /api/ \\{[^}]*proxy_pass http://ome-backend;");
            assertThat(nginx).containsPattern("location /ws \\{[^}]*proxy_pass http://ome-backend;");
        }

        /**
         * Regression (found on the first real `docker compose up`): a proxied location without
         * "proxy_set_header Host" sends the upstream name as Host; Tomcat rejected it with 400.
         */
        @Test
        void everyProxiedLocationForwardsTheHostHeader() {
            Matcher m = Pattern.compile("location [^{]+\\{([^}]*)}").matcher(nginx);
            int proxied = 0;
            while (m.find()) {
                if (m.group(1).contains("proxy_pass")) {
                    proxied++;
                    assertThat(m.group(1)).as("location block").contains("proxy_set_header Host $host;");
                }
            }
            assertThat(proxied).isEqualTo(3); // /api/, /ws, /actuator/health
            assertThat(nginx).doesNotContainPattern("upstream [a-z0-9-]*_"); // underscores are invalid in hostnames
        }

        @Test
        void forwardsTheWebSocketUpgrade() {
            String ws = block("location /ws");
            assertThat(ws).contains("proxy_http_version 1.1;")
                    .contains("proxy_set_header Upgrade $http_upgrade;")
                    .contains("proxy_set_header Connection $connection_upgrade;");
            assertThat(nginx).contains("map $http_upgrade $connection_upgrade");
        }

        @Test
        void listensOnThePortComposePublishes() {
            assertThat(nginx).contains("listen 8080;");
            assertThat(ports("frontend").getFirst()).endsWith(":8080");
        }

        @Test
        void keepsMetricsPrivateButHealthPublic() {
            assertThat(block("location /actuator/")).contains("return 404;");
            assertThat(block("location = /actuator/health")).contains("proxy_pass http://ome-backend;");
        }

        @Test
        void servesTheSpaWithFallbackAndAContainerHealthEndpoint() {
            assertThat(block("location / ")).contains("try_files $uri /index.html;");
            assertThat(block("location = /healthz")).contains("return 200");
        }

        @Test
        void noLocationUsesAddHeaderWhichWouldDropTheSecurityHeaders() {
            // nginx gotcha: any add_header in a location discards ALL inherited server-level add_header.
            Matcher m = Pattern.compile("location [^{]+\\{([^}]*)}").matcher(nginx);
            while (m.find()) {
                assertThat(m.group(1)).as("location block").doesNotContain("add_header");
            }
            assertThat(nginx).contains("X-Content-Type-Options").contains("Content-Security-Policy");
        }

        @Test
        void declaresUtf8SoNonAsciiTextRendersCorrectly() {
            assertThat(nginx).contains("charset utf-8;");
        }

        @Test
        void contentSecurityPolicyAllowsTheWebSocket() {
            assertThat(nginx).containsPattern("connect-src 'self' ws: wss:");
        }

        private String block(String header) {
            int start = nginx.indexOf(header);
            assertThat(start).as(header).isNotNegative();
            return nginx.substring(start, nginx.indexOf('}', start));
        }
    }

    // ---------------------------------------------------------------- Dockerfiles

    @Nested
    class Dockerfiles {

        @Test
        void backendImageIsMultiStageNonRootWithHealthCheck() throws IOException {
            String df = read("backend/Dockerfile");
            assertThat(df).containsPattern("FROM maven:[^\\s]+ AS build");
            assertThat(df).containsPattern("(?m)^FROM eclipse-temurin:\\d+-jre"); // JRE, not JDK, at runtime
            assertThat(df).containsPattern("(?m)^USER ome$");
            assertThat(df).contains("HEALTHCHECK").contains("/actuator/health/liveness");
            assertThat(df).contains("EXPOSE " + backendPort());
            assertThat(df).contains("exec java"); // PID 1 gets SIGTERM → graceful drain
        }

        @Test
        void backendImageUsesTheProjectsJavaVersionAndJarName() throws IOException {
            String pom = read("pom.xml");
            Matcher java = Pattern.compile("<java.version>(\\d+)</java.version>").matcher(pom);
            Matcher version = Pattern.compile("<artifactId>order-matching-engine</artifactId>\\s*<version>([^<]+)</version>").matcher(pom);
            assertThat(java.find()).isTrue();
            assertThat(version.find()).isTrue();
            String df = read("backend/Dockerfile");
            assertThat(df).contains("eclipse-temurin-" + java.group(1)).contains("eclipse-temurin:" + java.group(1) + "-jre");
            assertThat(df).contains("backend/target/backend-" + version.group(1) + ".jar");
        }

        @Test
        void frontendImageRunsUnprivilegedNginxWithOurConfig() throws IOException {
            String df = read("frontend/Dockerfile");
            assertThat(df).contains("FROM nginxinc/nginx-unprivileged:");
            assertThat(df).contains("COPY nginx.conf /etc/nginx/conf.d/default.conf");
            assertThat(df).containsPattern("(?m)^USER nginx$");
            assertThat(df).contains("HEALTHCHECK").contains("/healthz");
            assertThat(df).contains("npm ci");
        }

        /**
         * Regression (found on the first real `docker compose up`): in Alpine images "localhost"
         * resolves to ::1 first, nginx listens on IPv4 only, so a localhost health check is refused
         * and the container is marked unhealthy although it serves traffic fine.
         */
        @Test
        void healthChecksUseTheIpv4LoopbackNotLocalhost() throws IOException {
            for (String dockerfile : List.of("backend/Dockerfile", "frontend/Dockerfile")) {
                // The instruction plus any "\"-continued lines (LF or CRLF line endings).
                Matcher m = Pattern.compile("HEALTHCHECK(?:[^\\r\\n]*\\\\\\r?\\n)*[^\\r\\n]*").matcher(read(dockerfile));
                assertThat(m.find()).as(dockerfile).isTrue();
                assertThat(m.group()).as(dockerfile).contains("http://127.0.0.1:").doesNotContain("localhost");
            }
        }

        @Test
        void buildContextsExcludeSecretsAndBuildOutput() throws IOException {
            assertThat(read(".dockerignore")).contains(".env").contains("**/target/").contains("**/node_modules/").contains("**/data/");
            assertThat(read("frontend/.dockerignore")).contains("node_modules/").contains(".env");
        }
    }

    // ---------------------------------------------------------------- Prometheus & Grafana

    @Nested
    class Monitoring {

        @Test
        @SuppressWarnings("unchecked")
        void prometheusScrapesTheBackendActuatorEndpoint() throws IOException {
            Map<String, Object> prom = yaml("monitoring/prometheus/prometheus.yml");
            Map<String, Object> job = ((List<Map<String, Object>>) prom.get("scrape_configs")).getFirst();
            assertThat(job).containsEntry("metrics_path", "/actuator/prometheus");
            List<String> targets = (List<String>) ((List<Map<String, Object>>) job.get("static_configs")).getFirst().get("targets");
            assertThat(targets).containsExactly("backend:" + backendPort());
            for (String rules : (List<String>) prom.get("rule_files")) {
                assertThat(ROOT.resolve("monitoring/prometheus").resolve(rules)).exists();
            }
        }

        @Test
        @SuppressWarnings("unchecked")
        void everyAlertHasASeverityAndASummary() throws IOException {
            Map<String, Object> alerts = yaml("monitoring/prometheus/alerts.yml");
            List<Map<String, Object>> rules = (List<Map<String, Object>>)
                    ((List<Map<String, Object>>) alerts.get("groups")).getFirst().get("rules");
            assertThat(rules).hasSizeGreaterThanOrEqualTo(5);
            for (Map<String, Object> rule : rules) {
                assertThat(rule).containsKeys("alert", "expr", "labels", "annotations");
                assertThat((Map<String, Object>) rule.get("labels")).containsKey("severity");
                assertThat((Map<String, Object>) rule.get("annotations")).containsKey("summary");
            }
        }

        @Test
        void everyRunbookLinkInTheAlertsPointsToARealSection() throws IOException {
            String operations = read("docs/operations.md");
            Matcher m = Pattern.compile("runbook: \"docs/operations\\.md#([a-z-]+)\"").matcher(read("monitoring/prometheus/alerts.yml"));
            int links = 0;
            while (m.find()) {
                links++;
                assertThat(operations).as("runbook section #" + m.group(1)).containsPattern("(?m)^### " + m.group(1) + "$");
            }
            assertThat(links).isGreaterThanOrEqualTo(4);
        }

        @Test
        @SuppressWarnings("unchecked")
        void dashboardUsesTheProvisionedDatasourceAndEveryPanelHasAQuery() throws IOException {
            Map<String, Object> ds = yaml("monitoring/grafana/provisioning/datasources/prometheus.yml");
            String uid = ((List<Map<String, Object>>) ds.get("datasources")).getFirst().get("uid").toString();
            JsonNode dashboard = new ObjectMapper().readTree(ROOT.resolve("monitoring/grafana/dashboards/ome-overview.json").toFile());
            assertThat(dashboard.get("panels")).hasSizeGreaterThanOrEqualTo(10);
            for (JsonNode panel : dashboard.get("panels")) {
                assertThat(panel.at("/datasource/uid").asText()).as(panel.get("title").asText()).isEqualTo(uid);
                assertThat(panel.get("targets")).isNotEmpty();
                panel.get("targets").forEach(t -> assertThat(t.get("expr").asText()).isNotBlank());
            }
        }

        @Test
        @SuppressWarnings("unchecked")
        void grafanaMountsTheProvisioningAndDashboardFolders() throws IOException {
            List<String> volumes = (List<String>) service("grafana").get("volumes");
            assertThat(volumes).contains("./monitoring/grafana/provisioning:/etc/grafana/provisioning:ro");
            Map<String, Object> provider = yaml("monitoring/grafana/provisioning/dashboards/dashboards.yml");
            String path = ((Map<String, Object>) ((List<Map<String, Object>>) provider.get("providers")).getFirst()
                    .get("options")).get("path").toString();
            assertThat(volumes).contains("./monitoring/grafana/dashboards:" + path + ":ro");
        }
    }

    // ---------------------------------------------------------------- CI

    @Nested
    class Ci {

        @Test
        @SuppressWarnings("unchecked")
        void pipelineRunsAllGatesAndTheDockerStack() throws IOException {
            Map<String, Object> ci = yaml(".github/workflows/ci.yml");
            Map<String, Object> jobs = (Map<String, Object>) ci.get("jobs");
            assertThat(jobs).containsKeys("backend", "frontend", "docker");
            String text = read(".github/workflows/ci.yml");
            assertThat(text).contains("mvn -B verify")                       // tests + coverage gates
                    .contains("npm run typecheck").contains("npm run coverage").contains("npm run build")
                    .contains("docker compose up -d --build --wait")
                    .contains("-Pload")                                       // load test through nginx
                    .contains("docker compose down -v");
            assertThat((List<String>) ((Map<String, Object>) jobs.get("docker")).get("needs")).containsExactly("backend", "frontend");
        }

        @Test
        void pipelineUsesTheProjectsJavaAndNodeVersions() throws IOException {
            String ci = read(".github/workflows/ci.yml");
            Matcher java = Pattern.compile("<java.version>(\\d+)</java.version>").matcher(read("pom.xml"));
            assertThat(java.find()).isTrue();
            assertThat(ci).contains("java-version: \"" + java.group(1) + "\"");
            assertThat(read("frontend/package.json")).contains("\"@types/node\": \"^22");
            assertThat(ci).contains("node-version: \"22\"");
            assertThat(read("frontend/Dockerfile")).contains("FROM node:22-");
        }
    }
}
