package com.minhascontasdb.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.minhascontasdb.dto.Errors.DuplicateDataError;
import com.minhascontasdb.dto.Errors.InvalidArgumentsError;
import com.minhascontasdb.dto.Errors.NotFoundError;
import com.minhascontasdb.persistence.LogRequestPersistence;
import com.minhascontasdb.persistence.UserPersistence;

// Pedidos de logs que o intra repassa à API. O intra registra (POST /internal/log-requests) e conclui; o cliente logado consulta o
// que está pendente para ele (GET /log-requests/pending) e recebe o endereço do intra e um ticket curto para enviar os arquivos
@Service
public class LogRequestService {
  // Vida máxima de um pedido: o intra usa 7 dias; o teto aqui só barra valores absurdos
  static final Duration MAX_LIFETIME = Duration.ofDays(30);
  // Quanto tempo um pedido vencido ainda fica na tabela antes da limpeza
  static final Duration PURGE_AFTER = Duration.ofDays(1);

  public record Registration(LogRequest request, boolean created) {
  }

  public record Pending(LogRequest request, String uploadUrl, JwtService.AccessToken ticket) {
  }

  private final LogRequestPersistence requests;
  private final UserPersistence users;
  private final JwtService jwtService;
  private final String intraUrl;
  private final Duration ticketTtl;
  private final Clock clock;

  @Autowired
  public LogRequestService(LogRequestPersistence requests, UserPersistence users, JwtService jwtService,
      @Value("${intra.url:}") String intraUrl,
      @Value("${intra.ticket-minutes:10}") long ticketMinutes) {
    this(requests, users, jwtService, intraUrl, Duration.ofMinutes(ticketMinutes), Clock.systemUTC());
  }

  public LogRequestService(LogRequestPersistence requests, UserPersistence users, JwtService jwtService, String intraUrl,
      Duration ticketTtl, Clock clock) {
    String url = intraUrl == null ? "" : intraUrl.strip();
    if (!url.isEmpty())
      requireSafeIntraUrl(url);
    if (ticketTtl.compareTo(Duration.ofMinutes(1)) < 0 || ticketTtl.compareTo(Duration.ofHours(1)) > 0)
      throw new IllegalStateException("intra.ticket-minutes must be between 1 and 60");

    this.requests = requests;
    this.users = users;
    this.jwtService = jwtService;
    this.intraUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    this.ticketTtl = ticketTtl;
    this.clock = clock;
  }

  // O ticket e os logs vão para este endereço: tem que ser https (http só para a máquina local), sem usuário e senha na URL, sem query
  // nem fragmento. A mensagem não repete o valor (a URL pode trazer credencial)
  static void requireSafeIntraUrl(String url) {
    String message = "INTRA_URL must be an https address (http only for localhost) without credentials, query or fragment";
    java.net.URI uri;
    try {
      uri = new java.net.URI(url);
    } catch (java.net.URISyntaxException e) {
      throw new IllegalStateException(message);
    }

    String host = uri.getHost();
    boolean local = "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
    boolean schemeOk = "https".equalsIgnoreCase(uri.getScheme()) || ("http".equalsIgnoreCase(uri.getScheme()) && local);
    if (!schemeOk || host == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
        || url.contains("@") || url.contains(" "))
      throw new IllegalStateException(message);
  }

  // Repetir o mesmo pedido (mesmos dados) devolve o que já existe, mesmo depois de vencido (até a limpeza, PURGE_AFTER depois do
  // vencimento; depois disso o retry é um pedido novo já vencido e dá 400): o intra pode tentar de novo depois de
  // uma resposta perdida, inclusive com duas chamadas ao mesmo tempo (só uma insere; a outra relê e compara)
  @Transactional
  public Registration register(UUID requestId, Long userId, LocalDate from, LocalDate to, Instant expiresAt) {
    if (requestId == null || userId == null || from == null || to == null || expiresAt == null)
      throw new InvalidArgumentsError("requestId, userId, from, to and expiresAt are required");
    if (from.isAfter(to))
      throw new InvalidArgumentsError("The start date must not be after the end date");

    // O banco guarda microssegundos: truncar antes de comparar deixa a repetição do pedido idempotente
    Instant expires = expiresAt.truncatedTo(ChronoUnit.MILLIS);

    Optional<LogRequest> existing = requests.findById(requestId);
    if (existing.isPresent())
      return new Registration(requireSame(existing.get(), userId, from, to, expires), false);

    // O prazo só vale para pedido novo: um retry do mesmo pedido depois do vencimento continua dando a mesma resposta
    Instant now = clock.instant();
    if (!expires.isAfter(now) || expires.isAfter(now.plus(MAX_LIFETIME)))
      throw new InvalidArgumentsError("expiresAt must be in the future and within " + MAX_LIFETIME.toDays() + " days");
    if (!users.existsById(userId))
      throw new NotFoundError("User not found");

    if (requests.insertIfAbsent(requestId, userId, from, to, now, expires) == 1)
      return new Registration(requests.findById(requestId).orElseThrow(), true);

    // Outra chamada registrou o mesmo id entre a leitura e o insert: vale o que ela gravou, se for o mesmo pedido
    return new Registration(requireSame(requests.findById(requestId).orElseThrow(), userId, from, to, expires), false);
  }

  private static LogRequest requireSame(LogRequest request, Long userId, LocalDate from, LocalDate to, Instant expires) {
    boolean same = request.getUserId().equals(userId) && request.getFromDate().equals(from) && request.getToDate().equals(to)
        && request.getExpiresAt().truncatedTo(ChronoUnit.MILLIS).equals(expires);
    if (!same)
      throw new DuplicateDataError("The request id is already used by another request");

    return request;
  }

  // Idempotente: concluir um pedido já concluído, ou que já saiu da tabela (limpeza), não é erro
  @Transactional
  public void complete(UUID requestId) {
    requests.findById(requestId).ifPresent(request -> {
      request.markCompleted(clock.instant());
      requests.save(request);
    });
  }

  // O pedido pendente mais antigo do usuário com o endereço de envio e um ticket novo. Vazio se não há pedido (ou se o intra não
  // está configurado: sem INTRA_URL não há para onde enviar)
  @Transactional(readOnly = true)
  public Optional<Pending> pendingFor(Long userId) {
    if (intraUrl.isEmpty())
      return Optional.empty();

    return requests.findFirstByUserIdAndCompletedAtIsNullAndExpiresAtAfterOrderByCreatedAtAsc(userId, clock.instant())
        .map(request -> new Pending(request, intraUrl + "/requests/" + request.getRequestId() + "/files",
            jwtService.issueUploadTicket(userId, request.getRequestId(), ticketTtl)));
  }

  @Scheduled(initialDelayString = "PT2M", fixedDelayString = "PT1H")
  public int purgeStale() {
    return requests.deleteExpiredBefore(clock.instant().minus(PURGE_AFTER));
  }
}
