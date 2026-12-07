package com.ome.benchmark;

import com.ome.engine.MatchResult;
import com.ome.engine.MatchingEngine;
import com.ome.engine.model.Order;
import com.ome.engine.model.Side;
import com.ome.engine.util.IdGenerator;
import com.ome.persistence.JdbcCommandJournal;
import com.ome.sequencer.CommandJournal;
import com.ome.sequencer.OrderCommand;
import com.ome.sequencer.SymbolSequencer;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * One command through the sequencer and back, as the API does it: submit, wait for the result.
 * Shows what the thread handoff and the write-ahead journal cost on top of the bare engine.
 *
 * <ul>
 *   <li>{@code none}: no journal; pure handoff cost.</li>
 *   <li>{@code h2-memory}: journal INSERT into in-memory H2 (JDBC overhead, no disk).</li>
 *   <li>{@code h2-file}: journal INSERT into an H2 file, auto-commit per command, as in dev.</li>
 * </ul>
 */
@State(Scope.Benchmark)
@BenchmarkMode({Mode.Throughput, Mode.SampleTime})
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 2, time = 1)
@Measurement(iterations = 4, time = 1)
@Fork(value = 1, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
public class SequencerBenchmark {

    private static final String SYMBOL = "BTC-USD";
    private static final String SCHEMA = """
            CREATE TABLE command_journal (symbol VARCHAR(32) NOT NULL, seq BIGINT NOT NULL, ts BIGINT NOT NULL,
              command_type VARCHAR(8) NOT NULL, order_id BIGINT NOT NULL, account_id VARCHAR(64), side VARCHAR(4),
              order_type VARCHAR(8), time_in_force VARCHAR(4), price BIGINT, quantity BIGINT, order_ts BIGINT,
              PRIMARY KEY (symbol, seq))""";

    @Param({"none", "h2-memory", "h2-file"})
    public String journal;


    SymbolSequencer sequencer;
    private SingleConnectionDataSource dataSource;
    private Path tempDir;
    private long nextId;

    @Setup(Level.Iteration)
    public void setUp() throws IOException {
        CommandJournal commandJournal = switch (journal) {
            case "none" -> CommandJournal.NONE;
            case "h2-memory" -> jdbcJournal("jdbc:h2:mem:bench-" + UUID.randomUUID());
            case "h2-file" -> {
                tempDir = Files.createTempDirectory("ome-bench");
                yield jdbcJournal("jdbc:h2:file:" + tempDir.resolve("journal").toAbsolutePath().toString().replace('\\', '/'));
            }
            default -> throw new IllegalArgumentException(journal);
        };
        sequencer = new SymbolSequencer(new MatchingEngine(SYMBOL, new IdGenerator(), () -> 0L), 10_000,
                commandJournal, System::currentTimeMillis);
        nextId = 1;
    }

    /** One persistent connection: an in-memory H2 database lives exactly as long as it stays open. */
    private CommandJournal jdbcJournal(String url) {
        dataSource = new SingleConnectionDataSource(url, "sa", "", true);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute(SCHEMA);
        return new JdbcCommandJournal(jdbc);
    }

    @TearDown(Level.Iteration)
    public void tearDown() {
        sequencer.shutdown(Duration.ofSeconds(10));
        if (dataSource != null) {
            dataSource.destroy();
            dataSource = null;
        }
        if (tempDir != null) {
            try (var files = Files.walk(tempDir)) {
                files.sorted((a, b) -> b.compareTo(a)).forEach(p -> p.toFile().delete());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            tempDir = null;
        }
    }

    /** Place + cancel round trip (2 commands), keeping the book empty. */
    @Benchmark
    public MatchResult placeAndCancelRoundTrip() {
        long id = nextId++;
        sequencer.submit(new OrderCommand.Place(Order.limit(id, "bench", SYMBOL, Side.BUY, 5_000_000, 100, 0))).join();
        return sequencer.submit(new OrderCommand.Cancel(SYMBOL, id)).join();
    }
}
