package com.luxeretail.gateway;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.util.Objects;

@RestController
public class GatewayController {

	private final RestClient restClient;
	private final String inventoryUrl;
	private final String orderUrl;
	private final String paymentUrl;
	private final String notificationUrl;

	public GatewayController(
			RestClient.Builder restClientBuilder,
			@Value("${services.inventory.url}") String inventoryUrl,
			@Value("${services.order.url}") String orderUrl,
			@Value("${services.payment.url}") String paymentUrl,
			@Value("${services.notification.url}") String notificationUrl) {
		this.restClient = restClientBuilder.build();
		this.inventoryUrl = inventoryUrl;
		this.orderUrl = orderUrl;
		this.paymentUrl = paymentUrl;
		this.notificationUrl = notificationUrl;
	}

	@RequestMapping(
			path = {
					"/api/inventory", "/api/inventory/**",
					"/api/orders", "/api/orders/**",
					"/api/payments", "/api/payments/**",
					"/api/notifications", "/api/notifications/**"
			},
			method = {RequestMethod.GET, RequestMethod.POST, RequestMethod.PUT})
	public ResponseEntity<byte[]> forwardRequest(
			HttpServletRequest servletRequest,
			@RequestBody(required = false) byte[] body) throws java.io.IOException {
		String requestPath = servletRequest.getRequestURI();
		String downstreamUrl = serviceUrlFor(requestPath);
		String targetUri = trimTrailingSlash(downstreamUrl) + requestPath;
		String queryString = servletRequest.getQueryString();
		if (queryString != null) {
			targetUri += "?" + queryString;
		}

		RestClient.RequestBodySpec outgoingRequest = restClient
				.method(HttpMethod.valueOf(servletRequest.getMethod()))
				.uri(URI.create(targetUri));
		String contentType = servletRequest.getContentType();
		if (contentType != null) {
			outgoingRequest.contentType(MediaType.parseMediaType(contentType));
		}
		String accept = servletRequest.getHeader(HttpHeaders.ACCEPT);
		if (accept != null) {
			outgoingRequest.header(HttpHeaders.ACCEPT, accept);
		}
		if (body != null && body.length > 0) {
			outgoingRequest.body(body);
		}

		return outgoingRequest.exchange((request, response) -> {
			ResponseEntity.BodyBuilder responseBuilder = ResponseEntity.status(response.getStatusCode());
			MediaType responseContentType = response.getHeaders().getContentType();
			if (responseContentType != null) {
				responseBuilder.contentType(responseContentType);
			}
			String location = response.getHeaders().getFirst(HttpHeaders.LOCATION);
			if (location != null) {
				responseBuilder.header(HttpHeaders.LOCATION, location);
			}
			return responseBuilder.body(response.getBody().readAllBytes());
		});
	}

	private String serviceUrlFor(String requestPath) {
		if (matchesRoute(requestPath, "/api/inventory")) {
			return inventoryUrl;
		}
		if (matchesRoute(requestPath, "/api/orders")) {
			return orderUrl;
		}
		if (matchesRoute(requestPath, "/api/payments")) {
			return paymentUrl;
		}
		if (matchesRoute(requestPath, "/api/notifications")) {
			return notificationUrl;
		}
		throw new IllegalArgumentException("Unsupported gateway path: " + requestPath);
	}

	private boolean matchesRoute(String requestPath, String route) {
		return requestPath.equals(route) || requestPath.startsWith(route + "/");
	}

	private String trimTrailingSlash(String url) {
		Objects.requireNonNull(url);
		return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
	}
}
