package com.neuedu.cloudhospital.modules.triage.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.neuedu.cloudhospital.modules.triage.mapper.RegistrationStore;
import com.neuedu.cloudhospital.shared.dto.RegistrationDTO;
import com.neuedu.cloudhospital.shared.enums.RegistrationStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

class RegistrationRiskTipServiceTest {
    private RegistrationStore store;
    private RegistrationRiskTipService service;

    @BeforeEach
    void setUp() {
        store = mock(RegistrationStore.class);
        service = new RegistrationRiskTipService(store);
    }

    @Test
    void secondRegistrationDoesNotTip() {
        RegistrationDTO original = registration(101L);
        when(store.countRecentRegistrations(101L)).thenReturn(2);

        RegistrationDTO result = service.decorate(original);

        assertThat(result).isSameAs(original);
        assertThat(result.riskTip()).isNull();
    }

    @Test
    void thirdRegistrationTips() {
        RegistrationDTO original = registration(101L);
        when(store.countRecentRegistrations(101L)).thenReturn(3);

        RegistrationDTO result = service.decorate(original);

        assertThat(result.registrationId()).isEqualTo(501L);
        assertThat(result.sessionId()).isEqualTo(701L);
        assertThat(result.riskTip()).contains("操作较频繁");
        verify(store).countRecentRegistrations(101L);
    }

    @Test
    void patientsAreCountedIndependently() {
        RegistrationDTO first = registration(101L);
        RegistrationDTO second = registration(102L);
        when(store.countRecentRegistrations(101L)).thenReturn(3);
        when(store.countRecentRegistrations(102L)).thenReturn(2);

        assertThat(service.decorate(first).riskTip()).contains("操作较频繁");
        assertThat(service.decorate(second).riskTip()).isNull();
        verify(store).countRecentRegistrations(101L);
        verify(store).countRecentRegistrations(102L);
    }

    @Test
    void statisticsFailureReturnsOriginalRegistration() {
        RegistrationDTO original = registration(101L);
        when(store.countRecentRegistrations(101L))
                .thenThrow(new DataAccessResourceFailureException("statistics unavailable"));

        RegistrationDTO result = service.decorate(original);

        assertThat(result).isSameAs(original);
        assertThat(result.riskTip()).isNull();
    }

    private static RegistrationDTO registration(long patientId) {
        return new RegistrationDTO(501L, patientId, 401L, 601L, 701L,
                RegistrationStatus.BOOKED, null);
    }
}
