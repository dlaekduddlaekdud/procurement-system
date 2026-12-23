package com.dayoung.procurement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dayoung.procurement.demo.DemoDataInitializer;
import com.dayoung.procurement.masterdata.repository.ItemRepository;
import com.dayoung.procurement.masterdata.repository.VendorRepository;
import com.dayoung.procurement.user.repository.AppUserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest
@ActiveProfiles("demo")
class DemoDataInitializerTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private DemoDataInitializer demoDataInitializer;

	@Autowired
	private AppUserRepository appUserRepository;

	@Autowired
	private ItemRepository itemRepository;

	@Autowired
	private VendorRepository vendorRepository;

	@ParameterizedTest
	@CsvSource({
			"requester@demo.local, REQUESTER",
			"buyer@demo.local, BUYER",
			"admin@demo.local, ADMIN"
	})
	void authenticatesDemoUsersWithExpectedRole(String email, String role) throws Exception {
		mockMvc.perform(get("/api/auth/me").with(httpBasic(email, "demo1234")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.roles.length()").value(1))
				.andExpect(jsonPath("$.data.roles[0]").value(role));
	}

	@Test
	void createsItemsAndVendors() {
		assertTrue(itemRepository.existsByCode("DEMO-LAPTOP"));
		assertTrue(itemRepository.existsByCode("DEMO-MONITOR"));
		assertTrue(vendorRepository.existsByCode("DEMO-VENDOR-1"));
		assertTrue(vendorRepository.existsByCode("DEMO-VENDOR-2"));
	}

	@Test
	void doesNotDuplicateDataWhenApplicationRestarts() {
		long userCount = appUserRepository.count();
		long itemCount = itemRepository.count();
		long vendorCount = vendorRepository.count();

		demoDataInitializer.run(new DefaultApplicationArguments());

		assertEquals(userCount, appUserRepository.count());
		assertEquals(itemCount, itemRepository.count());
		assertEquals(vendorCount, vendorRepository.count());
	}
}
