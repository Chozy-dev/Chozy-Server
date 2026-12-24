package com.chozy.server.favorite.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@Profile({"database", "dbdev"})
@ConditionalOnProperty(name = "app.favorites.tracking", havingValue = "true")
class FavoriteScheduling {
  @Bean
  ThreadPoolTaskScheduler taskScheduler() {
    return new ThreadPoolTaskScheduler();
  }

  @Bean
  ThreadPoolTaskScheduler favoriteScheduler() {
    var scheduler = new ThreadPoolTaskScheduler();
    scheduler.setThreadNamePrefix("favorite-");
    scheduler.setPoolSize(2);
    return scheduler;
  }
}
