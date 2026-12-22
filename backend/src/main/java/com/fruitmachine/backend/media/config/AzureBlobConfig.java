package com.fruitmachine.backend.media.config;

import com.fruitmachine.backend.media.storage.AzureBlobMediaStorage;
import com.fruitmachine.backend.media.storage.InMemoryMediaStorage;
import com.fruitmachine.backend.media.storage.MediaStorage;
import java.time.Clock;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * Issue #80: the media storage. A connection string is required except in the test profile (in-memory storage there); the dev profile
 * defaults to local Azurite and also creates missing containers (staging containers come from infra/azure/setup-storage.sh).
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MediaProperties.class)
public class AzureBlobConfig {
    static final String DEVELOPMENT_STORAGE = "UseDevelopmentStorage=true";

    @Bean
    public MediaStorage mediaStorage(MediaProperties properties, Environment environment, Clock clock) {
        boolean dev = environment.acceptsProfiles(Profiles.of("dev"));
        properties = withDevelopmentDefault(properties, dev);
        if (!properties.hasConnectionString()) {
            // Tests only: the test profile, or the flag the Maven test run sets for suites that run without that profile.
            if (environment.acceptsProfiles(Profiles.of("test"))
                    || environment.getProperty("app.media.in-memory-for-tests", Boolean.class, false)) {
                log.warn("Media storage: in memory (tests only)");
                return new InMemoryMediaStorage(properties.catalogContainer(), properties.privateContainer(), clock);
            }
            throw new IllegalStateException("AZURE_STORAGE_CONNECTION_STRING (app.media.connection-string) is required. Locally run Azurite"
                    + " (infra/docker-compose.yml) with the dev profile; on staging use the account created by infra/azure/setup-storage.sh");
        }
        var storage = AzureBlobMediaStorage.create(properties);
        if (dev) storage.ensureContainers();
        log.info("Media storage: Azure Blob, containers {} (public) and {} (private)", properties.catalogContainer(), properties.privateContainer());
        return storage;
    }

    /** The dev profile falls back to local Azurite on 127.0.0.1:10000 (well-known development account, not a secret), also when .env sets an empty value. */
    static MediaProperties withDevelopmentDefault(MediaProperties properties, boolean dev) {
        return dev && !properties.hasConnectionString() ? properties.withConnectionString(DEVELOPMENT_STORAGE) : properties;
    }
}
