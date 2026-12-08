package com.minhascontasdb.controller;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minhascontasdb.persistence.LogRequestPersistence;
import com.minhascontasdb.persistence.UserPersistence;
import com.minhascontasdb.service.JwtService;
import com.minhascontasdb.service.LogRequest;
import com.minhascontasdb.service.LogRequestService;
import com.minhascontasdb.service.Role;
import com.minhascontasdb.service.User;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Pedidos de logs: o intra registra e conclui (rotas /internal, chave de serviço); o cliente logado consulta o próprio pendente
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("test")
@TestPropertySource(properties = {
    "intra.service-key=chave-de-servico-de-teste-com-mais-de-trinta-e-dois-bytes-9876543210",
    "intra.url=https://intra.test/" })
public class LogRequestTests {
  private static final String SERVICE_KEY = "chave-de-servico-de-teste-com-mais-de-trinta-e-dois-bytes-9876543210";
  private static final String PASSWORD = "S3nha-forte";

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private ObjectMapper objectMapper;

  @Autowired
  private UserPersistence userPersistence;

  @Autowired
  private LogRequestPersistence logRequestPersistence;

  @Autowired
  private LogRequestService logRequestService;

  @Autowired
  private PasswordEncoder passwordEncoder;

  @Autowired
  private JwtService jwtService;

  @Container
  @ServiceConnection
  static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15");

  private User newUser(Role role) {
    String username = "lr-" + UUID.randomUUID().toString().substring(0, 8);
    User user = new User("Log", username + "@test.com", passwordEncoder.encode(PASSWORD), username);
    user.setRole(role);

    return userPersistence.save(user);
  }

  private String accessToken(User user) throws Exception {
    String response = mockMvc.perform(post("/login").contentType(MediaType.APPLICATION_JSON)
        .content(objectMapper.writeValueAsString(Map.of("user", user.getUser(), "password", PASSWORD))))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

    return objectMapper.readTree(response).get("accessToken").asText();
  }

  private static String body(UUID requestId, Long userId, String from, String to, Instant expiresAt) {
    return "{\"requestId\":\"" + requestId + "\",\"userId\":" + userId + ",\"from\":\"" + from + "\",\"to\":\"" + to
        + "\",\"expiresAt\":\"" + expiresAt + "\"}";
  }

  private ResultActions register(String key, String json) throws Exception {
    var request = post("/internal/log-requests").contentType(MediaType.APPLICATION_JSON).content(json);
    if (key != null)
      request.header("X-Service-Key", key);

    return mockMvc.perform(request);
  }

  private ResultActions registerOk(User user, UUID requestId) throws Exception {
    return register(SERVICE_KEY, body(requestId, user.getId(), "2026-11-01", "2026-11-03", Instant.now().plus(Duration.ofDays(7))));
  }

  private ResultActions pending(String bearer) throws Exception {
    return mockMvc.perform(get("/log-requests/pending").header("Authorization", "Bearer " + bearer));
  }

  // ---------- rotas internas: só com a chave de serviço ----------

  @Test
  void internalRoutesRejectMissingAndWrongKey() throws Exception {
    User user = newUser(Role.USER);
    String json = body(UUID.randomUUID(), user.getId(), "2026-11-01", "2026-11-03", Instant.now().plus(Duration.ofDays(7)));

    register(null, json).andExpect(status().isUnauthorized()).andExpect(header().string("WWW-Authenticate", "ServiceKey"));
    register("chave-errada", json).andExpect(status().isUnauthorized());
    register("", json).andExpect(status().isUnauthorized());
    mockMvc.perform(post("/internal/log-requests/" + UUID.randomUUID() + "/complete")).andExpect(status().isUnauthorized());
  }

  // Nem o Admin, nem o System-like abrem a rota interna com token de usuário
  @Test
  void userTokensNeverOpenInternalRoutes() throws Exception {
    User admin = newUser(Role.ADMIN);
    String json = body(UUID.randomUUID(), admin.getId(), "2026-11-01", "2026-11-03", Instant.now().plus(Duration.ofDays(7)));

    mockMvc.perform(post("/internal/log-requests").contentType(MediaType.APPLICATION_JSON).content(json)
        .header("Authorization", "Bearer " + accessToken(admin))).andExpect(status().isUnauthorized());
  }

