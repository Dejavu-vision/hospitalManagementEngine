package com.curamatrix.hsm.service;

import com.curamatrix.hsm.entity.PlatformSetting;
import com.curamatrix.hsm.repository.PlatformSettingRepository;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Manages AI Template provider configuration & API keys (Gemini / OpenAI) with PostgreSQL persistence
 * and env fallback so Super Admin can configure AI once in the UI without touching Render/AWS env vars.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformAiKeyService {

    public static final String KEY_PROVIDER = "AI_TEMPLATE_PROVIDER";
    public static final String KEY_GEMINI_API_KEY = "AI_GEMINI_API_KEY";
    public static final String KEY_GEMINI_MODEL = "AI_GEMINI_MODEL";
    public static final String KEY_OPENAI_API_KEY = "AI_OPENAI_API_KEY";
    public static final String KEY_OPENAI_MODEL = "AI_OPENAI_MODEL";

    private final PlatformSettingRepository settingRepository;

    @Value("${ai.template.provider:AUTO}")
    private String envProvider;

    @Value("${ai.template.gemini.api-key:}")
    private String envGeminiKey;

    @Value("${ai.template.gemini.model:gemini-2.0-flash}")
    private String envGeminiModel;

    @Value("${ai.template.openai.api-key:}")
    private String envOpenaiKey;

    @Value("${ai.template.openai.model:gpt-4o-mini}")
    private String envOpenaiModel;

    private final AtomicReference<String> providerRef = new AtomicReference<>("AUTO");
    private final AtomicReference<String> geminiKeyRef = new AtomicReference<>("");
    private final AtomicReference<String> geminiModelRef = new AtomicReference<>("gemini-2.0-flash");
    private final AtomicReference<String> openaiKeyRef = new AtomicReference<>("");
    private final AtomicReference<String> openaiModelRef = new AtomicReference<>("gpt-4o-mini");

    private volatile LocalDateTime lastUpdated;
    private volatile LocalDateTime lastSuccessfulUse;
    private volatile LocalDateTime lastFailedUse;
    private volatile String lastFailureReason;
    private volatile int consecutiveFailures = 0;

    @PostConstruct
    public void init() {
        providerRef.set(resolveInitial(KEY_PROVIDER, envProvider, "AUTO").toUpperCase(Locale.ROOT));
        geminiKeyRef.set(resolveInitial(KEY_GEMINI_API_KEY, envGeminiKey, ""));
        geminiModelRef.set(resolveInitial(KEY_GEMINI_MODEL, envGeminiModel, "gemini-2.0-flash"));
        openaiKeyRef.set(resolveInitial(KEY_OPENAI_API_KEY, envOpenaiKey, ""));
        openaiModelRef.set(resolveInitial(KEY_OPENAI_MODEL, envOpenaiModel, "gpt-4o-mini"));
        lastUpdated = LocalDateTime.now();
        log.info("AI Template configuration initialized: provider={}, geminiConfigured={}, openaiConfigured={}",
                providerRef.get(), !geminiKeyRef.get().isBlank(), !openaiKeyRef.get().isBlank());
    }

    private String resolveInitial(String dbKey, String envVal, String fallback) {
        try {
            var opt = settingRepository.findBySettingKey(dbKey);
            if (opt.isPresent() && opt.get().getSettingValue() != null && !opt.get().getSettingValue().isBlank()) {
                return opt.get().getSettingValue().trim();
            }
        } catch (Exception e) {
            log.warn("Could not read platform setting {} during init: {}", dbKey, e.getMessage());
        }
        return (envVal != null && !envVal.isBlank()) ? envVal.trim() : fallback;
    }

    public String getProvider() {
        return providerRef.get();
    }

    public String getGeminiApiKey() {
        return geminiKeyRef.get();
    }

    public String getGeminiModel() {
        return geminiModelRef.get();
    }

    public String getOpenaiApiKey() {
        return openaiKeyRef.get();
    }

    public String getOpenaiModel() {
        return openaiModelRef.get();
    }

    @Transactional
    public AiSettingsStatus updateSettings(String provider,
                                           String geminiApiKey,
                                           String geminiModel,
                                           String openaiApiKey,
                                           String openaiModel,
                                           boolean clearGeminiKey,
                                           boolean clearOpenaiKey,
                                           String updatedBy) {
        if (provider != null && !provider.isBlank()) {
            String cleanProv = provider.trim().toUpperCase(Locale.ROOT);
            if (!cleanProv.equals("AUTO") && !cleanProv.equals("GEMINI") && !cleanProv.equals("OPENAI")) {
                throw new IllegalArgumentException("Provider must be AUTO, GEMINI, or OPENAI.");
            }
            upsertSetting(KEY_PROVIDER, cleanProv, updatedBy);
            providerRef.set(cleanProv);
        }
        if (clearGeminiKey) {
            upsertSetting(KEY_GEMINI_API_KEY, "", updatedBy);
            geminiKeyRef.set("");
        } else if (geminiApiKey != null && !geminiApiKey.trim().isEmpty()) {
            String cleanKey = geminiApiKey.trim();
            upsertSetting(KEY_GEMINI_API_KEY, cleanKey, updatedBy);
            geminiKeyRef.set(cleanKey);
        }
        if (geminiModel != null && !geminiModel.trim().isEmpty()) {
            String cleanModel = geminiModel.trim();
            upsertSetting(KEY_GEMINI_MODEL, cleanModel, updatedBy);
            geminiModelRef.set(cleanModel);
        }
        if (clearOpenaiKey) {
            upsertSetting(KEY_OPENAI_API_KEY, "", updatedBy);
            openaiKeyRef.set("");
        } else if (openaiApiKey != null && !openaiApiKey.trim().isEmpty()) {
            String cleanKey = openaiApiKey.trim();
            upsertSetting(KEY_OPENAI_API_KEY, cleanKey, updatedBy);
            openaiKeyRef.set(cleanKey);
        }
        if (openaiModel != null && !openaiModel.trim().isEmpty()) {
            String cleanModel = openaiModel.trim();
            upsertSetting(KEY_OPENAI_MODEL, cleanModel, updatedBy);
            openaiModelRef.set(cleanModel);
        }

        lastUpdated = LocalDateTime.now();
        consecutiveFailures = 0;
        lastFailureReason = null;
        return getStatus();
    }

    private void upsertSetting(String key, String value, String updatedBy) {
        PlatformSetting ps = settingRepository.findBySettingKey(key)
                .orElseGet(() -> PlatformSetting.builder().settingKey(key).build());
        ps.setSettingValue(value);
        ps.setUpdatedBy(updatedBy);
        settingRepository.save(ps);
    }

    public void recordSuccess() {
        lastSuccessfulUse = LocalDateTime.now();
        consecutiveFailures = 0;
        lastFailureReason = null;
    }

    public void recordFailure(String reason) {
        lastFailedUse = LocalDateTime.now();
        lastFailureReason = reason;
        consecutiveFailures++;
    }

    public AiSettingsStatus getStatus() {
        String prov = providerRef.get();
        boolean hasGemini = geminiKeyRef.get() != null && !geminiKeyRef.get().isBlank();
        boolean hasOpenai = openaiKeyRef.get() != null && !openaiKeyRef.get().isBlank();
        String activeEngine = "OFFLINE_FALLBACK";
        if (("GEMINI".equals(prov) || ("AUTO".equals(prov) && hasGemini)) && hasGemini) {
            activeEngine = "GEMINI";
        } else if (("OPENAI".equals(prov) || ("AUTO".equals(prov) && hasOpenai)) && hasOpenai) {
            activeEngine = "OPENAI";
        }
        return new AiSettingsStatus(
                activeEngine,
                prov,
                hasGemini,
                maskKey(geminiKeyRef.get()),
                geminiModelRef.get(),
                hasOpenai,
                maskKey(openaiKeyRef.get()),
                openaiModelRef.get(),
                lastUpdated,
                lastSuccessfulUse,
                lastFailedUse,
                lastFailureReason,
                consecutiveFailures
        );
    }

    private String maskKey(String key) {
        if (key == null || key.isBlank()) return "NOT_SET";
        if (key.length() < 8) return "****";
        return key.substring(0, 4) + "****" + key.substring(key.length() - 4);
    }

    public record AiSettingsStatus(
            String activeEngine,
            String provider,
            boolean geminiConfigured,
            String geminiKeyPreview,
            String geminiModel,
            boolean openaiConfigured,
            String openaiKeyPreview,
            String openaiModel,
            LocalDateTime lastUpdated,
            LocalDateTime lastSuccessfulUse,
            LocalDateTime lastFailedUse,
            String lastFailureReason,
            int consecutiveFailures
    ) {}
}
