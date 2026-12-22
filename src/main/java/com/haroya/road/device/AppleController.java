package com.haroya.road.device;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.haroya.road.common.ApiException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth/apple")
class AppleController {
  private final AppleVerifier verifier;
  private final AppleAccounts accounts;

  AppleController(AppleVerifier verifier, AppleAccounts accounts) {
    this.verifier = verifier;
    this.accounts = accounts;
  }

  interface AppRequest {
    @JsonAnySetter
    default void rejectUnknown(String field, Object value) {
      throw new IllegalArgumentException();
    }
  }

  record Login(String identityToken, String authorizationCode, String nonce)
      implements AppRequest {}

  record Signup(String signupToken, String nickname) implements AppRequest {}

  record Notification(String payload) {}

  @PostMapping
  Object login(@RequestBody Login request) {
    var grant =
        verifier.login(request.identityToken(), request.authorizationCode(), request.nonce());
    try {
      return accounts.login(grant);
    } catch (DataIntegrityViolationException duplicate) {
      if (duplicate.getMostSpecificCause() instanceof java.sql.SQLException sql
          && sql.getErrorCode() == 1062) throw ApiException.unauthorized();
      throw duplicate;
    }
  }

  @PostMapping("/signup")
  @ResponseStatus(HttpStatus.CREATED)
  Devices.Issued signup(@RequestBody Signup request) {
    return accounts.signup(request.signupToken(), request.nickname());
  }

  @PostMapping("/notifications")
  void notification(@RequestBody Notification request) {
    accounts.change(verifier.notification(request.payload()));
  }
}
