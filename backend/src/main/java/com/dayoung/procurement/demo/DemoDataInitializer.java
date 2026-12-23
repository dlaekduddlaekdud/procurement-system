package com.dayoung.procurement.demo;

import com.dayoung.procurement.masterdata.domain.Department;
import com.dayoung.procurement.masterdata.domain.Item;
import com.dayoung.procurement.masterdata.domain.Vendor;
import com.dayoung.procurement.masterdata.repository.DepartmentRepository;
import com.dayoung.procurement.masterdata.repository.ItemRepository;
import com.dayoung.procurement.masterdata.repository.VendorRepository;
import com.dayoung.procurement.masterdata.repository.WarehouseRepository;
import com.dayoung.procurement.user.domain.AppUser;
import com.dayoung.procurement.user.domain.Role;
import com.dayoung.procurement.user.domain.RoleCode;
import com.dayoung.procurement.user.domain.UserRole;
import com.dayoung.procurement.user.repository.AppUserRepository;
import com.dayoung.procurement.user.repository.RoleRepository;
import com.dayoung.procurement.user.repository.UserRoleRepository;
import java.math.BigDecimal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

// Flyway에 넣으면 기본 프로필의 마이그레이션 이력까지 달라지므로 demo 전용 초기화로 분리한다.
@Component
@Profile("demo")
public class DemoDataInitializer implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(DemoDataInitializer.class);

	// 로컬 시연 전용 비밀번호
	private static final String DEMO_PASSWORD = "demo1234";

	private final DepartmentRepository departmentRepository;
	private final WarehouseRepository warehouseRepository;
	private final ItemRepository itemRepository;
	private final VendorRepository vendorRepository;
	private final AppUserRepository appUserRepository;
	private final RoleRepository roleRepository;
	private final UserRoleRepository userRoleRepository;
	private final PasswordEncoder passwordEncoder;

	public DemoDataInitializer(
			DepartmentRepository departmentRepository,
			WarehouseRepository warehouseRepository,
			ItemRepository itemRepository,
			VendorRepository vendorRepository,
			AppUserRepository appUserRepository,
			RoleRepository roleRepository,
			UserRoleRepository userRoleRepository,
			PasswordEncoder passwordEncoder
	) {
		this.departmentRepository = departmentRepository;
		this.warehouseRepository = warehouseRepository;
		this.itemRepository = itemRepository;
		this.vendorRepository = vendorRepository;
		this.appUserRepository = appUserRepository;
		this.roleRepository = roleRepository;
		this.userRoleRepository = userRoleRepository;
		this.passwordEncoder = passwordEncoder;
	}

	@Override
	@Transactional
	public void run(ApplicationArguments args) {
		createUsers();
		createItems();
		createVendors();
		logReferenceIds();
	}

	private void createUsers() {
		createUser("requester@demo.local", "데모 요청자", "IT", RoleCode.REQUESTER);
		createUser("buyer@demo.local", "데모 구매담당자", "PURCHASE", RoleCode.BUYER);
		createUser("admin@demo.local", "데모 관리자", "FINANCE", RoleCode.ADMIN);
	}

	private void createItems() {
		createItem("DEMO-LAPTOP", "업무용 노트북", "14인치, 16GB, 512GB", new BigDecimal("1500000.00"));
		createItem("DEMO-MONITOR", "27인치 모니터", "QHD", new BigDecimal("300000.00"));
	}

	private void createVendors() {
		createVendor("DEMO-VENDOR-1", "데모 전자", "DEMO-000-00001");
		createVendor("DEMO-VENDOR-2", "데모 오피스", "DEMO-000-00002");
	}

	private void createUser(String email, String name, String departmentCode, RoleCode roleCode) {
		if (appUserRepository.existsByEmail(email)) {
			return;
		}
		Department department = departmentRepository.findByCode(departmentCode).orElseThrow();
		Role role = roleRepository.findByCode(roleCode).orElseThrow();
		AppUser user = appUserRepository.save(
				new AppUser(email, passwordEncoder.encode(DEMO_PASSWORD), name, department)
		);
		userRoleRepository.save(new UserRole(user, role));
	}

	private void createItem(String code, String name, String specification, BigDecimal standardUnitPrice) {
		if (!itemRepository.existsByCode(code)) {
			itemRepository.save(new Item(code, name, specification, "EA", standardUnitPrice));
		}
	}

	private void createVendor(String code, String name, String businessRegistrationNumber) {
		if (!vendorRepository.existsByCode(code)) {
			vendorRepository.save(new Vendor(code, name, businessRegistrationNumber));
		}
	}

	// 기준정보 조회 API가 없어 요청 본문에 넣을 ID를 로그로 안내한다.
	private void logReferenceIds() {
		itemRepository.findAll().forEach(item -> log.info("[demo] itemId={} {}", item.getId(), item.getName()));
		vendorRepository.findAll().forEach(vendor -> log.info("[demo] vendorId={} {}", vendor.getId(), vendor.getName()));
		warehouseRepository.findAll()
				.forEach(warehouse -> log.info("[demo] warehouseId={} {}", warehouse.getId(), warehouse.getName()));
	}
}
