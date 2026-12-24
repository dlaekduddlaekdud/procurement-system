package com.dayoung.procurement.closing.repository;

import com.dayoung.procurement.closing.domain.CloseAccrualSnapshot;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

public class CloseAccrualSnapshotRepositoryImpl implements CloseAccrualSnapshotRepositoryCustom {

	private static final int BATCH_SIZE = 1000;
	private static final String INSERT_SQL = """
			insert into close_accrual_snapshot (close_run_id, purchase_order_line_id, balance_amount, currency)
			values (?, ?, ?, ?)
			""";

	private final JdbcTemplate jdbcTemplate;

	public CloseAccrualSnapshotRepositoryImpl(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	// IDENTITY 키는 JPA가 INSERT를 묶지 못해 한 건마다 DB를 왕복하므로 JDBC 배치로 저장한다.
	@Override
	public void insertAll(List<CloseAccrualSnapshot> snapshots) {
		jdbcTemplate.batchUpdate(INSERT_SQL, snapshots, BATCH_SIZE, (statement, snapshot) -> {
			statement.setLong(1, snapshot.getCloseRun().getId());
			statement.setLong(2, snapshot.getPurchaseOrderLine().getId());
			statement.setBigDecimal(3, snapshot.getBalanceAmount());
			statement.setString(4, snapshot.getCurrency());
		});
	}
}
