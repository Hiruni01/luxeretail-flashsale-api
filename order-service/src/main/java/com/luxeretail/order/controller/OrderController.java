package com.luxeretail.order.controller;

import com.luxeretail.order.model.Order;
import com.luxeretail.order.repository.OrderRepository;
import com.luxeretail.order.service.OrderClientService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.HttpClientErrorException;

import java.util.List;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

	private final OrderRepository orderRepository;
	private final OrderClientService orderClientService;

	public OrderController(OrderRepository orderRepository, OrderClientService orderClientService) {
		this.orderRepository = orderRepository;
		this.orderClientService = orderClientService;
	}

	@GetMapping
	public List<Order> getOrders() {
		return orderRepository.findAll();
	}

	@PostMapping
	public ResponseEntity<Order> createOrder(@RequestBody OrderRequest request) {
		if (request.quantity() <= 0) {
			return ResponseEntity.badRequest().build();
		}

		double price;
		try {
			price = orderClientService.deductInventory(request.productId(), request.quantity());
		} catch (HttpClientErrorException exception) {
			int statusCode = exception.getStatusCode().value();
			if (statusCode == HttpStatus.NOT_FOUND.value()) {
				return ResponseEntity.notFound().build();
			}
			if (statusCode == HttpStatus.CONFLICT.value()) {
				return ResponseEntity.status(HttpStatus.CONFLICT).build();
			}
			throw exception;
		}

		Order order = orderRepository.save(new Order(
				request.productId(),
				request.quantity(),
				price * request.quantity(),
				"CONFIRMED"));
		orderClientService.createPayment(order.getId(), order.getTotalPrice());
		orderClientService.sendNotification(order.getId(), "Order " + order.getId() + " confirmed");
		return ResponseEntity.status(HttpStatus.CREATED).body(order);
	}

	public record OrderRequest(Long productId, int quantity) {
	}
}
