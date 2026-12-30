package com.ecommerce.orderservice.messaging;

import com.ecommerce.orderservice.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

/**
 * Deletes ids of handled events once they are older than app.processed-events.retention, so the table stops growing.
 * Kafka only redelivers within minutes to hours, so the default 14 days is far longer than any redelivery.
 * Even if a very old event came back after its id was deleted, ReservationResultService ignores it because the
 * order is no longer PENDING. Every pod runs this; the delete is the same on each, so that is harmless.
 */
@Component
public class ProcessedEventCleanup {

    private static final Logger log = LoggerFactory.getLogger(ProcessedEventCleanup.class);

    private final ProcessedEventRepository repository;
    private final AppProperties properties;
    private final Clock clock;

    public ProcessedEventCleanup(ProcessedEventRepository repository, AppProperties properties, Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(cron = "${app.processed-events.cleanup-cron:0 30 3 * * *}")
    @Transactional
    public int deleteOldProcessed() {
        int deleted = repository.deleteProcessedBefore(clock.instant().minus(properties.processedEvents().retention()));
        if (deleted > 0) {
            log.info("Deleted {} processed event ids", deleted);
        }
        return deleted;
    }
}
