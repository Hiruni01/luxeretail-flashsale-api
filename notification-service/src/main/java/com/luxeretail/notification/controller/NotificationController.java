package com.luxeretail.notification.controller;

import com.luxeretail.notification.model.Notification;
import com.luxeretail.notification.repository.NotificationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/notifications")
public class NotificationController {

	private static final Logger LOGGER = LoggerFactory.getLogger(NotificationController.class);

	private final NotificationRepository notificationRepository;

	public NotificationController(NotificationRepository notificationRepository) {
		this.notificationRepository = notificationRepository;
	}

	@GetMapping
	public List<Notification> getNotifications() {
		return notificationRepository.findAll();
	}

	@PostMapping
	public ResponseEntity<Notification> createNotification(@RequestBody NotificationRequest request) {
		if (request.message() == null || request.message().isBlank()) {
			return ResponseEntity.badRequest().build();
		}

		Notification notification = notificationRepository.save(
				new Notification(request.orderId(), request.message()));
		LOGGER.info("Notification alert for order {}: {}", notification.getOrderId(), notification.getMessage());
		return ResponseEntity.status(HttpStatus.CREATED).body(notification);
	}

	public record NotificationRequest(Long orderId, String message) {
	}
}
