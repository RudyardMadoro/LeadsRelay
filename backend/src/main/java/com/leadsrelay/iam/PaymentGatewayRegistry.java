package com.leadsrelay.iam;

import java.util.*;
import org.springframework.core.env.*;
import org.springframework.stereotype.Component;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;

@Component
@DependsOnDatabaseInitialization
class PaymentGatewayRegistry {
    final PaymentPolicy policy;
    private final Map<String,PaymentGateway> gateways=new HashMap<>();

    PaymentGatewayRegistry(PaymentPolicy cfg,List<PaymentGateway> adapters,Environment env,BillingStore b) {
        policy=cfg;
        for(var gateway:adapters)
            if(gateways.put(gateway.name(),gateway)!=null) throw new IllegalStateException("Duplicate payment gateway.");
        boolean production=env.acceptsProfiles(Profiles.of("prod | production"));
        boolean simulation=env.getProperty("app.billing-sandbox",Boolean.class,false);
        if((production && b.db.queryForObject("""
            select exists(select from merchant_environment where environment='TEST')
                or exists(select from billing_payment where provider='SANDBOX')
            """,Boolean.class)) || (simulation && b.db.queryForObject("select exists(select from merchant_environment where environment='LIVE')",Boolean.class)))
            throw new IllegalStateException("Test billing data cannot be used in production.");
        if(!cfg.enabled) return;
        cfg.validate(env);
        if(!gateways.containsKey(cfg.provider)) throw new IllegalStateException("Payment provider unavailable.");
        b.db.update("insert into merchant_environment(environment) values(?) on conflict do nothing",cfg.mode);
        if(!cfg.mode.equals(b.db.queryForObject("select environment from merchant_environment",String.class))
            || cfg.live && b.db.queryForObject("select exists(select from billing_payment where provider='SANDBOX')",Boolean.class))
            throw new IllegalStateException("Use separate databases for test and live billing.");
    }

    PaymentGateway get(String provider,PaymentGateway.Capability capability) {
        var adapter=gateways.get(provider);
        BillingStore.validate(policy.enabled && policy.provider.equals(provider) && adapter!=null &&
            adapter.capabilities().contains(capability),"This payment option is unavailable.");
        return adapter;
    }
    PaymentGateway get(PaymentGateway.Capability capability) { return get(policy.provider,capability); }
}
