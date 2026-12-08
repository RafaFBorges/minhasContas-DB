package com.minhascontasdb.service;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Service;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;

// Emite e valida o access token (JWT RS256, curto). Quem renova a sessão é o refresh token (RefreshTokenService).
// A chave privada fica só aqui; a pública sai em GET /.well-known/jwks.json, então outros serviços (ex.: intra) validam o token sem
// receber nenhum segredo
@Service
public class JwtService {
  public static final String ISSUER = "minhascontas-db";
  public static final String CLAIM_ROLE = "role";
  public static final String CLAIM_USERNAME = "username";
  public static final String CLAIM_REQUEST_ID = "request_id";
  // Para quem o token vale (claim aud). O access token leva só "minhascontas-api" (o intra, ao validar o token do admin que pede logs,
  // confere essa mesma audiência); o ticket de upload leva só "intra-upload". Cada lado recusa a audiência errada: o ticket não
  // abre rota da API e o access token não serve de ticket
  public static final String AUDIENCE_API = "minhascontas-api";
  public static final String AUDIENCE_INTRA_UPLOAD = "intra-upload";
  public static final String JWKS_PATH = "/.well-known/jwks.json";
  public static final int MIN_RSA_BITS = 2048;
  // Sem teto, uma chave de 8192+ bits sobe e deixa cada /login e /refresh bem mais caros em CPU
  public static final int MAX_RSA_BITS = 4096;

  public record AccessToken(String value, Instant expiresAt) {
  }

  private final RSAPrivateCrtKey privateKey;
  private final String keyId;
  private final String jwks;
  private final JwtEncoder encoder;
  private final JwtDecoder decoder;
  private final Duration accessTtl;
  private final Clock clock;

  @Autowired
  public JwtService(@Value("${jwt.private-key:}") String privateKey,
      @Value("${jwt.access-token-minutes:15}") long accessMinutes) {
    this(parsePrivateKey(privateKey), Duration.ofMinutes(accessMinutes), Clock.systemUTC());
  }

