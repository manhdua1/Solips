package com.pandora.coreservice.repo;

import com.pandora.coreservice.entity.Department;
import com.pandora.coreservice.entity.Employee;
import com.pandora.coreservice.entity.Holiday;
import com.pandora.coreservice.entity.AttendanceLog;
import com.pandora.coreservice.entity.AttendanceCorrection;
import com.pandora.coreservice.entity.AttendanceCorrectionDecision;
import com.pandora.coreservice.entity.KioskDevice;
import com.pandora.coreservice.entity.Shift;
import com.pandora.coreservice.entity.ShiftAssignment;
import com.pandora.coreservice.entity.User;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AttendanceMappingTest {
    @Test
    void mapsMySqlTablesAndCompilesScheduleQueriesWithoutJdbc() throws Exception {
        var registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.dialect", "org.hibernate.dialect.MySQLDialect")
                .applySetting("hibernate.boot.allow_jdbc_metadata_access", false)
                .applySetting("hibernate.hbm2ddl.auto", "none")
                .applySetting("hibernate.physical_naming_strategy",
                        "org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl")
                .build();
        try {
            var metadata = new MetadataSources(registry)
                    .addAnnotatedClass(Shift.class)
                    .addAnnotatedClass(ShiftAssignment.class)
                    .addAnnotatedClass(Holiday.class)
                    .addAnnotatedClass(AttendanceLog.class)
                    .addAnnotatedClass(AttendanceCorrection.class)
                    .addAnnotatedClass(AttendanceCorrectionDecision.class)
                    .addAnnotatedClass(User.class)
                    .addAnnotatedClass(KioskDevice.class)
                    .addAnnotatedClass(Employee.class)
                    .addAnnotatedClass(Department.class)
                    .buildMetadata();
            try (var factory = metadata.buildSessionFactory(); var session = factory.openSession()) {
                String schedule = ShiftAssignmentRepository.class.getMethod("findSchedule", UUID.class,
                        LocalDate.class, LocalDate.class, org.springframework.data.domain.Pageable.class)
                        .getAnnotation(Query.class).value();
                assertEquals(3, session.createQuery(schedule, ShiftAssignment.class).getParameters().size());
                String conflicts = ShiftAssignmentRepository.class.getMethod("countConflicts", UUID.class,
                        com.pandora.coreservice.entity.AssignmentStatus.class, LocalDate.class,
                        com.pandora.coreservice.entity.ShiftType.class, Instant.class, Instant.class, UUID.class)
                        .getAnnotation(Query.class).value();
                assertEquals(7, session.createQuery(conflicts, Long.class).getParameters().size());
                for (var repository : new Class<?>[]{ShiftAssignmentRepository.class, AttendanceLogRepository.class,
                    AttendanceCorrectionRepository.class, AttendanceCorrectionDecisionRepository.class}) {
                    for (var method : repository.getDeclaredMethods()) {
                        var query = method.getAnnotation(Query.class);
                        if (query != null) {
                            assertDoesNotThrow(() -> session.createQuery(query.value(), Object.class), method.getName());
                        }
                    }
                }
                var table = metadata.getEntityBinding(Holiday.class.getName()).getTable();
                var dateKey = table.getUniqueKeys().get("uk_holiday_date");
                assertNotNull(dateKey);
                assertEquals("holiday_date", dateKey.getColumn(0).getName());
                var decision = metadata.getEntityBinding(AttendanceCorrectionDecision.class.getName());
                assertFalse(decision.isMutable());
                assertEquals("correction_id", decision.getTable().getPrimaryKey().getColumn(0).getName());
                assertFalse(metadata.getEntityBinding(AttendanceCorrection.class.getName()).isMutable());
                var repositories = new JpaRepositoryFactory(session);
                assertNotNull(repositories.getRepository(UserRepository.class));
                assertNotNull(repositories.getRepository(ShiftAssignmentRepository.class));
                assertNotNull(repositories.getRepository(AttendanceCorrectionRepository.class));
                assertNotNull(repositories.getRepository(AttendanceCorrectionDecisionRepository.class));
                assertNotNull(repositories.getRepository(KioskDeviceRepository.class));
                assertNotNull(repositories.getRepository(EmployeeRepository.class));
            }
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }
}