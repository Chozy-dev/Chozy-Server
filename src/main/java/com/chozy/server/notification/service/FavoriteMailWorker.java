package com.chozy.server.notification.service;

import jakarta.mail.internet.InternetAddress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile({"database", "dbdev"})
@ConditionalOnProperty(name = {"app.favorites.tracking", "app.favorites.email"}, havingValue = "true")
class FavoriteMailWorker {
  private static final Logger LOG = LoggerFactory.getLogger(FavoriteMailWorker.class);
  private final JdbcClient jdbc;
  private final JavaMailSender mail;
  private final String from;

  FavoriteMailWorker(JdbcClient jdbc, JavaMailSender mail, @Value("${app.favorites.sender}") String from) {
    this.jdbc = jdbc;
    this.mail = mail;
    this.from = address(from);
  }

  @Scheduled(fixedDelay = 5000, scheduler = "favoriteScheduler")
  void sendNext() {
    var pending = jdbc.sql("""
        WITH due AS (
          SELECT id FROM chozy.member_notifications
          WHERE email_due_at<=now() AND emailed_at IS NULL AND email_attempts<3
          ORDER BY email_due_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
        )
        UPDATE chozy.member_notifications n SET email_attempts=email_attempts+1,
          email_due_at=CASE WHEN email_attempts<2 THEN now()+interval '10 minutes' END
        FROM due WHERE n.id=due.id RETURNING n.id
        """).query(Long.class).optional();
    if (pending.isEmpty()) return;
    long id = pending.get();
    var message = jdbc.sql("""
        SELECT m.email, n.title FROM chozy.member_notifications n
        JOIN chozy.members m ON m.id=n.member_id AND m.withdrawn_at IS NULL
        JOIN chozy.member_favorites f ON f.id=n.favorite_id AND f.member_id=m.id AND f.deleted_at IS NULL
        LEFT JOIN chozy.member_notification_settings s ON s.member_id=m.id
        WHERE n.id=:id AND n.emailed_at IS NULL AND n.created_at>now()-interval '24 hours'
          AND coalesce(s.email_enabled,true)
          AND CASE n.type WHEN 'SUPPLY_PRICE' THEN coalesce(s.supply_price_enabled,true)
              WHEN 'SCORE_CHANGE' THEN coalesce(s.score_change_enabled,true)
              WHEN 'STOCK_OUT' THEN coalesce(s.stock_out_enabled,true)
              WHEN 'STOCK_RESTOCK' THEN coalesce(s.restock_enabled,true)
              WHEN 'SEARCH_VOLUME' THEN coalesce(s.search_volume_enabled,true) ELSE false END
        """).param("id", id).query((r,i) -> new Delivery(r.getString("email"), r.getString("title"))).optional();
    if (message.isEmpty()) {
      jdbc.sql("UPDATE chozy.member_notifications SET email_due_at=NULL WHERE id=:id").param("id", id).update();
      return;
    }
    try {
      var outgoing = new SimpleMailMessage();
      outgoing.setFrom(from);
      outgoing.setTo(address(message.get().email()));
      outgoing.setSubject("[Chozy] 관심상품 알림");
      outgoing.setText(message.get().title() + "\nChozy에 로그인해 알림 목록에서 확인해 주세요.");
      mail.send(outgoing);
      jdbc.sql("UPDATE chozy.member_notifications SET emailed_at=now(), email_due_at=NULL WHERE id=:id")
          .param("id", id).update();
    } catch (RuntimeException ex) {
      LOG.warn("Email delivery failed for notification {} ({})", id, ex.getClass().getSimpleName());
    }
  }

  static String address(String value) {
    try {
      var parsed = new InternetAddress(value, true);
      if (!value.equals(parsed.getAddress()) || parsed.isGroup() || value.contains("\r") || value.contains("\n"))
        throw new IllegalArgumentException("Invalid mailbox");
      return value;
    } catch (jakarta.mail.internet.AddressException ex) {
      throw new IllegalArgumentException("Invalid mailbox");
    }
  }

  private record Delivery(String email, String title) {}
}