  // A chave de serviço não abre as rotas dos usuários
  @Test
  void serviceKeyDoesNotOpenUserRoutes() throws Exception {
    mockMvc.perform(get("/log-requests/pending").header("X-Service-Key", SERVICE_KEY)).andExpect(status().isUnauthorized());
    mockMvc.perform(get("/expense/user/1").header("X-Service-Key", SERVICE_KEY)).andExpect(status().isUnauthorized());
  }

  // ---------- registro ----------

  @Test
  void registerCreatesAndRepeatingTheSameRequestIsIdempotent() throws Exception {
    User user = newUser(Role.USER);
    UUID id = UUID.randomUUID();
    Instant expires = Instant.now().plus(Duration.ofDays(7));
    String json = body(id, user.getId(), "2026-11-01", "2026-11-03", expires);

    register(SERVICE_KEY, json).andExpect(status().isCreated())
        .andExpect(jsonPath("$.requestId").value(id.toString()))
        .andExpect(jsonPath("$.userId").value(user.getId()))
        .andExpect(jsonPath("$.from").value("2026-11-01"))
        .andExpect(jsonPath("$.to").value("2026-11-03"))
        .andExpect(jsonPath("$.completedAt").doesNotExist());

    register(SERVICE_KEY, json).andExpect(status().isOk());
    assertEquals(1, logRequestPersistence.findAll().stream().filter(r -> r.getRequestId().equals(id)).count());

    // O mesmo id com outros dados é conflito
    register(SERVICE_KEY, body(id, user.getId(), "2026-11-01", "2026-11-04", expires)).andExpect(status().isConflict());
    register(SERVICE_KEY, body(id, newUser(Role.USER).getId(), "2026-11-01", "2026-11-03", expires)).andExpect(status().isConflict());
  }

  @Test
  void registerValidatesTheRequest() throws Exception {
    User user = newUser(Role.USER);
    Instant future = Instant.now().plus(Duration.ofDays(7));

    register(SERVICE_KEY, body(UUID.randomUUID(), 999999999L, "2026-11-01", "2026-11-03", future)).andExpect(status().isNotFound());
    // Início depois do fim
    register(SERVICE_KEY, body(UUID.randomUUID(), user.getId(), "2026-11-04", "2026-11-03", future)).andExpect(status().isBadRequest());
    // Vencimento no passado ou longe demais
    register(SERVICE_KEY, body(UUID.randomUUID(), user.getId(), "2026-11-01", "2026-11-03", Instant.now().minusSeconds(5)))
        .andExpect(status().isBadRequest());
    register(SERVICE_KEY, body(UUID.randomUUID(), user.getId(), "2026-11-01", "2026-11-03", Instant.now().plus(Duration.ofDays(31))))
        .andExpect(status().isBadRequest());
    // Campos faltando, data inválida e JSON quebrado
    register(SERVICE_KEY, "{}").andExpect(status().isBadRequest());
    register(SERVICE_KEY, body(UUID.randomUUID(), user.getId(), "ontem", "2026-11-03", future)).andExpect(status().isBadRequest());
    register(SERVICE_KEY, "{").andExpect(status().isBadRequest());
  }

  // ---------- consulta do cliente ----------

  @Test
  void pendingRequiresLogin() throws Exception {
    mockMvc.perform(get("/log-requests/pending")).andExpect(status().isUnauthorized());
    mockMvc.perform(get("/log-requests/pending").header("Authorization", "Bearer lixo")).andExpect(status().isUnauthorized());
  }

  @Test
  void pendingIsEmptyWithoutRequests() throws Exception {
    pending(accessToken(newUser(Role.USER))).andExpect(status().isNoContent());
  }

