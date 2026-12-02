package com.minhascontasdb.service;

import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateCrtKey;
import java.time.Clock;
import java.time.Duration;

// Os testes de outros pacotes precisam de um token emitido com outro relógio e a MESMA chave do contexto; isso não é público no
// JwtService para que o código de produção não consiga emitir token com relógio arbitrário
public final class JwtServiceTestSupport {
  private JwtServiceTestSupport() {
  }

  public static JwtService withClock(JwtService service, Clock clock) {
    return service.withClock(clock);
  }

  // Um serviço com outra chave (para provar que token de chave alheia é recusado)
  public static JwtService withAnotherKey() {
    return new JwtService(generateKey(), Duration.ofMinutes(15), Clock.systemUTC());
  }

  // Só os testes geram chave: o código de produção só lê a JWT_PRIVATE_KEY
  public static RSAPrivateCrtKey generateKey() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(JwtService.MIN_RSA_BITS);

      return (RSAPrivateCrtKey) generator.generateKeyPair().getPrivate();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
