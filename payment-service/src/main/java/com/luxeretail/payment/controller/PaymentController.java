package com.luxeretail.payment.controller;

import com.luxeretail.payment.model.Payment;
import com.luxeretail.payment.repository.PaymentRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/payments")
public class PaymentController {

	private final PaymentRepository paymentRepository;

	public PaymentController(PaymentRepository paymentRepository) {
		this.paymentRepository = paymentRepository;
	}

	@GetMapping
	public List<Payment> getPayments() {
		return paymentRepository.findAll();
	}

	@PostMapping
	public ResponseEntity<Payment> createPayment(@RequestBody PaymentRequest request) {
		if (request.amount() == null || request.amount() <= 0) {
			return ResponseEntity.badRequest().build();
		}

		Payment payment = paymentRepository.save(new Payment(request.orderId(), request.amount()));
		return ResponseEntity.status(HttpStatus.CREATED).body(payment);
	}

	public record PaymentRequest(Long orderId, Double amount) {
	}
}
