package com.haroya.road.admin;

import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;

interface AdminPage {
  @ExceptionHandler({DataAccessException.class, TransactionException.class})
  default ResponseEntity<Void> unavailable() {
    return ResponseEntity.internalServerError().build();
  }
}
