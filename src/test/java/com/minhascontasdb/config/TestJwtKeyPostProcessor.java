package com.minhascontasdb.config;

import java.util.Base64;
import java.util.Map;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import com.minhascontasdb.service.JwtServiceTestSupport;

// Só existe no classpath de teste (registrado em src/test/resources/META-INF/spring.factories): fornece uma chave RSA gerada na
// JVM dos testes quando nenhuma foi configurada. O código de produção não conhece chave efêmera: sem JWT_PRIVATE_KEY a API não sobe
public class TestJwtKeyPostProcessor implements EnvironmentPostProcessor, Ordered {
  private static final String KEY = Base64.getEncoder().encodeToString(JwtServiceTestSupport.generateKey().getEncoded());

  @Override
  public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
    String configured = environment.getProperty("jwt.private-key");
    if (configured == null || configured.isBlank())
      environment.getPropertySources().addFirst(new MapPropertySource("testJwtKey", Map.of("jwt.private-key", KEY)));
  }

  // Depois de carregar os application*.properties
  @Override
  public int getOrder() {
    return Ordered.LOWEST_PRECEDENCE;
  }
}