  @Test
  void pendingReturnsTheOwnRequestWithUploadUrlAndAScopedTicket() throws Exception {
    User user = newUser(Role.USER);
    UUID id = UUID.randomUUID();
    registerOk(user, id).andExpect(status().isCreated());

    String json = pending(accessToken(user)).andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
        .andExpect(jsonPath("$.requestId").value(id.toString()))
        .andExpect(jsonPath("$.from").value("2026-11-01"))
        .andExpect(jsonPath("$.to").value("2026-11-03"))
        // A barra final do INTRA_URL não duplica
        .andExpect(jsonPath("$.uploadUrl").value("https://intra.test/requests/" + id + "/files"))
        .andReturn().getResponse().getContentAsString();
    JsonNode dto = objectMapper.readTree(json);

    // O ticket é assinado pela API (validável pelo JWKS), vale só para o intra, só para este pedido e só para este usuário
    Jwt ticket = decodeIgnoringAudience(dto.get("ticket").asText());
    assertEquals(String.valueOf(user.getId()), ticket.getSubject());
    assertEquals(java.util.List.of(JwtService.AUDIENCE_INTRA_UPLOAD), ticket.getAudience());
    assertEquals(id.toString(), ticket.getClaimAsString(JwtService.CLAIM_REQUEST_ID));
    assertEquals(Instant.parse(dto.get("ticketExpiresAt").asText()), ticket.getExpiresAt());
    assertTrue(ticket.getExpiresAt().isBefore(Instant.now().plus(Duration.ofMinutes(11))));

    // O ticket não é um access token: a API o recusa em qualquer rota
    mockMvc.perform(get("/log-requests/pending").header("Authorization", "Bearer " + dto.get("ticket").asText()))
        .andExpect(status().isUnauthorized());
    mockMvc.perform(get("/expense/user/" + user.getId()).header("Authorization", "Bearer " + dto.get("ticket").asText()))
        .andExpect(status().isUnauthorized());
  }

  // O decoder do serviço exige a audiência da API; o do intra exigiria a do upload. Aqui só se confere o conteúdo do ticket
  private Jwt decodeIgnoringAudience(String token) throws Exception {
    var key = com.nimbusds.jose.jwk.JWKSet.parse(jwtService.jwks()).getKeys().get(0).toRSAKey().toRSAPublicKey();

    return org.springframework.security.oauth2.jwt.NimbusJwtDecoder.withPublicKey(key).build().decode(token);
  }

  @Test
  void eachUserOnlySeesTheirOwnRequests() throws Exception {
    User owner = newUser(Role.USER);
    User other = newUser(Role.ADMIN);
    registerOk(owner, UUID.randomUUID()).andExpect(status().isCreated());

    pending(accessToken(other)).andExpect(status().isNoContent());
    pending(accessToken(owner)).andExpect(status().isOk());
  }

  @Test
  void oldestPendingComesFirstAndCompletedOnesDisappear() throws Exception {
    User user = newUser(Role.USER);
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    registerOk(user, first).andExpect(status().isCreated());
    registerOk(user, second).andExpect(status().isCreated());
    String token = accessToken(user);

    pending(token).andExpect(jsonPath("$.requestId").value(first.toString()));

    mockMvc.perform(post("/internal/log-requests/" + first + "/complete").header("X-Service-Key", SERVICE_KEY))
        .andExpect(status().isNoContent());
    // Concluir de novo não é erro
    mockMvc.perform(post("/internal/log-requests/" + first + "/complete").header("X-Service-Key", SERVICE_KEY))
        .andExpect(status().isNoContent());
    pending(token).andExpect(jsonPath("$.requestId").value(second.toString()));

    mockMvc.perform(post("/internal/log-requests/" + second + "/complete").header("X-Service-Key", SERVICE_KEY))
        .andExpect(status().isNoContent());
    pending(token).andExpect(status().isNoContent());
  }

  @Test
  void completingAnUnknownRequestIsNoContent() throws Exception {
    // Idempotente: o pedido pode já ter saído da tabela pela limpeza
    mockMvc.perform(post("/internal/log-requests/" + UUID.randomUUID() + "/complete").header("X-Service-Key", SERVICE_KEY))
        .andExpect(status().isNoContent());
    mockMvc.perform(post("/internal/log-requests/nao-e-uuid/complete").header("X-Service-Key", SERVICE_KEY))
        .andExpect(status().isBadRequest());
  }

  // Um retry idêntico depois do vencimento tem a mesma resposta (200), não vira 400
  @Test
  void repeatingAnAlreadyExpiredRequestStillReturnsOk() throws Exception {
    User user = newUser(Role.USER);
    UUID id = UUID.randomUUID();
    Instant expires = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.MILLIS);
    logRequestPersistence.save(new LogRequest(id, user.getId(), LocalDate.parse("2026-11-01"), LocalDate.parse("2026-11-03"),
        expires.minus(Duration.ofDays(7)), expires));

