package com.luxeretail.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.luxeretail.order.repository.OrderRepository;
import com.luxeretail.order.service.OrderClientService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@SpringBootTest
class OrderControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private OrderRepository orderRepository;

	@MockitoBean
	private OrderClientService orderClientService;

	@BeforeEach
	void cleanDatabase() {
		orderRepository.deleteAll();
	}

	@Test
	void healthEndpointReturnsUp() throws Exception {
		mockMvc.perform(get("/actuator/health"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"));
	}

	@Test
	void creatingOrderReturnsCreatedOrderAndTriggersDownstreamCalls() throws Exception {
		when(orderClientService.deductInventory(101L, 2)).thenReturn(12.5);
		String request = objectMapper.writeValueAsString(Map.of("productId", 101L, "quantity", 2));

		mockMvc.perform(post("/api/orders")
						.contentType(MediaType.APPLICATION_JSON)
						.content(request))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.productId").value(101))
				.andExpect(jsonPath("$.quantity").value(2))
				.andExpect(jsonPath("$.totalPrice").value(25.0))
				.andExpect(jsonPath("$.status").value("CONFIRMED"));

		verify(orderClientService).createPayment(anyLong(), eq(25.0));
		verify(orderClientService).sendNotification(anyLong(), eq("Order 1 confirmed"));
	}
}
