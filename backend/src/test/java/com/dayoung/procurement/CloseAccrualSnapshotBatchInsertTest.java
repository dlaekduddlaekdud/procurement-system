package com.dayoung.procurement;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.dayoung.procurement.closing.domain.CloseAccrualSnapshot;
import com.dayoung.procurement.closing.domain.ClosePeriod;
import com.dayoung.procurement.closing.domain.CloseRun;
import com.dayoung.procurement.closing.domain.CloseRunTriggerType;
import com.dayoung.procurement.closing.repository.CloseAccrualSnapshotRepository;
import com.dayoung.procurement.closing.repository.ClosePeriodRepository;
import com.dayoung.procurement.closing.repository.CloseRunRepository;
import com.dayoung.procurement.masterdata.domain.Department;
import com.dayoung.procurement.masterdata.domain.Item;
import com.dayoung.procurement.masterdata.domain.Vendor;
import com.dayoung.procurement.masterdata.domain.Warehouse;
import com.dayoung.procurement.masterdata.repository.DepartmentRepository;
import com.dayoung.procurement.masterdata.repository.ItemRepository;
import com.dayoung.procurement.masterdata.repository.VendorRepository;
import com.dayoung.procurement.masterdata.repository.WarehouseRepository;
import com.dayoung.procurement.purchase.application.CreatePurchaseOrderCommand;
import com.dayoung.procurement.purchase.application.CreatePurchaseRequestCommand;
import com.dayoung.procurement.purchase.application.CreatePurchaseRequestLineCommand;
import com.dayoung.procurement.purchase.application.PurchaseOrderService;
import com.dayoung.procurement.purchase.application.PurchaseRequestService;
import com.dayoung.procurement.purchase.domain.PurchaseOrderLine;
import com.dayoung.procurement.purchase.repository.PurchaseOrderLineRepository;
import com.dayoung.procurement.user.domain.AppUser;
import com.dayoung.procurement.user.domain.RoleCode;
import com.dayoung.procurement.user.domain.UserRole;
import com.dayoung.procurement.user.repository.AppUserRepository;
import com.dayoung.procurement.user.repository.RoleRepository;
import com.dayoung.procurement.user.repository.UserRoleRepository;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class CloseAccrualSnapshotBatchInsertTest {

	// 배치 크기(1,000건)를 넘겨 두 묶음으로 나뉘는 경우까지 확인한다.
	private static final int LINE_COUNT = 1001;
	private static final String PERIOD = "209901";

	@Autowired
	private CloseAccrualSnapshotRepository snapshotRepository;

	@Autowired
	private ClosePeriodRepository closePeriodRepository;

	@Autowired
	private CloseRunRepository closeRunRepository;

	@Autowired
	private PurchaseRequestService purchaseRequestService;

	@Autowired
	private PurchaseOrderService purchaseOrderService;

	@Autowired
	private PurchaseOrderLineRepository purchaseOrderLineRepository;

	@Autowired
	private DepartmentRepository departmentRepository;

	@Autowired
	private ItemRepository itemRepository;

	@Autowired
	private VendorRepository vendorRepository;

	@Autowired
	private WarehouseRepository warehouseRepository;

	@Autowired
	private AppUserRepository appUserRepository;

	@Autowired
	private RoleRepository roleRepository;

	@Autowired
	private UserRoleRepository userRoleRepository;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private EntityManager entityManager;

	private List<PurchaseOrderLine> orderLines;
	private ClosePeriod closePeriod;

	@BeforeEach
	void setUp() {
		orderLines = createOrderLines();
		closePeriodRepository.createIfAbsent(PERIOD);
		closePeriod = closePeriodRepository.findByPeriod(PERIOD).orElseThrow();
	}

	@Test
	void batchInsertStoresSameBalancesAsJpaSaveAll() {
		CloseRun jpaRun = createCloseRun(1);
		CloseRun batchRun = createCloseRun(2);

		snapshotRepository.saveAll(createSnapshots(jpaRun));
		snapshotRepository.insertAll(createSnapshots(batchRun));
		entityManager.flush();
		entityManager.clear();

		List<StoredBalance> jpaBalances = findStoredBalances(jpaRun);
		assertEquals(LINE_COUNT, jpaBalances.size());
		assertEquals(jpaBalances, findStoredBalances(batchRun));
	}

	@Test
	void sendsOneInsertStatementPerBatch() {
		List<CloseAccrualSnapshot> snapshots = createSnapshots(createCloseRun(1));
		long insertsBefore = countSessionInserts();

		snapshotRepository.insertAll(snapshots);

		assertEquals(2, countSessionInserts() - insertsBefore);
	}

	@Test
	void ignoresEmptySnapshots() {
		CloseRun closeRun = createCloseRun(1);

		snapshotRepository.insertAll(Collections.emptyList());

		assertEquals(0, findStoredBalances(closeRun).size());
	}

	private List<CloseAccrualSnapshot> createSnapshots(CloseRun closeRun) {
		List<CloseAccrualSnapshot> snapshots = new ArrayList<>();
		for (int index = 0; index < orderLines.size(); index++) {
			// 초과 송장으로 생기는 음수 잔액과 소수 금액도 섞는다.
			BigDecimal amount = new BigDecimal("0.01").add(BigDecimal.valueOf(index));
			BigDecimal balance = index % 2 == 0 ? amount : amount.negate();
			snapshots.add(new CloseAccrualSnapshot(closeRun, orderLines.get(index), balance, "KRW"));
		}
		return snapshots;
	}

	private List<StoredBalance> findStoredBalances(CloseRun closeRun) {
		return snapshotRepository.findAllByCloseRun_IdOrderByPurchaseOrderLine_Id(closeRun.getId())
				.stream()
				.map(snapshot -> new StoredBalance(
						snapshot.getPurchaseOrderLine().getId(),
						snapshot.getBalanceAmount(),
						snapshot.getCurrency()
				))
				.toList();
	}

	private long countSessionInserts() {
		return jdbcTemplate.queryForObject(
				"show session status like 'Com_insert'",
				(resultSet, rowNumber) -> resultSet.getLong("Value")
		);
	}

	private CloseRun createCloseRun(int attemptNo) {
		return closeRunRepository.saveAndFlush(new CloseRun(
				closePeriod,
				attemptNo,
				CloseRunTriggerType.SCHEDULED,
				LocalDateTime.now(),
				null
		));
	}

	private List<PurchaseOrderLine> createOrderLines() {
		AppUser requester = createUser("batch-requester@example.com", RoleCode.REQUESTER);
		AppUser buyer = createUser("batch-buyer@example.com", RoleCode.BUYER);
		Item item = itemRepository.save(new Item("ITEM-BATCH", "배치 저장 품목", null, "EA", BigDecimal.ONE));
		Vendor vendor = vendorRepository.save(new Vendor("V-BATCH", "배치 저장 공급업체", "BIZ-BATCH"));
		Warehouse warehouse = warehouseRepository.findByCode("WH-SEOUL").orElseThrow();
		LocalDate today = LocalDate.now();

		Long requestId = purchaseRequestService.create(requester.getId(), new CreatePurchaseRequestCommand(
				"배치 저장 구매요청",
				null,
				today,
				Collections.nCopies(LINE_COUNT, new CreatePurchaseRequestLineCommand(
						item.getId(), BigDecimal.ONE, BigDecimal.ONE, null
				))
		));
		purchaseRequestService.submit(requestId, requester.getId());
		purchaseRequestService.approve(requestId, buyer.getId());
		Long orderId = purchaseOrderService.createFromApprovedRequest(
				requestId,
				buyer.getId(),
				new CreatePurchaseOrderCommand(vendor.getId(), warehouse.getId(), today)
		);
		entityManager.flush();
		return purchaseOrderLineRepository.findAllByPurchaseOrder_IdOrderByLineNumber(orderId);
	}

	private AppUser createUser(String email, RoleCode roleCode) {
		Department department = departmentRepository.findByCode("FINANCE").orElseThrow();
		AppUser user = appUserRepository.save(new AppUser(email, "encoded-password", "배치 저장 테스트", department));
		userRoleRepository.save(new UserRole(user, roleRepository.findByCode(roleCode).orElseThrow()));
		return user;
	}

	private record StoredBalance(Long purchaseOrderLineId, BigDecimal balanceAmount, String currency) {
	}
}
