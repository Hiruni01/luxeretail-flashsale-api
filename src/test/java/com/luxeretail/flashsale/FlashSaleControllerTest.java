package com.luxeretail.flashsale;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.luxeretail.flashsale.model.Order;
import com.luxeretail.flashsale.model.Product;
import com.luxeretail.flashsale.repository.OrderRepository;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@SpringBootTest
class FlashSaleControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ProductRepository productRepository;

	@Autowired
	private OrderRepository orderRepository;

	@Autowired
	private ObjectMapper objectMapper;

	@BeforeEach
	void cleanDatabase() {
		orderRepository.deleteAll();
		productRepository.deleteAll();
	}

	@Test
	void healthEndpointReturnsUp() throws Exception {
		mockMvc.perform(get("/actuator/health"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"));
	}

	@Test
	void creatingOrderDeductsStockAndCalculatesTotal() throws Exception {
		Product product = productRepository.save(new Product("Luxury bag", 125.50, 5));
		String request = objectMapper.writeValueAsString(Map.of("productId", product.getId(), "quantity", 2));

		mockMvc.perform(post("/api/orders")
						.contentType(MediaType.APPLICATION_JSON)
						.content(request))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.totalPrice").value(251.0));

		assertThat(productRepository.findById(product.getId()).orElseThrow().getStock()).isEqualTo(3);
		assertThat(orderRepository.findAll()).hasSize(1);
	}

	@Test
	void orderQuantityGreaterThanStockReturnsConflict() throws Exception {
		Product product = productRepository.save(new Product("Luxury watch", 250.0, 1));
		String request = objectMapper.writeValueAsString(Map.of("productId", product.getId(), "quantity", 2));

		mockMvc.perform(post("/api/orders")
						.contentType(MediaType.APPLICATION_JSON)
						.content(request))
				.andExpect(status().isConflict());

		assertThat(productRepository.findById(product.getId()).orElseThrow().getStock()).isEqualTo(1);
	}
}
