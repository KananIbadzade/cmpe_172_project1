package edu.sjsu.cmpe172.advising.service;

import edu.sjsu.cmpe172.advising.domain.Appointment;
import edu.sjsu.cmpe172.advising.domain.AppointmentStatus;
import edu.sjsu.cmpe172.advising.domain.AvailabilitySlot;
import edu.sjsu.cmpe172.advising.domain.ReminderCandidate;
import edu.sjsu.cmpe172.advising.repository.AppointmentJdbcRepository;
import edu.sjsu.cmpe172.advising.repository.SlotJdbcRepository;
import edu.sjsu.cmpe172.advising.service.exception.BadRequestException;
import edu.sjsu.cmpe172.advising.service.exception.ForbiddenException;
import edu.sjsu.cmpe172.advising.service.exception.ResourceNotFoundException;
import edu.sjsu.cmpe172.advising.service.exception.SlotConflictException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;

@Service
public class AppointmentService {

    private static final Logger log = LoggerFactory.getLogger(AppointmentService.class);

    private final AppointmentJdbcRepository appointmentRepository;
    private final SlotJdbcRepository slotRepository;

    public AppointmentService(
            AppointmentJdbcRepository appointmentRepository,
            SlotJdbcRepository slotRepository) {
        this.appointmentRepository = appointmentRepository;
        this.slotRepository = slotRepository;
    }

    public List<Appointment> listForCustomer(long customerId) {
        return appointmentRepository.findByCustomerId(customerId);
    }

    public List<Appointment> listForProvider(long providerId) {
        return appointmentRepository.findByProviderId(providerId);
    }

    /** Booked appointments starting in (from, to] that have not had a reminder delivered yet. */
    public List<ReminderCandidate> listDueForReminder(OffsetDateTime from, OffsetDateTime to) {
        return appointmentRepository.findDueForReminder(from, to);
    }

    public void markReminderSent(long appointmentId) {
        appointmentRepository.markReminderSent(appointmentId);
    }

    /**
     * Book a free slot for a student. Locks the slot row so two concurrent bookers
     * cannot both succeed; the partial unique index is the final backstop.
     */
    @Transactional
    public Appointment book(long slotId, long customerId, String notes) {
        AvailabilitySlot slot = slotRepository.findByIdForUpdate(slotId)
                .orElseThrow(() -> new ResourceNotFoundException("Slot", slotId));

        if (slot.booked()) {
            throw new SlotConflictException("Slot " + slotId + " is already booked");
        }
        if (!slot.startTime().isAfter(OffsetDateTime.now())) {
            throw new BadRequestException("Slot " + slotId + " has already started");
        }

        try {
            long appointmentId = appointmentRepository.insert(
                    customerId,
                    slot.providerId(),
                    slot.id(),
                    slot.serviceId(),
                    notes);
            slotRepository.setBooked(slot.id(), true);
            return appointmentRepository.findById(appointmentId)
                    .orElseThrow(() -> new IllegalStateException("Booked appointment not found"));
        } catch (DuplicateKeyException ex) {
            log.warn("unique index rejected booking slotId={} customerId={}", slotId, customerId);
            throw new SlotConflictException("Slot " + slotId + " is already booked");
        }
    }

    /**
     * Cancel a BOOKED appointment. Only the owning student may cancel.
     */
    @Transactional
    public Appointment cancel(long appointmentId, long customerId) {
        Appointment appointment = appointmentRepository.findById(appointmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Appointment", appointmentId));

        if (appointment.customerId() != customerId) {
            log.warn("cancel denied appointmentId={} requestedBy={} ownerId={}",
                    appointmentId, customerId, appointment.customerId());
            throw new ForbiddenException("Only the appointment owner can cancel");
        }
        if (!AppointmentStatus.BOOKED.name().equals(appointment.status())) {
            throw new BadRequestException("Only BOOKED appointments can be cancelled");
        }

        // Lock the slot so cancel and a racing book serialize cleanly.
        slotRepository.findByIdForUpdate(appointment.slotId())
                .orElseThrow(() -> new ResourceNotFoundException("Slot", appointment.slotId()));

        if (!appointmentRepository.cancelBooked(appointmentId)) {
            throw new BadRequestException("Only BOOKED appointments can be cancelled");
        }
        slotRepository.setBooked(appointment.slotId(), false);

        return appointmentRepository.findById(appointmentId)
                .orElseThrow(() -> new IllegalStateException("Cancelled appointment not found"));
    }
}
