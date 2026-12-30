package com.ecommerce.orderservice.messaging;

import com.ecommerce.orderservice.TestData;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProcessedEventCleanupTest {

    private final ProcessedEventRepository repository = mock(ProcessedEventRepository.class);
    private final ProcessedEventCleanup cleanup = new ProcessedEventCleanup(repository, TestData.properties(),
            Clock.fixed(TestData.NOW, ZoneOffset.UTC));

    @Test
    void deletesIdsOlderThanTheRetention() {
        when(repository.deleteProcessedBefore(TestData.NOW.minus(Duration.ofDays(14)))).thenReturn(3);

        assertThat(cleanup.deleteOldProcessed()).isEqualTo(3);
        verify(repository).deleteProcessedBefore(TestData.NOW.minus(Duration.ofDays(14)));
    }
}
