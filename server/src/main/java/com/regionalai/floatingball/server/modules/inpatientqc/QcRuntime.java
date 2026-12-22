package com.regionalai.floatingball.server.modules.inpatientqc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityService;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpSessionRegistry;
import com.regionalai.floatingball.server.modules.config.service.ConfigService;
import com.regionalai.floatingball.server.modules.emrqc.service.SensitiveDataMasker;
import com.regionalai.floatingball.server.modules.org.mapper.AiOrgMapper;
import com.regionalai.floatingball.server.modules.phisemr.service.PhisEmrClient;
import com.regionalai.floatingball.server.modules.phisemr.service.PhisSessionScope;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class QcRuntime {
    @Bean
    QcAccess inpatientQcAccess(@Value("${floating-ball.inpatient-qc.enabled:false}") boolean live,
                               @Value("${floating-ball.inpatient-qc.simulation-enabled:false}") boolean simulation,
                               BbpSessionRegistry sessions, PhisSessionScope phis) {
        return new QcAccess(live, simulation, sessions, phis);
    }

    @Bean
    QcSource inpatientQcSource(QcAccess access, PhisEmrClient client, PhisSessionScope sessions) {
        return access.live() ? new PhisQcSource(client, sessions) : new SimulatedQcSource();
    }

    @Bean
    QcReader inpatientQcReader(QcAccess access, ConfigService configs, AiOrgMapper orgs,
                               OutboundSecurityService outbound, ObjectMapper json, SensitiveDataMasker masker,
                               @Value("${floating-ball.inpatient-qc.analysis-timeout-seconds:90}") int timeoutSeconds) {
        return access.live() ? new AiQcReader(access, configs, orgs, outbound, json, masker, timeoutSeconds)
            : new SimulatedQcReader();
    }
}
