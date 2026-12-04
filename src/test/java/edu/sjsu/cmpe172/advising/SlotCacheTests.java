package edu.sjsu.cmpe172.advising;

import edu.sjsu.cmpe172.advising.dto.SlotResponse;
import edu.sjsu.cmpe172.advising.notification.AppointmentNotifier;
import edu.sjsu.cmpe172.advising.repository.SlotJdbcRepository;
import edu.sjsu.cmpe172.advising.service.AvailableSlotPages;
import edu.sjsu.cmpe172.advising.service.SlotService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfEnvironmentVariable(named = "TEST_SLOT_CACHE", matches = "true")
@SpringBootTest(properties = "app.slots.cache.enabled=true")
@AutoConfigureMockMvc
@Sql({"/reset-data.sql", "/db/migration/V2__seed_demo_data.sql"})
class SlotCacheTests {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private SlotService slots;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CacheManager cacheManager;
    @MockitoSpyBean
    private SlotJdbcRepository slotRepository;
    @MockitoSpyBean
    private AppointmentNotifier notifier;
    @MockitoBean
    private Clock clock;

    private Instant now;

    @BeforeEach
    void prepareCache() {
        cacheManager.getCache(AvailableSlotPages.CACHE_NAME).clear();
        now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        when(clock.instant()).thenReturn(now);
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
    }

    @Test
    void repeatedRequestsReuseTheCachedPageAndFiltersGetSeparateEntries() throws Exception {
        for (int i = 0; i < 2; i++) {
            mvc.perform(get("/api/slots").param("providerId", "1").param("size", "1"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].id").value(2));
        }
        verify(slotRepository).findAvailable(eq(1L), isNull(), isNull(), any(), eq(1), eq(0));
        mvc.perform(get("/api/slots").param("providerId", "2").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].providerId").value(2));
    }

    @Test
    void bookingAndCancellationRefreshCachedAvailability() throws Exception {
        var student = ApiSteps.login(mvc, "sam.rivera@sjsu.edu");
        availableSlots().andExpect(jsonPath("$.items[*].id", hasItem(2)));
        doAnswer(call -> {
            assertThat(slots.listAvailableSlots(null, null, null, null, 50).items())
                    .extracting(SlotResponse::id).doesNotContain(2L);
            return call.callRealMethod();
        }).when(notifier).bookingConfirmed(any());

        long appointment = ApiSteps.book(mvc, student, 2);
        availableSlots().andExpect(jsonPath("$.items[*].id", not(hasItem(2))));
        mvc.perform(post("/api/student/appointments/{id}/cancel", appointment).session(student))
                .andExpect(status().isOk());
        availableSlots().andExpect(jsonPath("$.items[*].id", hasItem(2)));
    }

    @Test
    void publishingAndRemovingSlotsRefreshCachedAvailability() throws Exception {
        availableSlots().andExpect(jsonPath("$.totalItems").value(6));

        OffsetDateTime start = OffsetDateTime.now(clock).plusDays(7);
        long slotId = slots.createSlot(1, 1, start, start.plusMinutes(30)).id();
        availableSlots().andExpect(jsonPath("$.totalItems").value(7));
        slots.removeUnbookedSlot(slotId, 1);
        availableSlots().andExpect(jsonPath("$.totalItems").value(6));
    }

    @Test
    void laterPageRefreshesWhenAnEarlierSlotStarts() throws Exception {
        OffsetDateTime start = OffsetDateTime.now(clock).plusSeconds(10);
        jdbc.update("UPDATE availability_slots SET start_time = ?, end_time = ? WHERE id = 2",
                start, start.plusMinutes(30));
        getSecondPage().andExpect(jsonPath("$.totalItems").value(6));

        when(clock.instant()).thenReturn(now.plusSeconds(11));
        getSecondPage().andExpect(jsonPath("$.totalItems").value(5));
    }

    private ResultActions availableSlots() throws Exception {
        return mvc.perform(get("/api/slots").param("size", "50")).andExpect(status().isOk());
    }

    private ResultActions getSecondPage() throws Exception {
        return mvc.perform(get("/api/slots").param("page", "1").param("size", "1")).andExpect(status().isOk());
    }
}
