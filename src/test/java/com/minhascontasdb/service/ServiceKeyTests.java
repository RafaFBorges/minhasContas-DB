package com.minhascontasdb.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServiceKeyTests {
  private static final String KEY = "chave-de-servico-de-teste-com-mais-de-trinta-e-dois-bytes-9876543210";

  @Test
  void blankKeyDisablesTheInternalRoutes() {
    for (String blank : new String[] { null, "", "   " }) {
      ServiceKey key = new ServiceKey(blank);

      assertFalse(key.isEnabled());
      // Sem chave configurada nenhuma chave vale, nem a vazia
      assertFalse(key.matches(""));
      assertFalse(key.matches(null));
      assertFalse(key.matches("qualquer-coisa"));
    }
  }

  @Test
  void onlyTheExactKeyMatches() {
    ServiceKey key = new ServiceKey(KEY);

    assertTrue(key.isEnabled());
    assertTrue(key.matches(KEY));
    assertFalse(key.matches(KEY + "x"));
    assertFalse(key.matches(KEY.substring(1)));
    assertFalse(key.matches(KEY.toUpperCase()));
    assertFalse(key.matches(""));
    assertFalse(key.matches(null));
  }

  // Quebra de linha ou espaço no fim (colar a variável) não pode deixar toda chamada com 401
  @Test
  void surroundingWhitespaceIsIgnoredOnBothSides() {
    ServiceKey key = new ServiceKey("  " + KEY + "\n");

    assertTrue(key.matches(KEY));
    assertTrue(key.matches(KEY + "\r\n"));
    assertTrue(key.matches(" " + KEY));
    assertFalse(key.matches(KEY + "x"));
    assertFalse(new ServiceKey("   \n").isEnabled());
  }

  @Test
  void weakKeysAreRefusedWithoutLeakingThem() {
    for (String weak : new String[] { "curto", "a".repeat(40), "ab".repeat(20) }) {
      IllegalStateException e = assertThrows(IllegalStateException.class, () -> new ServiceKey(weak));

      assertTrue(e.getMessage().contains("INTRA_SERVICE_KEY"));
      assertFalse(e.getMessage().contains(weak));
    }
  }
}
