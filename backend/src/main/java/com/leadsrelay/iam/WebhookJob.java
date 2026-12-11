package com.leadsrelay.iam;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;import org.springframework.scheduling.annotation.Scheduled;import org.springframework.stereotype.Component;
@Component @ConditionalOnProperty(name="app.webhook-worker-enabled",havingValue="true") class WebhookJob{private final IntegrationService service;WebhookJob(IntegrationService service){this.service=service;}@Scheduled(fixedDelayString="${app.webhook-poll-ms:2000}")void process(){service.processDue();service.processDueMedia();service.processDueOutbound();}}