  // Só para os testes (o relógio e a chave vêm de fora): fora do pacote ninguém consegue emitir token com relógio arbitrário
  JwtService(RSAPrivateCrtKey privateKey, Duration accessTtl, Clock clock) {
    if (accessTtl.isZero() || accessTtl.isNegative())
      throw new IllegalStateException("jwt.access-token-minutes must be positive");
    requireStrongKey(privateKey);

    RSAPublicKey publicKey = publicKeyOf(privateKey);
    requireConsistentKey(privateKey, publicKey);
    RSAKey jwk;
    try {
      jwk = new RSAKey.Builder(publicKey)
          .privateKey(privateKey)
          .keyUse(KeyUse.SIGNATURE)
          .algorithm(JWSAlgorithm.RS256)
          .keyIDFromThumbprint()
          .build();
    } catch (JOSEException e) {
      throw new IllegalStateException("Could not build the signing key", e);
    }

    this.privateKey = privateKey;
    this.keyId = jwk.getKeyID();
    // Só a parte pública: o JWKS é servido sem login
    this.jwks = new JWKSet(jwk.toPublicJWK()).toString();
    this.encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(jwk)));

    // Sem tolerância de relógio: um token vencido é recusado na hora. O algoritmo é fixo em RS256: um token HS256 (ou "none")
    // é recusado, o que fecha o ataque de confusão de algoritmo (assinar com a chave pública como se fosse segredo)
    JwtTimestampValidator timestamps = new JwtTimestampValidator(Duration.ZERO);
    timestamps.setClock(clock);
    NimbusJwtDecoder nimbus = NimbusJwtDecoder.withPublicKey(publicKey).signatureAlgorithm(SignatureAlgorithm.RS256).build();
    nimbus.setJwtValidator(new DelegatingOAuth2TokenValidator<>(timestamps, new JwtIssuerValidator(ISSUER), audience(AUDIENCE_API)));
    this.decoder = nimbus;

    this.accessTtl = accessTtl;
    this.clock = clock;
  }

  // Aceita PKCS#8 em PEM ("BEGIN PRIVATE KEY", com quebras de linha ou "\n" literal) ou só o base64 dele numa linha.
  // As mensagens nunca trazem o valor da chave
  public static RSAPrivateCrtKey parsePrivateKey(String value) {
    String help = "JWT_PRIVATE_KEY must be an RSA private key of " + MIN_RSA_BITS + " to " + MAX_RSA_BITS + " bits in PKCS#8. "
        + "Generate one with: openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 | grep -v -- '-----' | tr -d '\\n'";
    if (value == null || value.isBlank())
      throw new IllegalStateException(help);
    if (value.contains("BEGIN RSA PRIVATE KEY"))
      throw new IllegalStateException("JWT_PRIVATE_KEY is PKCS#1; convert it with: openssl pkcs8 -topk8 -nocrypt");
    if (value.contains("BEGIN ENCRYPTED PRIVATE KEY"))
      throw new IllegalStateException("JWT_PRIVATE_KEY must not be encrypted");

    String base64 = value.replace("\\n", "\n").replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "").replaceAll("\\s", "");
    try {
      PrivateKey key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
      if (!(key instanceof RSAPrivateCrtKey crt))
        throw new IllegalStateException(help);

      return crt;
    } catch (IllegalArgumentException e) {
      // Sem a causa: a mensagem do decodificador de base64 cita um caractere do valor
      throw new IllegalStateException(help);
    } catch (GeneralSecurityException e) {
      // A causa (erro do provider JCA) não traz os bytes da chave e ajuda a diagnosticar
      throw new IllegalStateException(help, e);
    }
  }

  private static void requireStrongKey(RSAPrivateCrtKey key) {
    if (key == null || key.getModulus().bitLength() < MIN_RSA_BITS || key.getModulus().bitLength() > MAX_RSA_BITS)
      throw new IllegalStateException("JWT_PRIVATE_KEY must have between " + MIN_RSA_BITS + " and " + MAX_RSA_BITS + " bits");
  }

  // Uma chave corrompida que ainda decodifica emitiria tokens que o JWKS (montado com n e e) não consegue verificar, sem nenhum erro
  // no log: assina um texto e confere com a chave pública antes de subir
  private static void requireConsistentKey(RSAPrivateCrtKey privateKey, RSAPublicKey publicKey) {
    String message = "JWT_PRIVATE_KEY is corrupted: it does not match its own public key";
    boolean matches;
    try {
      byte[] data = "jwt-private-key-check".getBytes(StandardCharsets.UTF_8);
      Signature signer = Signature.getInstance("SHA256withRSA");
      signer.initSign(privateKey);
      signer.update(data);
      byte[] signature = signer.sign();

      Signature verifier = Signature.getInstance("SHA256withRSA");
      verifier.initVerify(publicKey);
      verifier.update(data);
      matches = verifier.verify(signature);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(message, e);
    }

    if (!matches)
      throw new IllegalStateException(message);
  }

  private static RSAPublicKey publicKeyOf(RSAPrivateCrtKey key) {
    try {
      BigInteger exponent = key.getPublicExponent();

      return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(key.getModulus(), exponent));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Could not derive the public key", e);
    }
  }

  public AccessToken issue(User user) {
    Instant now = clock.instant();
    // O claim exp só tem segundos inteiros e o validador não tem tolerância: o expiresAt devolvido ao cliente tem que ser o mesmo
    // instante, senão quem renova exatamente nele manda um token vencido até 1 s antes
    Instant expiresAt = now.plus(accessTtl).truncatedTo(ChronoUnit.SECONDS);

    JwtClaimsSet claims = JwtClaimsSet.builder()
        .issuer(ISSUER)
        .subject(String.valueOf(user.getId()))
        .issuedAt(now)
        .expiresAt(expiresAt)
        .audience(java.util.List.of(AUDIENCE_API))
        .claim(CLAIM_USERNAME, user.getUser())
        .claim(CLAIM_ROLE, user.getRole().name())
        .build();

    String token = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).build(), claims))
        .getTokenValue();

    return new AccessToken(token, expiresAt);
  }

  // Ticket de upload de logs para o intra: curto, só para um pedido e só para o dono dele (sub). Não serve como access token
  public AccessToken issueUploadTicket(Long userId, UUID requestId, Duration ttl) {
    Instant now = clock.instant();
    Instant expiresAt = now.plus(ttl).truncatedTo(ChronoUnit.SECONDS);

    JwtClaimsSet claims = JwtClaimsSet.builder()
        .issuer(ISSUER)
        .subject(String.valueOf(userId))
        .issuedAt(now)
        .expiresAt(expiresAt)
        .id(UUID.randomUUID().toString())
        .audience(java.util.List.of(AUDIENCE_INTRA_UPLOAD))
        .claim(CLAIM_REQUEST_ID, requestId.toString())
        .build();

    String token = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).build(), claims))
        .getTokenValue();

    return new AccessToken(token, expiresAt);
  }

  private static OAuth2TokenValidator<Jwt> audience(String expected) {
    OAuth2Error error = new OAuth2Error("invalid_token", "The token audience is not valid", null);

    return jwt -> jwt.getAudience() != null && jwt.getAudience().contains(expected)
        ? OAuth2TokenValidatorResult.success()
        : OAuth2TokenValidatorResult.failure(error);
  }

  public JwtDecoder decoder() {
    return decoder;
  }

  // Conjunto de chaves públicas (JWKS, RFC 7517) que o GET /.well-known/jwks.json devolve
  public String jwks() {
    return jwks;
  }

  String keyId() {
    return keyId;
  }

  // Mesma chave e mesma duração com outro relógio (os testes de token vencido precisam da chave do contexto)
  JwtService withClock(Clock other) {
    return new JwtService(privateKey, accessTtl, other);
  }
}
