package com.luxeretail.order.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
public class OrderClientService {

	private final RestClient inventoryClient;
	private final RestClient paymentClient;
	private final RestClient notificationClient;

	public OrderClientService(
			RestClient.Builder restClientBuilder,
			@Value("${services.inventory.url}") String inventoryUrl,
			@Value("${services.payment.url}") String paymentUrl,
			@Value("${services.notification.url}") String notificationUrl) {
		this.inventoryClient = restClientBuilder.clone().baseUrl(inventoryUrl).build();
		this.paymentClient = restClientBuilder.clone().baseUrl(paymentUrl).build();
		this.notificationClient = restClientBuilder.clone().baseUrl(notificationUrl).build();
	}

	public double deductInventory(Long productId, int quantity) {
		InventoryProduct product = inventoryClient.put()
				.uri("/api/inventory/{productId}/deduct?qty={quantity}", productId, quantity)
				.retrieve()
				.body(InventoryProduct.class);
		if (product == null || product.price() == null) {
			throw new IllegalStateException("Inventory service returned no product price");
		}
		return product.price();
	}

	public void createPayment(Long orderId, Double amount) {
		paymentClient.post()
				.uri("/api/payments")
				.contentType(MediaType.APPLICATION_JSON)
				.body(new PaymentRequest(orderId, amount))
				.retrieve()
				.toBodilessEntity();
	}

	public void sendNotification(Long orderId, String message) {
		notificationClient.post()
				.uri("/api/notifications")
				.contentType(MediaType.APPLICATION_JSON)
				.body(new NotificationRequest(orderId, message))
				.retrieve()
				.toBodilessEntity();
	}

	public record InventoryProduct(Long id, String name, Double price, Integer stock) {
	}

	public record PaymentRequest(Long orderId, Double amount) {
	}

	public record NotificationRequest(Long orderId, String message) {
	}
}
