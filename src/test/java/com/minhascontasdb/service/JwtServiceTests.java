package com.minhascontasdb.service;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateCrtKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtServiceTests {
  private static final RSAPrivateCrtKey KEY = JwtServiceTestSupport.generateKey();

  private static User user() {
    User user = new User("Nome", "a@a.com", "x", "usuario");
    user.setId(7L);
    user.setRole(Role.SUPPORT);

    return user;
  }

  private static JwtService service(RSAPrivateCrtKey key, Clock clock) {
    return new JwtService(key, Duration.ofMinutes(15), clock);
  }

  private static String base64Url(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  @Test
  void issuedTokenIsAcceptedByTheSameKey() {
    JwtService service = service(KEY, Clock.systemUTC());

    Jwt jwt = service.decoder().decode(service.issue(user()).value());

    assertEquals("7", jwt.getSubject());
    assertEquals("usuario", jwt.getClaimAsString(JwtService.CLAIM_USERNAME));
    assertEquals("SUPPORT", jwt.getClaimAsString(JwtService.CLAIM_ROLE));
    assertEquals("RS256", jwt.getHeaders().get("alg"));
    assertEquals(java.util.List.of(JwtService.AUDIENCE_API), jwt.getAudience());
    assertEquals(service.keyId(), jwt.getHeaders().get("kid"));
  }

  @Test
  void tokenExpiresExactlyAtTheConfiguredTime() {
    Instant now = Instant.parse("2026-01-01T12:00:00Z");
    JwtService issuer = service(KEY, Clock.fixed(now, ZoneOffset.UTC));
    JwtService.AccessToken token = issuer.issue(user());

    assertEquals(now.plus(Duration.ofMinutes(15)), token.expiresAt());

    JwtService justBefore = service(KEY, Clock.fixed(now.plus(Duration.ofMinutes(15)).minusSeconds(1), ZoneOffset.UTC));
    justBefore.decoder().decode(token.value());

    JwtService justAfter = service(KEY, Clock.fixed(now.plus(Duration.ofMinutes(15)).plusSeconds(1), ZoneOffset.UTC));
    assertThrows(JwtException.class, () -> justAfter.decoder().decode(token.value()));
  }

  @Test
  void tokenFromAnotherKeyIsRejected() {
    JwtService a = service(KEY, Clock.systemUTC());
    JwtService b = service(JwtServiceTestSupport.generateKey(), Clock.systemUTC());

    assertNotEquals(a.keyId(), b.keyId());
    assertThrows(JwtException.class, () -> b.decoder().decode(a.issue(user()).value()));
  }

  @Test
  void nonPositiveTtlIsRefused() {
    assertThrows(IllegalStateException.class, () -> new JwtService(KEY, Duration.ZERO, Clock.systemUTC()));
    assertThrows(IllegalStateException.class, () -> new JwtService(KEY, Duration.ofMinutes(-1), Clock.systemUTC()));
  }

  // O WithClock mantém a chave (os testes de token vencido precisam da chave do contexto)
  @Test
  void withClockKeepsTheSameKey() {
    JwtService now = service(KEY, Clock.systemUTC());
    JwtService past = now.withClock(Clock.fixed(Instant.now().minus(Duration.ofHours(1)), ZoneOffset.UTC));

    assertEquals(now.keyId(), past.keyId());
    now.decoder().decode(now.issue(user()).value());
    assertThrows(JwtException.class, () -> now.decoder().decode(past.issue(user()).value()));
  }

  // ---------- audiência ----------

  @Test
  void uploadTicketIsNotAnAccessTokenAndCarriesOnlyItsRequest() throws Exception {
    JwtService service = service(KEY, Clock.systemUTC());
    java.util.UUID requestId = java.util.UUID.randomUUID();

    JwtService.AccessToken ticket = service.issueUploadTicket(7L, requestId, Duration.ofMinutes(10));

    // Assinado pela mesma chave, mas a API não o aceita como access token (audiência errada)
    assertThrows(JwtException.class, () -> service.decoder().decode(ticket.value()));
    // Quem valida pelo JWKS (o intra) lê o conteúdo
    RSAKey published = JWKSet.parse(service.jwks()).getKeys().get(0).toRSAKey();
    Jwt jwt = org.springframework.security.oauth2.jwt.NimbusJwtDecoder.withPublicKey(published.toRSAPublicKey()).build()
        .decode(ticket.value());
    assertEquals("7", jwt.getSubject());
    assertEquals(java.util.List.of(JwtService.AUDIENCE_INTRA_UPLOAD), jwt.getAudience());
    assertEquals(requestId.toString(), jwt.getClaimAsString(JwtService.CLAIM_REQUEST_ID));
    assertEquals(ticket.expiresAt(), jwt.getExpiresAt());
    assertEquals(service.keyId(), jwt.getHeaders().get("kid"));
    // Sem papel nem nome: o ticket não carrega mais do que precisa
    assertEquals(null, jwt.getClaimAsString(JwtService.CLAIM_ROLE));
    assertEquals(null, jwt.getClaimAsString(JwtService.CLAIM_USERNAME));
  }

  @Test
  void tokenWithoutAudienceIsRejected() throws Exception {
    JwtService service = service(KEY, Clock.systemUTC());
    var claims = org.springframework.security.oauth2.jwt.JwtClaimsSet.builder().issuer(JwtService.ISSUER).subject("7")
        .expiresAt(Instant.now().plusSeconds(300)).claim(JwtService.CLAIM_ROLE, "ADMIN").claim(JwtService.CLAIM_USERNAME, "x").build();
    var jwk = new RSAKey.Builder((java.security.interfaces.RSAPublicKey) java.security.KeyFactory.getInstance("RSA")
        .generatePublic(new java.security.spec.RSAPublicKeySpec(KEY.getModulus(), KEY.getPublicExponent()))).privateKey(KEY).build();
    var encoder = new org.springframework.security.oauth2.jwt.NimbusJwtEncoder(
        new com.nimbusds.jose.jwk.source.ImmutableJWKSet<>(new JWKSet(jwk)));
    String noAudience = encoder.encode(org.springframework.security.oauth2.jwt.JwtEncoderParameters.from(
        org.springframework.security.oauth2.jwt.JwsHeader.with(org.springframework.security.oauth2.jose.jws.SignatureAlgorithm.RS256)
            .build(), claims)).getTokenValue();

    assertThrows(JwtException.class, () -> service.decoder().decode(noAudience));
  }

  // ---------- JWKS ----------

  @Test
  void jwksHasOnlyPublicPartsAndValidatesTheTokensOfTheService() throws Exception {
    JwtService service = service(KEY, Clock.systemUTC());

    JWKSet set = JWKSet.parse(service.jwks());
    assertEquals(1, set.getKeys().size());
    RSAKey published = set.getKeys().get(0).toRSAKey();

    assertFalse(published.isPrivate());
    assertEquals(service.keyId(), published.getKeyID());
    assertEquals("sig", published.getKeyUse().getValue());
    assertEquals("RS256", published.getAlgorithm().getName());
    for (String secretPart : new String[] { "\"d\"", "\"p\"", "\"q\"", "\"dp\"", "\"dq\"", "\"qi\"" })
      assertFalse(service.jwks().contains(secretPart), "o JWKS não pode expor " + secretPart);

    // Quem só tem o JWKS valida o token (é o que o intra faz)
    var external = org.springframework.security.oauth2.jwt.NimbusJwtDecoder.withPublicKey(published.toRSAPublicKey()).build();
    assertEquals("7", external.decode(service.issue(user()).value()).getSubject());
  }

  // ---------- ataques à assinatura ----------

  // Confusão de algoritmo: assinar com HS256 usando a chave pública (que é pública) como se fosse segredo
  @Test
  void hs256TokenSignedWithThePublicKeyIsRejected() throws Exception {
    JwtService service = service(KEY, Clock.systemUTC());
    RSAKey published = JWKSet.parse(service.jwks()).getKeys().get(0).toRSAKey();

    for (byte[] hmacKey : new byte[][] { published.toRSAPublicKey().getEncoded(), "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8) }) {
      String header = base64Url(("{\"alg\":\"HS256\",\"typ\":\"JWT\",\"kid\":\"" + service.keyId() + "\"}").getBytes(StandardCharsets.UTF_8));
      String payload = base64Url(("{\"iss\":\"" + JwtService.ISSUER + "\",\"sub\":\"7\",\"role\":\"ADMIN\",\"username\":\"x\",\"exp\":"
          + (Instant.now().getEpochSecond() + 600) + "}").getBytes(StandardCharsets.UTF_8));
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(hmacKey, "HmacSHA256"));
      String forged = header + "." + payload + "." + base64Url(mac.doFinal((header + "." + payload).getBytes(StandardCharsets.UTF_8)));

      assertThrows(JwtException.class, () -> service.decoder().decode(forged));
    }
  }

  // ---------- configuração da chave ----------

  private static String pem(RSAPrivateCrtKey key, String lineBreak) {
    String body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8)).encodeToString(key.getEncoded());

    return ("-----BEGIN PRIVATE KEY-----\n" + body + "\n-----END PRIVATE KEY-----").replace("\n", lineBreak);
  }

  @Test
  void keyIsAcceptedAsPemOrAsSingleLineBase64() {
    String base64 = Base64.getEncoder().encodeToString(KEY.getEncoded());

    for (String value : new String[] { base64, pem(KEY, "\n"), pem(KEY, "\r\n"), pem(KEY, "\\n"), "  " + base64 + "\n" }) {
      RSAPrivateCrtKey parsed = JwtService.parsePrivateKey(value);

      assertEquals(KEY.getModulus(), parsed.getModulus());
      assertEquals(KEY.getPrivateExponent(), parsed.getPrivateExponent());
    }
  }

  @Test
  void missingOrInvalidKeyIsRefusedWithoutLeakingIt() throws Exception {
    for (String bad : new String[] { null, "", "   ", "lixo", "AAAA", "-----BEGIN PRIVATE KEY-----\nlixo\n-----END PRIVATE KEY-----" })
      assertThrows(IllegalStateException.class, () -> JwtService.parsePrivateKey(bad));

    // Formatos que parecem certos mas não servem: PKCS#1 e criptografada
    assertThrows(IllegalStateException.class, () -> JwtService.parsePrivateKey("-----BEGIN RSA PRIVATE KEY-----\nxx\n-----END RSA PRIVATE KEY-----"));
    assertThrows(IllegalStateException.class, () -> JwtService.parsePrivateKey("-----BEGIN ENCRYPTED PRIVATE KEY-----\nxx\n-----END ENCRYPTED PRIVATE KEY-----"));

    // Uma chave pública não é uma chave privada
    byte[] publicKey = java.security.KeyFactory.getInstance("RSA")
        .generatePublic(new java.security.spec.RSAPublicKeySpec(KEY.getModulus(), KEY.getPublicExponent())).getEncoded();
    assertThrows(IllegalStateException.class, () -> JwtService.parsePrivateKey(Base64.getEncoder().encodeToString(publicKey)));

    // A mensagem nunca traz o valor
    String secret = Base64.getEncoder().encodeToString(KEY.getEncoded()).substring(0, 60) + "!!";
    IllegalStateException e = assertThrows(IllegalStateException.class, () -> JwtService.parsePrivateKey(secret));
    assertFalse(e.getMessage().contains(secret));
  }

  @Test
  void keyLongerThan4096BitsIsRefused() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(8192);
    RSAPrivateCrtKey huge = (RSAPrivateCrtKey) generator.generateKeyPair().getPrivate();

    IllegalStateException e = assertThrows(IllegalStateException.class,
        () -> new JwtService(huge, Duration.ofMinutes(15), Clock.systemUTC()));
    assertTrue(e.getMessage().contains("4096"));
  }

  @Test
  void keyShorterThan2048BitsIsRefused() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(1024);
    RSAPrivateCrtKey weak = (RSAPrivateCrtKey) generator.generateKeyPair().getPrivate();

    assertThrows(IllegalStateException.class, () -> new JwtService(weak, Duration.ofMinutes(15), Clock.systemUTC()));
    assertThrows(IllegalStateException.class, () -> new JwtService((RSAPrivateCrtKey) null, Duration.ofMinutes(15), Clock.systemUTC()));
  }

  // Sem chave configurada a API não sobe (não existe chave efêmera no código de produção)
  @Test
  void missingKeyFailsStartup() {
    assertThrows(IllegalStateException.class, () -> new JwtService("", 15));
    assertThrows(IllegalStateException.class, () -> new JwtService(null, 15));
  }

  // Chave que decodifica mas não bate com a pública derivada (aqui, módulo alterado): falha na subida, não ao validar tokens
  @Test
  void corruptedKeyThatStillDecodesIsRefused() throws Exception {
    var spec = new java.security.spec.RSAPrivateCrtKeySpec(KEY.getModulus().add(java.math.BigInteger.TWO), KEY.getPublicExponent(),
        KEY.getPrivateExponent(), KEY.getPrimeP(), KEY.getPrimeQ(), KEY.getPrimeExponentP(), KEY.getPrimeExponentQ(),
        KEY.getCrtCoefficient());
    RSAPrivateCrtKey corrupted = (RSAPrivateCrtKey) java.security.KeyFactory.getInstance("RSA").generatePrivate(spec);

    IllegalStateException e = assertThrows(IllegalStateException.class,
        () -> new JwtService(corrupted, Duration.ofMinutes(15), Clock.systemUTC()));
    assertTrue(e.getMessage().contains("corrupted"));
  }

  // ---------- o JWT_SECRET agora só serve para os refresh tokens ----------

  @Test
  void refreshTokenServiceRefusesWeakSecrets() {
    for (String weak : new String[] { null, "curto", "a".repeat(40), "ab".repeat(20), "12345678".repeat(5) }) {
      IllegalStateException e = assertThrows(IllegalStateException.class, () -> new RefreshTokenService(
          org.mockito.Mockito.mock(com.minhascontasdb.persistence.RefreshTokenPersistence.class),
          org.mockito.Mockito.mock(com.minhascontasdb.persistence.UserPersistence.class),
          weak, Duration.ofDays(7), Duration.ofDays(30), Duration.ZERO, 10, Clock.systemUTC()));
      if (weak != null)
        assertFalse(e.getMessage().contains(weak));
    }
  }

  // O exp do JWT só tem segundos inteiros: o expiresAt devolvido ao cliente tem que ser exatamente esse instante
  @Test
  void returnedExpiryMatchesTheTokenExpClaimEvenWithSubSecondClock() {
    Instant now = Instant.parse("2026-01-01T12:00:00.789Z");
    JwtService service = service(KEY, Clock.fixed(now, ZoneOffset.UTC));

    JwtService.AccessToken token = service.issue(user());
    Jwt jwt = service.decoder().decode(token.value());

    assertEquals(jwt.getExpiresAt(), token.expiresAt());
    assertEquals(Instant.parse("2026-01-01T12:15:00Z"), token.expiresAt());
  }
}
