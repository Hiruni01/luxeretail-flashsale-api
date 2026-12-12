package com.luxeretail.flashsale;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.luxeretail.flashsale.model.Product;
import com.luxeretail.flashsale.repository.ProductRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@SpringBootTest
class InventoryControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ProductRepository productRepository;

	@Autowired
	private ObjectMapper objectMapper;

	@BeforeEach
	void cleanDatabase() {
		productRepository.deleteAll();
	}

	@Test
	void healthEndpointReturnsUp() throws Exception {
		mockMvc.perform(get("/actuator/health"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"));
	}

	@Test
	void creatingProductReturnsCreated() throws Exception {
		String request = objectMapper.writeValueAsString(
				Map.of("name", "Luxury bag", "price", 125.50, "stock", 5));

		mockMvc.perform(post("/api/inventory")
						.contentType(MediaType.APPLICATION_JSON)
						.content(request))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.name").value("Luxury bag"))
				.andExpect(jsonPath("$.price").value(125.50))
				.andExpect(jsonPath("$.stock").value(5));

		assertThat(productRepository.findAll()).hasSize(1);
	}

	@Test
	void deductingStockReturnsUpdatedProduct() throws Exception {
		Product product = productRepository.save(new Product("Luxury bag", 125.50, 5));

		mockMvc.perform(put("/api/inventory/{id}/deduct", product.getId())
						.param("qty", "2"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.id").value(product.getId()))
				.andExpect(jsonPath("$.stock").value(3));

		assertThat(productRepository.findById(product.getId()).orElseThrow().getStock()).isEqualTo(3);
	}

	@Test
	void quantityGreaterThanStockReturnsConflict() throws Exception {
		Product product = productRepository.save(new Product("Luxury watch", 250.0, 1));

		mockMvc.perform(put("/api/inventory/{id}/deduct", product.getId())
						.param("qty", "2"))
				.andExpect(status().isConflict());

		assertThat(productRepository.findById(product.getId()).orElseThrow().getStock()).isEqualTo(1);
	}
}
