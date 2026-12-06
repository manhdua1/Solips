package com.pandora.coreservice.repo;

import com.pandora.coreservice.entity.Department;
import com.pandora.coreservice.entity.Employee;
import com.pandora.coreservice.entity.EmployeeFaceEnrollment;
import com.pandora.coreservice.entity.EmployeeFaceSample;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.lang.reflect.Method;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RepositoryContractTest {

    @Test
    @DisplayName("EmployeeRepository.clearDepartmentByDepartmentId has @Modifying with flushAutomatically and clearAutomatically set to true")
    void employeeRepoClearDepartmentModifyingContract() throws NoSuchMethodException {
        Method method = EmployeeRepository.class.getMethod("clearDepartmentByDepartmentId", UUID.class);
        Modifying modifying = method.getAnnotation(Modifying.class);

        assertThat(modifying)
                .as("clearDepartmentByDepartmentId must be annotated with @Modifying")
                .isNotNull();
        assertThat(modifying.flushAutomatically())
                .as("flushAutomatically must be true to flush changes before bulk update")
                .isTrue();
        assertThat(modifying.clearAutomatically())
                .as("clearAutomatically must be true to invalidate persistence context after bulk update")
                .isTrue();
    }

    @Test
    @DisplayName("DepartmentRepository.clearManagerByManagerId has @Modifying with flushAutomatically and clearAutomatically set to true")
    void departmentRepoClearManagerModifyingContract() throws NoSuchMethodException {
        Method method = DepartmentRepository.class.getMethod("clearManagerByManagerId", UUID.class);
        Modifying modifying = method.getAnnotation(Modifying.class);

        assertThat(modifying)
                .as("clearManagerByManagerId must be annotated with @Modifying")
                .isNotNull();
        assertThat(modifying.flushAutomatically())
                .as("flushAutomatically must be true to flush changes before bulk update")
                .isTrue();
        assertThat(modifying.clearAutomatically())
                .as("clearAutomatically must be true to invalidate persistence context after bulk update")
                .isTrue();
    }

    @Test
    @DisplayName("EmployeeFaceSampleRepository.findActiveCandidateSamples has valid scalar projection contract")
    void employeeFaceSampleRepoCandidateQueryContract() throws NoSuchMethodException {
        Method method = EmployeeFaceSampleRepository.class.getMethod("findActiveCandidateSamples");
        Query query = method.getAnnotation(Query.class);

        assertThat(query).as("findActiveCandidateSamples must be annotated with @Query").isNotNull();
        assertThat(query.value())
                .contains("new com.pandora.coreservice.repo.StoredFaceSample(")
                .contains("JOIN s.enrollment en")
                .contains("JOIN Employee e ON en.employeeId = e.id")
                .contains("e.status = com.pandora.coreservice.entity.EmployeeStatus.ACTIVE")
                .contains("e.deletedAt IS NULL");

        var registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.dialect", "org.hibernate.dialect.MySQLDialect")
                .applySetting("hibernate.boot.allow_jdbc_metadata_access", false)
                .applySetting("hibernate.hbm2ddl.auto", "none")
                .build();
        try (var factory = new MetadataSources(registry)
                .addAnnotatedClass(Department.class)
                .addAnnotatedClass(Employee.class)
                .addAnnotatedClass(EmployeeFaceEnrollment.class)
                .addAnnotatedClass(EmployeeFaceSample.class)
                .buildMetadata().buildSessionFactory(); var session = factory.openSession()) {
            assertThat(session.createQuery(query.value(), StoredFaceSample.class).getParameters()).isEmpty();
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }
}
