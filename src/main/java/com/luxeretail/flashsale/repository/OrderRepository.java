package com.luxeretail.flashsale.repository;

import com.luxeretail.flashsale.model.Order;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OrderRepository extends JpaRepository<Order, Long> {
}
