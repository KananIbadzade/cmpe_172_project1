package edu.sjsu.cmpe172.advising;

import edu.sjsu.cmpe172.advising.domain.Appointment;
import edu.sjsu.cmpe172.advising.repository.SlotJdbcRepository;
import edu.sjsu.cmpe172.advising.service.AppointmentService;
import edu.sjsu.cmpe172.advising.service.exception.BadRequestException;
import edu.sjsu.cmpe172.advising.service.exception.ForbiddenException;
import edu.sjsu.cmpe172.advising.service.exception.SlotConflictException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;

@SpringBootTest
@Transactional
@Sql({"/reset-data.sql", "/db/migration/V2__seed_demo_data.sql"})
class AppointmentServiceTests {

    private static final long ALEX_ID = 4L;
    private static final long JORDAN_ID = 5L;

    @Autowired
    private AppointmentService appointmentService;

    @MockitoSpyBean
    private SlotJdbcRepository slotRepository;

    @Test
    void bookCreatesBookedAppointment() {
        Appointment booked = appointmentService.book(2L, ALEX_ID, "Service-level book");
        assertThat(booked.status()).isEqualTo("BOOKED");
        assertThat(booked.slotId()).isEqualTo(2L);
        assertThat(booked.customerId()).isEqualTo(ALEX_ID);
    }

    @Test
    void bookRejectsAlreadyTakenSlot() {
        assertThatThrownBy(() -> appointmentService.book(1L, JORDAN_ID, "Nope"))
                .isInstanceOf(SlotConflictException.class)
                .hasMessageContaining("already booked");
    }

    @Test
    void cancelIsOwnerOnly() {
        assertThatThrownBy(() -> appointmentService.cancel(1L, JORDAN_ID))
                .isInstanceOf(ForbiddenException.class)
                .hasMessageContaining("owner");

        Appointment cancelled = appointmentService.cancel(1L, ALEX_ID);
        assertThat(cancelled.status()).isEqualTo("CANCELLED");
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void delayedCancellationCannotReopenRebookedSlot() throws Exception {
        CountDownLatch beforeSlotLock = new CountDownLatch(1);
        CountDownLatch rebooked = new CountDownLatch(1);
        Thread testThread = Thread.currentThread();
        doAnswer(call -> {
            if (Thread.currentThread() != testThread) {
                beforeSlotLock.countDown();
                assertThat(rebooked.await(5, TimeUnit.SECONDS)).isTrue();
            }
            return call.callRealMethod();
        }).when(slotRepository).findByIdForUpdate(1L);

        var pool = Executors.newSingleThreadExecutor();
        try {
            var delayedCancel = pool.submit(() -> appointmentService.cancel(1L, ALEX_ID));
            assertThat(beforeSlotLock.await(5, TimeUnit.SECONDS)).isTrue();
            appointmentService.cancel(1L, ALEX_ID);
            appointmentService.book(1L, JORDAN_ID, "Replacement booking");
            rebooked.countDown();

            assertThatThrownBy(() -> delayedCancel.get(5, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(BadRequestException.class);
            assertThat(slotRepository.findById(1L).orElseThrow().booked()).isTrue();
        } finally {
            rebooked.countDown();
            pool.shutdownNow();
        }
    }
}
