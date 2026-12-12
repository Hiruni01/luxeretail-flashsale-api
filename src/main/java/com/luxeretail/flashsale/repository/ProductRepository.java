package com.luxeretail.flashsale.repository;

import com.luxeretail.flashsale.model.Product;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProductRepository extends JpaRepository<Product, Long> {
}
