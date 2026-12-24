package com.chozy.server.home.config;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.chozy.server.home.service.*;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class HomePublicationCheckTest {
  @Test
  void requiresBothSuppliersAndComparableMarketDates() {
    var now = OffsetDateTime.now();
    var date = LocalDate.now();
    var supply = mock(RecommendedProductReader.class);
    var best = mock(CoupangBestReader.class);
    var naver = mock(NaverSeasonReader.class);
    var check = new HomePublicationCheck(supply, best, naver);
    assertThatIllegalStateException().isThrownBy(() -> check.run(null)).withMessageContaining("DOMEME");
    var item = mock(com.chozy.server.home.dto.RecommendedProducts.RecommendedProduct.class);
    when(supply.latest(any(), eq(1))).thenReturn(Optional.of(new RecommendedProductReader.Publication(now, List.of(item))));
    var category = mock(CoupangBestReader.PublishedCategory.class);
    doReturn(List.of(mock(com.chozy.server.home.dto.CoupangBestProducts.CoupangBestProduct.class))).when(category).items();
    when(best.latest()).thenReturn(Optional.of(new CoupangBestReader.Publication(now, List.of(category))));
    var theme = mock(NaverSeasonReader.PublishedTheme.class);
    doReturn(List.of(mock(NaverSeasonReader.PublishedKeyword.class))).when(theme).items();
    when(naver.latest(true)).thenReturn(Optional.of(new NaverSeasonReader.Publication(date, now, List.of(theme), null)));
    assertThatIllegalStateException().isThrownBy(() -> check.run(null)).withMessageContaining("comparable");
    when(naver.latest(true)).thenReturn(Optional.of(new NaverSeasonReader.Publication(date, now, List.of(theme),
        new NaverSeasonReader.ComparedPublication(date, now))));
    check.run(null);
  }
}
