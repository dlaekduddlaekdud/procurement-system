package com.dayoung.procurement;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.dayoung.procurement.demo.DemoDataInitializer;
import com.dayoung.procurement.masterdata.repository.ItemRepository;
import com.dayoung.procurement.masterdata.repository.VendorRepository;
import com.dayoung.procurement.user.repository.AppUserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class DefaultProfileDemoDataTest {

	@Autowired
	private ObjectProvider<DemoDataInitializer> demoDataInitializer;

	@Autowired
	private AppUserRepository appUserRepository;

	@Autowired
	private ItemRepository itemRepository;

	@Autowired
	private VendorRepository vendorRepository;

	@Test
	void doesNotCreateDemoData() {
		assertTrue(demoDataInitializer.stream().findAny().isEmpty());
		assertFalse(appUserRepository.existsByEmail("requester@demo.local"));
		assertFalse(itemRepository.existsByCode("DEMO-LAPTOP"));
		assertFalse(vendorRepository.existsByCode("DEMO-VENDOR-1"));
	}
}
