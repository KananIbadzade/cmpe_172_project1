package edu.sjsu.cmpe172.advising.service;

import edu.sjsu.cmpe172.advising.dto.SlotPageResponse;
import edu.sjsu.cmpe172.advising.dto.SlotResponse;
import edu.sjsu.cmpe172.advising.repository.SlotJdbcRepository;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

@Service
public class AvailableSlotPages {

    public static final String CACHE_NAME = "availableSlots";

    public record Page(SlotPageResponse result, OffsetDateTime firstStart) {}

    private final SlotJdbcRepository repository;
    private final Clock clock;

    public AvailableSlotPages(SlotJdbcRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Cacheable(cacheNames = CACHE_NAME, sync = true)
    public Page cached(Long providerId, Long serviceId, LocalDate date, int page, int size) {
        return load(providerId, serviceId, date, page, size);
    }

    @CacheEvict(cacheNames = CACHE_NAME, allEntries = true)
    public void evict() {
        // Spring clears all cached pages after the booking transaction commits.
    }

    Page load(Long providerId, Long serviceId, LocalDate date, int page, int size) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        var availability = repository.summarizeAvailable(providerId, serviceId, date, now);
        List<SlotResponse> items = repository.findAvailable(providerId, serviceId, date, now, size, page * size)
                .stream()
                .map(SlotService::toResponse)
                .toList();
        int totalPages = (int) Math.ceil((double) availability.total() / size);
        var result = new SlotPageResponse(items, page, size, availability.total(), totalPages);
        return new Page(result, availability.firstStart());
    }

    boolean hasStarted(Page page) {
        return page.firstStart() != null && !page.firstStart().isAfter(OffsetDateTime.now(clock));
    }
}
