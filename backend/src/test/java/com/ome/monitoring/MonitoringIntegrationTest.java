package com.ome.monitoring;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Metrics and health as Prometheus and an orchestrator see them, after real API traffic. Also
 * guarantees the Grafana dashboard and the alert rules only reference metrics that exist: a
 * renamed metric would otherwise silently empty a panel or blind an alert.
 */
@SpringBootTest
@AutoConfigureObservability // Spring Boot disables metric exporters in tests unless asked
@AutoConfigureMockMvc
class MonitoringIntegrationTest {

    private static final Path ROOT = Path.of("..");
    private static final Pattern REFERENCED_METRIC = Pattern.compile(
            "\\b(ome_[a-z0-9_]+|http_server_requests_seconds_[a-z]+|jvm_[a-z0-9_]+|process_[a-z0-9_]+|hikaricp_[a-z0-9_]+)\\b");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;

    private String alice;
    private String bob;

    @BeforeEach
    void login() throws Exception {
        alice = token("alice", "alice123");
        bob = token("bob", "bob123");
    }

    @AfterEach
    void cleanUp() throws Exception {
        for (String user : new String[]{alice, bob}) {
            for (JsonNode o : body(get("/api/orders").param("limit", "500"), user)) {
                mvc.perform(delete("/api/orders/" + o.get("orderId").asLong()).header("Authorization", "Bearer " + user));
            }
        }
    }

    @Test
    void tradingActivityShowsUpInPrometheusMetrics() throws Exception {
        Map<String, Double> before = scrape();

        place(alice, "SELL", "50000", "0.1");
        place(bob, "BUY", "50000", "0.1");                                   // 1 trade
        long resting = place(alice, "BUY", "49000", "0.1").at("/order/orderId").asLong();
        mvc.perform(delete("/api/orders/" + resting).header("Authorization", "Bearer " + alice))
                .andExpect(status().isOk());                                  // 1 user cancel

        Map<String, Double> after = scrape();
        String btc = "symbol=\"BTC-USD\"";

        assertThat(delta(before, after, "ome_orders_accepted_total", btc, "type=\"LIMIT\"")).isEqualTo(3);
        assertThat(delta(before, after, "ome_trades_total", btc)).isEqualTo(1);
        assertThat(delta(before, after, "ome_orders_cancelled_total", btc, "reason=\"USER_REQUESTED\"")).isEqualTo(1);
        assertThat(delta(before, after, "ome_sequencer_commands_total", btc)).isEqualTo(4);
        assertThat(delta(before, after, "ome_engine_match_seconds_count", btc, "command=\"place\"")).isEqualTo(3);
        assertThat(delta(before, after, "ome_engine_match_seconds_count", btc, "command=\"cancel\"")).isEqualTo(1);
        assertThat(delta(before, after, "ome_sequencer_journal_seconds_count", btc, "command=\"place\"")).isEqualTo(3);
        assertThat(value(after, "ome_sequencer_queue_size", btc)).isZero();
        assertThat(value(after, "ome_sequencer_journal_failures_total", btc)).isZero(); // exists before any failure
        assertThat(after.keySet()).anyMatch(k -> k.startsWith("ome_engine_match_seconds_bucket{")); // histogram for p99
        assertThat(after.keySet()).anyMatch(k -> k.startsWith("http_server_requests_seconds_bucket{") && k.contains("uri=\"/api/orders\""));
        assertThat(after.keySet()).anyMatch(k -> k.startsWith("ome_projection_lag"));
        assertThat(after.keySet()).anyMatch(k -> k.contains("application=\"order-matching-engine\""));
    }

    @Test
    void everyMetricUsedByTheDashboardAndAlertsExists() throws Exception {
        // Create the lazily registered series (timers, counters per symbol/reason) first.
        place(alice, "SELL", "50000", "0.1");
        place(bob, "BUY", "50000", "0.1");
        long id = place(alice, "BUY", "49000", "0.1").at("/order/orderId").asLong();
        mvc.perform(delete("/api/orders/" + id).header("Authorization", "Bearer " + alice));

        Set<String> exposed = new TreeSet<>();
        scrape().keySet().forEach(k -> exposed.add(k.replaceAll("\\{.*", "")));

        Set<String> referenced = new TreeSet<>();
        for (Path file : new Path[]{
                ROOT.resolve("monitoring/prometheus/alerts.yml"),
                ROOT.resolve("monitoring/grafana/dashboards/ome-overview.json")}) {
            Matcher m = REFERENCED_METRIC.matcher(Files.readString(file));
            while (m.find()) {
                referenced.add(m.group(1));
            }
        }

        assertThat(referenced).as("sanity: the files really reference metrics").hasSizeGreaterThan(10);
        assertThat(exposed).as("metrics referenced by dashboards/alerts but not exposed").containsAll(referenced);
    }

    @Test
    void healthReportsTheEngineAndProbesAreAvailable() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components.engine.status").value("UP"))
                .andExpect(jsonPath("$.components.engine.details.symbols['BTC-USD'].running").value(true))
                .andExpect(jsonPath("$.components.engine.details.projectionLag").isNumber())
                .andExpect(jsonPath("$.components.db.status").value("UP"));
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
    }

    @Test
    void prometheusEndpointNeedsNoTokenButOtherActuatorEndpointsDo() throws Exception {
        mvc.perform(get("/actuator/prometheus")).andExpect(status().isOk());
        mvc.perform(get("/actuator/metrics")).andExpect(status().isUnauthorized());
    }

    // ---------------------------------------------------------------- helpers

    /** Parses the Prometheus text format into "name{labels}" → value. */
    private Map<String, Double> scrape() throws Exception {
        String text = mvc.perform(get("/actuator/prometheus")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        Map<String, Double> samples = new HashMap<>();
        for (String line : text.split("\n")) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            int split = line.lastIndexOf(' ');
            samples.put(line.substring(0, split), Double.parseDouble(line.substring(split + 1)));
        }
        return samples;
    }

    /** Sum of all samples of a metric whose labels contain every given label (missing = 0). */
    private static double value(Map<String, Double> samples, String metric, String... labels) {
        return samples.entrySet().stream()
                .filter(e -> e.getKey().equals(metric) || e.getKey().startsWith(metric + "{"))
                .filter(e -> {
                    for (String l : labels) {
                        if (!e.getKey().contains(l)) {
                            return false;
                        }
                    }
                    return true;
                })
                .mapToDouble(Map.Entry::getValue).sum();
    }

    private static double delta(Map<String, Double> before, Map<String, Double> after, String metric, String... labels) {
        return value(after, metric, labels) - value(before, metric, labels);
    }

    private JsonNode place(String token, String side, String price, String qty) throws Exception {
        String res = mvc.perform(post("/api/orders").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"symbol\":\"BTC-USD\",\"side\":\"%s\",\"type\":\"LIMIT\",\"price\":\"%s\",\"quantity\":\"%s\"}"
                                .formatted(side, price, qty)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(res);
    }

    private JsonNode body(org.springframework.test.web.servlet.RequestBuilder request, String token) throws Exception {
        var builder = (org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder) request;
        return json.readTree(mvc.perform(builder.header("Authorization", "Bearer " + token))
                .andReturn().getResponse().getContentAsString());
    }

    private String token(String user, String password) throws Exception {
        String res = mvc.perform(post("/api/auth/token").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(user, password)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(res).get("accessToken").asText();
    }
}
