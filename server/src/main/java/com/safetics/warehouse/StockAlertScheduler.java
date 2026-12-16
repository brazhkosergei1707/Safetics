package com.safetics.warehouse;

import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

import com.safetics.core.tenancy.TenantContext;

/**
 * Щоранку (за замовчуванням 05:00 UTC — 07:00 за Києвом) перераховує рівні тривоги запасів кожної активної
 * компанії й надсилає алерти, де рівень погіршився (витрата за добу зростає й без нових рапортів — дні йдуть).
 * Вимикається разом із планувальником змін ({@code safetics.scheduler.enabled=false}).
 */
@Configuration
@ConditionalOnProperty(name = "safetics.scheduler.enabled", havingValue = "true", matchIfMissing = true)
public class StockAlertScheduler {

    private static final Logger log = LoggerFactory.getLogger(StockAlertScheduler.class);

    private final JdbcClient db;
    private final TransactionTemplate transactions;
    private final ForecastService forecast;

    public StockAlertScheduler(JdbcClient db, TransactionTemplate transactions, ForecastService forecast) {
        this.db = db;
        this.transactions = transactions;
        this.forecast = forecast;
    }

    @Scheduled(cron = "${safetics.stock.alert-cron:0 0 5 * * *}", zone = "UTC")
    public void morning() {
        List<UUID> companies = transactions.execute(status -> {
            db.sql("select set_config('app.scheduler', 'on', true)").query(String.class).single();
            return db.sql("select id from company where status = 'active'").query(UUID.class).list();
        });
        for (UUID company : companies == null ? List.<UUID>of() : companies) {
            try {
                int raised = TenantContext.callAs(company, null, () -> forecast.checkAlerts(null));
                if (raised > 0) {
                    log.info("Stock alerts for company {}: {}", company, raised);
                }
            } catch (RuntimeException e) {
                log.warn("Stock alert check failed for company {}", company, e);
            }
        }
    }
}
