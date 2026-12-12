package com.luxeretail.flashsale.controller;

import com.luxeretail.flashsale.model.Order;
import com.luxeretail.flashsale.model.Product;
import com.luxeretail.flashsale.repository.OrderRepository;
import com.luxeretail.flashsale.repository.ProductRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api")
public class FlashSaleController {

	private final ProductRepository productRepository;
	private final OrderRepository orderRepository;

	public FlashSaleController(ProductRepository productRepository, OrderRepository orderRepository) {
		this.productRepository = productRepository;
		this.orderRepository = orderRepository;
	}

	@GetMapping("/products")
	public List<Product> getProducts() {
		return productRepository.findAll();
	}

	@PostMapping("/products")
	public ResponseEntity<Product> createProduct(@RequestBody Product product) {
		Product savedProduct = productRepository.save(product);
		return ResponseEntity.status(HttpStatus.CREATED).body(savedProduct);
	}

	@GetMapping("/orders")
	public List<Order> getOrders() {
		return orderRepository.findAll();
	}

	@PostMapping("/orders")
	@Transactional
	public ResponseEntity<?> createOrder(@RequestBody OrderRequest request) {
		if (request.quantity() <= 0) {
			return ResponseEntity.badRequest().build();
		}

		if (request.productId() == null) {
			return ResponseEntity.notFound().build();
		}

		Product product = productRepository.findById(request.productId()).orElse(null);
		if (product == null) {
			return ResponseEntity.notFound().build();
		}

		if (product.getStock() < request.quantity()) {
			return ResponseEntity.status(HttpStatus.CONFLICT).build();
		}

		product.setStock(product.getStock() - request.quantity());
		productRepository.save(product);

		Order order = new Order(
				product.getId(),
				request.quantity(),
				product.getPrice() * request.quantity());
		Order savedOrder = orderRepository.save(order);
		return ResponseEntity.status(HttpStatus.CREATED).body(savedOrder);
	}

	public record OrderRequest(Long productId, int quantity) {
	}
}
