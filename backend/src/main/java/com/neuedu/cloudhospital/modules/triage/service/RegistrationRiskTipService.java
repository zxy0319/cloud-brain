package com.neuedu.cloudhospital.modules.triage.service;

import com.neuedu.cloudhospital.common.util.TraceIds;
import com.neuedu.cloudhospital.modules.triage.mapper.RegistrationStore;
import com.neuedu.cloudhospital.shared.dto.RegistrationDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * Adds an optional frequency warning after the registration transaction has committed.
 * Statistics failure must never change the registration result.
 */
@Service
@Profile({"mysql", "prod"})
public class RegistrationRiskTipService {
    private static final int FREQUENT_REGISTRATION_THRESHOLD = 3;
    private static final String FREQUENT_REGISTRATION_TIP =
            "您近期挂号操作较频繁，请确认是否为本人正常操作。";
    private static final Logger log = LoggerFactory.getLogger(RegistrationRiskTipService.class);

    private final RegistrationStore store;

    public RegistrationRiskTipService(RegistrationStore store) {
        this.store = store;
    }

    public RegistrationDTO decorate(RegistrationDTO result) {
        try {
            int recentCount = store.countRecentRegistrations(result.patientId());
            if (recentCount < FREQUENT_REGISTRATION_THRESHOLD) {
                return result;
            }
            return new RegistrationDTO(result.registrationId(), result.patientId(), result.scheduleId(),
                    result.encounterId(), result.sessionId(), result.status(), FREQUENT_REGISTRATION_TIP);
        } catch (DataAccessException ex) {
            log.warn("高频挂号统计失败，降级为不返回 riskTip，traceId={}", TraceIds.current(), ex);
            return result;
        }
    }
}
