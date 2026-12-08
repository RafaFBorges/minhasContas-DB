package com.minhascontasdb.service;

import java.time.Clock;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import com.minhascontasdb.persistence.LogRequestPersistence;
import com.minhascontasdb.persistence.UserPersistence;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogRequestServiceTests {
  private static LogRequestService with(String url) {
    return new LogRequestService(Mockito.mock(LogRequestPersistence.class), Mockito.mock(UserPersistence.class),
        Mockito.mock(JwtService.class), url, Duration.ofMinutes(10), Clock.systemUTC());
  }

  @Test
  void blankOrSafeUrlsAreAccepted() {
    for (String ok : new String[] { null, "", "   ", "https://intra.exemplo.com", "https://intra.exemplo.com/", "https://intra.exemplo.com:8443/base",
        " https://intra.exemplo.com \n", "http://localhost:8081", "http://127.0.0.1:8081/", "http://[::1]:8081", "HTTP://LOCALHOST:8081" })
      assertDoesNotThrow(() -> with(ok), "deveria aceitar: " + ok);
  }

  // O ticket e os logs viajam para este endereço: nada de texto claro fora da máquina local, credencial na URL ou desvio por @
  @Test
  void unsafeUrlsAreRefusedWithoutLeakingThem() {
    for (String bad : new String[] { "http://intra.exemplo.com", "http://localhost.evil.com", "http://127.0.0.1.evil.com",
        "ftp://intra.exemplo.com", "intra.exemplo.com", "https://", "https://usuario:senha@intra.exemplo.com",
        "https://usuario@intra.exemplo.com", "https://localhost@evil.com", "https://intra.exemplo.com?x=1",
        "https://intra.exemplo.com#frag", "https://intra exemplo.com", "javascript:alert(1)" }) {
      IllegalStateException e = assertThrows(IllegalStateException.class, () -> with(bad), "deveria recusar: " + bad);

      assertTrue(e.getMessage().contains("INTRA_URL"));
      assertFalse(e.getMessage().contains("senha"));
    }
  }
}
