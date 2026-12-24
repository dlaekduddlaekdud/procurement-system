package com.dayoung.procurement.benchmark;

import com.dayoung.procurement.ProcurementApplication;
import com.dayoung.procurement.closing.application.CloseService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

public class MonthlyCloseBenchmark {

	private static final String BENCHMARK_DATABASE = "procurement_bench";
	private static final int WARM_UP_ROUNDS = 1;
	private static final int MEASURED_ROUNDS = 5;

	private final CloseService closeService;
	private final RepositoryTimer timer;
	private final JdbcTemplate jdbcTemplate;

	private MonthlyCloseBenchmark(ConfigurableApplicationContext context) {
		this.closeService = context.getBean(CloseService.class);
		this.timer = context.getBean(RepositoryTimer.class);
		this.jdbcTemplate = context.getBean(JdbcTemplate.class);
	}

	public static void main(String[] args) throws IOException {
		try (ConfigurableApplicationContext context = new SpringApplicationBuilder(ProcurementApplication.class)
				// SecurityConfig가 웹 환경을 요구하므로 외부와 겹치지 않는 임의 포트로 띄운다.
				.run("--server.port=0", "--server.address=127.0.0.1")) {
			MonthlyCloseBenchmark benchmark = new MonthlyCloseBenchmark(context);
			benchmark.requireBenchmarkDatabase();
			if (args.length == 1) {
				Files.write(Path.of(args[0]), benchmark.run());
			}
		}
	}

	private void requireBenchmarkDatabase() {
		String database = jdbcTemplate.queryForObject("select database()", String.class);
		if (!BENCHMARK_DATABASE.equals(database)) {
			throw new IllegalStateException("측정용 DB가 아니어서 중단합니다: " + database);
		}
	}

	private List<String> run() {
		List<String> rows = new ArrayList<>();
		rows.add("round,period,aggregate_ms,save_ms,hold_ms,total_ms,snapshots,balance");
		for (int round = 1 - WARM_UP_ROUNDS; round <= MEASURED_ROUNDS; round++) {
			resetClosing();
			for (int month = 1; month <= 12; month++) {
				rows.add(measure(round, "2018%02d".formatted(month)));
			}
			System.out.println("완료한 회차: " + round);
		}
		return rows;
	}

	private void resetClosing() {
		// DELETE는 purge 작업이 다음 회차에 남아 측정에 섞이므로 TRUNCATE를 쓴다.
		jdbcTemplate.execute("truncate table close_accrual_snapshot");
		jdbcTemplate.execute("truncate table close_hold_snapshot");
		jdbcTemplate.update("delete from close_run");
		jdbcTemplate.update("delete from close_period");
	}

	private String measure(int round, String period) {
		timer.reset();
		long startedAt = System.nanoTime();
		Long closeRunId = closeService.closeAutomatically(period);
		double totalMillis = (System.nanoTime() - startedAt) / 1_000_000.0;

		double aggregateMillis = timer.millis("AccrualEntryRepository.findOutstandingBalancesThrough");
		double saveMillis = timer.millis("CloseAccrualSnapshotRepository.insertAll");
		double holdMillis = timer.millis("MatchResultRepository.findAllByStatusIn")
				+ timer.millis("CloseHoldSnapshotRepository.saveAll");
		return jdbcTemplate.queryForObject("""
				select count(*), coalesce(sum(balance_amount), 0)
				from close_accrual_snapshot
				where close_run_id = ?
				""",
				(resultSet, rowNumber) -> String.format(Locale.ROOT, "%d,%s,%.1f,%.1f,%.1f,%.1f,%d,%s",
						round, period, aggregateMillis, saveMillis, holdMillis, totalMillis,
						resultSet.getLong(1), resultSet.getBigDecimal(2).toPlainString()),
				closeRunId);
	}
}
