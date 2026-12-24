package com.chozy.server.notification.service;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;

class FavoriteMailWorkerTest {
  @Test
  void acceptsOnlyOnePlainMailbox() {
    assertThat(FavoriteMailWorker.address("seller@example.com")).isEqualTo("seller@example.com");
    for (String address : new String[]{"user", "a@example.com,b@example.com",
        "a@example.com\r\nBcc: other@example.com", "Seller <a@example.com>"}) {
      assertThatIllegalArgumentException().isThrownBy(() -> FavoriteMailWorker.address(address));
    }
  }
}
