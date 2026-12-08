package com.minhascontasdb.config;

import java.io.IOException;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minhascontasdb.dto.Errors.InvalidAccessError;
import com.minhascontasdb.service.ServiceKey;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

// Autentica as rotas /internal (serviço a serviço) pelo cabeçalho X-Service-Key. Quem chega com a chave certa vira ROLE_SERVICE;
// sem chave, com chave errada ou com as rotas internas desligadas (INTRA_SERVICE_KEY em branco) é 401. Um token de usuário, de
// qualquer papel, nunca abre estas rotas, e a chave nunca abre as rotas dos usuários (só as /internal passam por este filtro)
public class ServiceKeyFilter extends OncePerRequestFilter {
  public static final String INTERNAL_PREFIX = "/internal/";
  public static final String ROLE = "ROLE_SERVICE";

  private final ServiceKey serviceKey;
  private final ObjectMapper mapper;

  public ServiceKeyFilter(ServiceKey serviceKey, ObjectMapper mapper) {
    this.serviceKey = serviceKey;
    this.mapper = mapper;
  }

  static boolean isInternal(HttpServletRequest request) {
    return UrlPathHelper.defaultInstance.getPathWithinApplication(request).startsWith(INTERNAL_PREFIX);
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !isInternal(request);
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (!serviceKey.matches(request.getHeader(ServiceKey.HEADER))) {
      SecurityConfig.writeError(response, mapper, HttpStatus.UNAUTHORIZED.value(), new InvalidAccessError().getResponse(),
          "ServiceKey");
      return;
    }

    SecurityContextHolder.getContext().setAuthentication(
        new UsernamePasswordAuthenticationToken("intra", null, List.of(new SimpleGrantedAuthority(ROLE))));
    chain.doFilter(request, response);
  }
}
