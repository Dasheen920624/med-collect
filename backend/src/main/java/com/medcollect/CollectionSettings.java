package com.medcollect;

import java.sql.Types;

import jakarta.validation.constraints.NotNull;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CollectionSettings {
    private static final String TRANSLATE = "translate_knowledge_to_chinese";
    private final Store store;

    enum OutputLanguage {
        CHINESE, SOURCE;

        static OutputLanguage fromSaved(OutputLanguage language) {
            return language == null ? CHINESE : language;
        }
    }

    record Options(@NotNull Boolean translateToChinese) {}

    CollectionSettings(Store store) {
        this.store = store;
    }

    Options options() {
        return new Options(outputLanguage() == OutputLanguage.CHINESE);
    }

    OutputLanguage outputLanguage() {
        String value = store.db().sql("SELECT setting_value FROM mc_settings WHERE setting_key=:key")
                .param("key", TRANSLATE).query(String.class).single();
        return "false".equals(value) ? OutputLanguage.SOURCE : OutputLanguage.CHINESE;
    }

    @Transactional
    Options save(Options options, String actor) {
        String value = options.translateToChinese().toString();
        store.db().sql("UPDATE mc_settings SET setting_value=:value WHERE setting_key=:key")
                .param("key", TRANSLATE).param("value", value, Types.CLOB).update();
        store.event("SETTINGS", TRANSLATE, "UPDATED", actor, value);
        return options;
    }
}
