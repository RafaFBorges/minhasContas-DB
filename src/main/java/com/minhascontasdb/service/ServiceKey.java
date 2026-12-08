package com.minhascontasdb.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

// Chave que o intra manda no cabeçalho X-Service-Key para chamar as rotas /internal. Em branco = as rotas internas ficam desligadas
// (nenhuma chave vale). Com valor, segue a mesma regra de força do JWT_SECRET. Gere com: openssl rand -base64 48
@Component
public class ServiceKey {
  public static final String HEADER = "X-Service-Key";

  private final byte[] digest;

  public ServiceKey(@Value("${intra.service-key:}") String key) {
    if (key == null || key.isBlank()) {
      this.digest = null;
      return;
    }

    // Um espaço ou quebra de linha no fim (comum ao colar a variável) não pode fazer toda chamada dar 401 sem pista
    String trimmed = key.strip();
    RefreshTokenService.requireStrongSecret("INTRA_SERVICE_KEY", trimmed);
    this.digest = sha256(trimmed);
  }

  public boolean isEnabled() {
    return digest != null;
  }

  // Compara os hashes em tempo constante: o tempo de resposta não revela quantos caracteres batem
  public boolean matches(String presented) {
    if (digest == null || presented == null)
      return false;

    return MessageDigest.isEqual(digest, sha256(presented.strip()));
  }

  private static byte[] sha256(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
