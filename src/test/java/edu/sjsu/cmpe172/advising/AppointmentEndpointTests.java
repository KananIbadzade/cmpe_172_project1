package edu.sjsu.cmpe172.advising;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Sql({"/reset-data.sql", "/db/migration/V2__seed_demo_data.sql"})
class AppointmentEndpointTests {

    private static final String ALEX = "alex.kim@sjsu.edu";
    private static final String JORDAN = "jordan.lee@sjsu.edu";
    private static final String PASSWORD = "password123";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @Transactional
    void studentCanBookAvailableSlot() throws Exception {
        MockHttpSession session = login(ALEX);

        mockMvc.perform(post("/api/student/appointments")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"slotId":2,"notes":"Need course plan help"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.slotId").value(2))
                .andExpect(jsonPath("$.customerId").value(4))
                .andExpect(jsonPath("$.status").value("BOOKED"));

        Boolean booked = jdbcTemplate.queryForObject(
                "SELECT is_booked FROM availability_slots WHERE id = 2", Boolean.class);
        assertThat(booked).isTrue();
    }

    @Test
    void bookingPastSlotReturns400AndCreatesNoAppointment() throws Exception {
        jdbcTemplate.update("""
                UPDATE availability_slots
                SET start_time = CURRENT_TIMESTAMP - INTERVAL '3 hours',
                    end_time = CURRENT_TIMESTAMP - INTERVAL '2 hours'
                WHERE id = 2
                """);

        mockMvc.perform(post("/api/student/appointments")
                        .session(login(ALEX))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"slotId\":2}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Slot 2 has already started"));

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM appointments WHERE slot_id = 2", Integer.class)).isZero();
    }

    @Test
    @Transactional
    void bookingAlreadyTakenSlotReturns409() throws Exception {
        MockHttpSession session = login(ALEX);

        mockMvc.perform(post("/api/student/appointments")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"slotId":1,"notes":"Should conflict"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(409));
    }

    @Test
    @Transactional
    void ownerCanCancelOwnAppointment() throws Exception {
        MockHttpSession session = login(ALEX);

        mockMvc.perform(post("/api/student/appointments/1/cancel").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        Boolean booked = jdbcTemplate.queryForObject(
                "SELECT is_booked FROM availability_slots WHERE id = 1", Boolean.class);
        assertThat(booked).isFalse();
    }

    @Test
    void advisorCanRemoveReopenedSlotAndPublishTheSameTimeAgain() throws Exception {
        MockHttpSession student = login(ALEX);
        MockHttpSession advisor = login("maria.chen@sjsu.edu");
        mockMvc.perform(post("/api/student/appointments/1/cancel").session(student))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/slots").param("size", "50"))
                .andExpect(jsonPath("$.items[*].id", hasItem(1)));

        mockMvc.perform(post("/advisor/slots/1/remove").session(advisor))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("message", "Slot removed."));
        mockMvc.perform(get("/api/slots").param("size", "50"))
                .andExpect(jsonPath("$.items[*].id", not(hasItem(1))));
        mockMvc.perform(get("/api/slots/1"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/student/appointments")
                        .session(student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"slotId\":1}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/student/appointments").session(student))
                .andExpect(jsonPath("$[?(@.id == 1)].status", hasItem("CANCELLED")));

        OffsetDateTime start = jdbcTemplate.queryForObject(
                "SELECT start_time FROM availability_slots WHERE id = 1",
                (rs, rowNum) -> rs.getObject("start_time", OffsetDateTime.class));
        ZoneId zone = ZoneId.systemDefault();
        DateTimeFormatter fieldFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");
        mockMvc.perform(post("/advisor/slots").session(advisor)
                        .param("serviceId", "1")
                        .param("startTime", start.atZoneSameInstant(zone).format(fieldFormat))
                        .param("endTime", start.plusMinutes(30).atZoneSameInstant(zone).format(fieldFormat)))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("message", "Slot published."));
    }

    @Test
    @Transactional
    void nonOwnerCancelReturns403() throws Exception {
        MockHttpSession session = login(JORDAN);

        mockMvc.perform(post("/api/student/appointments/1/cancel").session(session))
                .andExpect(status().isForbidden())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Only the appointment owner can cancel"));
    }

    @Test
    void myAppointmentsRequiresStudentSession() throws Exception {
        mockMvc.perform(get("/api/student/appointments"))
                .andExpect(status().isUnauthorized());

        MockHttpSession session = login(ALEX);
        mockMvc.perform(get("/api/student/appointments").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].customerId").value(4));
    }

    private MockHttpSession login(String email) throws Exception {
        MvcResult result = mockMvc.perform(post("/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(email, PASSWORD)))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }
}
