package io.floci.aws.services.s3vectors.model;

import io.quarkus.runtime.annotations.RegisterForReflection;

@RegisterForReflection
public class TextSearchConfiguration {
    private String metadataKey;
    private String language;
    private String status;

    public TextSearchConfiguration() {}

    public TextSearchConfiguration(String metadataKey, String language, String status) {
        this.metadataKey = metadataKey;
        this.language = language;
        this.status = status;
    }

    public String getMetadataKey() { return metadataKey; }
    public void setMetadataKey(String metadataKey) { this.metadataKey = metadataKey; }

    public String getLanguage() { return language; }
    public void setLanguage(String language) { this.language = language; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
}