    register(SERVICE_KEY, body(id, user.getId(), "2026-11-01", "2026-11-03", expires)).andExpect(status().isOk());
    // Com dados diferentes continua sendo conflito
    register(SERVICE_KEY, body(id, user.getId(), "2026-11-01", "2026-11-04", expires)).andExpect(status().isConflict());
    // Um pedido novo já vencido continua sendo recusado
    register(SERVICE_KEY, body(UUID.randomUUID(), user.getId(), "2026-11-01", "2026-11-03", expires)).andExpect(status().isBadRequest());
  }

  // Duas chamadas simultâneas com o mesmo id (o intra repetindo depois de perder a resposta): uma cria, as outras recebem o mesmo
  // pedido, ninguém sobrescreve e ninguém leva erro
  @Test
  void concurrentRegistrationsOfTheSameRequestCreateItOnce() throws Exception {
    User user = newUser(Role.USER);
    UUID id = UUID.randomUUID();
    Instant expires = Instant.now().plus(Duration.ofDays(7));
    int calls = 8;
    var pool = java.util.concurrent.Executors.newFixedThreadPool(calls);
    var start = new java.util.concurrent.CountDownLatch(1);
    java.util.List<java.util.concurrent.Future<LogRequestService.Registration>> results = new java.util.ArrayList<>();
    try {
      for (int i = 0; i < calls; i++)
        results.add(pool.submit(() -> {
          start.await();

          return logRequestService.register(id, user.getId(), LocalDate.parse("2026-11-01"), LocalDate.parse("2026-11-03"), expires);
        }));
      start.countDown();

      int created = 0;
      for (var result : results)
        if (result.get(30, java.util.concurrent.TimeUnit.SECONDS).created())
          created++;

      assertEquals(1, created);
    } finally {
      pool.shutdownNow();
    }
    assertEquals(1, logRequestPersistence.findAll().stream().filter(r -> r.getRequestId().equals(id)).count());
  }

  @Test
  void expiredRequestsAreNotOffered() throws Exception {
    User user = newUser(Role.USER);
    Instant now = Instant.now();
    logRequestPersistence.save(new LogRequest(UUID.randomUUID(), user.getId(), LocalDate.parse("2026-11-01"),
        LocalDate.parse("2026-11-02"), now.minus(Duration.ofDays(8)), now.minusSeconds(60)));

    pending(accessToken(user)).andExpect(status().isNoContent());
  }

  @Test
  void purgeRemovesOnlyRequestsExpiredForMoreThanADay() {
    User user = newUser(Role.USER);
    Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    LogRequest old = logRequestPersistence.save(new LogRequest(UUID.randomUUID(), user.getId(), LocalDate.parse("2026-11-01"),
        LocalDate.parse("2026-11-02"), now.minus(Duration.ofDays(9)), now.minus(Duration.ofDays(2))));
    LogRequest recent = logRequestPersistence.save(new LogRequest(UUID.randomUUID(), user.getId(), LocalDate.parse("2026-11-01"),
        LocalDate.parse("2026-11-02"), now.minus(Duration.ofDays(8)), now.minus(Duration.ofHours(2))));

    logRequestPersistence.deleteExpiredBefore(now.minus(Duration.ofDays(1)));

    assertFalse(logRequestPersistence.existsById(old.getRequestId()));
    assertTrue(logRequestPersistence.existsById(recent.getRequestId()));
  }

  @Test
  void deletingTheUserRemovesTheirRequests() throws Exception {
    User user = newUser(Role.USER);
    UUID id = UUID.randomUUID();
    registerOk(user, id).andExpect(status().isCreated());

    userPersistence.deleteById(user.getId());

    assertFalse(logRequestPersistence.existsById(id));
  }

  // O access token vale para a API; o ticket de upload não (a audiência é outra)
  @Test
  void ticketIsRejectedByTheApiDecoder() {
    String ticket = jwtService.issueUploadTicket(7L, UUID.randomUUID(), Duration.ofMinutes(5)).value();

    assertThrows(JwtException.class, () -> jwtService.decoder().decode(ticket));
  }
}
