package com.chozy.server.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.*;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {"app.security.limit.enabled=true", "app.security.limit.total=2",
    "app.security.limit.writes=1"})
@AutoConfigureMockMvc
class RequestLimitFilterTest {
  @Test
  void limitsBeforeAuthenticationAndIgnoresUntrustedHeaders(@Autowired MockMvc mvc) throws Exception {
    mvc.perform(post("/auth/login")).andExpect(status().is4xxClientError());
    mvc.perform(post("/search/screenings").header("X-Forwarded-For", "192.0.2.7"))
        .andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"))
        .andExpect(jsonPath("$.code").value("C013"));
    mvc.perform(get("/my/dashboard")).andExpect(status().isUnauthorized());
    mvc.perform(get("/my/dashboard")).andExpect(status().isTooManyRequests());
  }

  @Test
  void independentPeersAndExpiry() throws Exception {
    var time = new AtomicLong();
    var filter = new RequestLimitFilter(new SecurityErrorWriter(new ObjectMapper()), time::get, 1, 1);
    var request = new MockHttpServletRequest("GET", "/");
    filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
    time.set(Duration.ofMillis(59500).toNanos());
    var denied = new MockHttpServletResponse();
    filter.doFilter(request, denied, new MockFilterChain());
    assertThat(denied.getHeader("Retry-After")).isEqualTo("1");
    var other = new MockHttpServletResponse();
    var secondPeer = new MockHttpServletRequest("GET", "/");
    secondPeer.setRemoteAddr("192.0.2.1");
    filter.doFilter(secondPeer, other, new MockFilterChain());
    assertThat(other.getStatus()).isEqualTo(200);
    time.set(Duration.ofMinutes(1).toNanos());
    var next = new MockHttpServletResponse();
    filter.doFilter(request, next, new MockFilterChain());
    assertThat(next.getStatus()).isEqualTo(200);
  }
}
