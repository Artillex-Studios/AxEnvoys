package com.artillexstudios.axenvoy.envoy;

import com.artillexstudios.axenvoy.utils.FileUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class Crates {
    private static final Logger LOGGER = LoggerFactory.getLogger(Crates.class);
    private static final Map<String, CrateType> TYPES = new ConcurrentHashMap<>();
    private static final File CRATE_TYPES_FOLDER = FileUtils.PLUGIN_DIRECTORY.resolve("crates/").toFile();

    public static void reload() {
        if (CRATE_TYPES_FOLDER.mkdirs()) {
            FileUtils.copyFromResource("crates");
        }

        Collection<File> files = org.apache.commons.io.FileUtils.listFiles(CRATE_TYPES_FOLDER, new String[]{"yaml", "yml"}, true);

        for (File file : files) {
            try {
                CrateType loaded = valueOf(file.getName().replace(".yml", "").replace(".yaml", ""));
                CrateType crateType = loaded == null ? new CrateType(file) : loaded;

                if (crateType.reload() && loaded == null) {
                    register(crateType);
                }
            } catch (Exception exception) {
                LOGGER.error("Could not load the crate {}!", file, exception);
            }
        }

        TYPES.values().removeIf(crateType -> {
            if (files.contains(crateType.getFile())) {
                return false;
            }

            crateType.remove();
            return true;
        });
    }

    public static CrateType valueOf(String name) {
        return TYPES.get(name.toLowerCase(Locale.ENGLISH));
    }

    public static void register(CrateType crateType) {
        if (TYPES.containsKey(crateType.getName())) {
            LOGGER.warn("A crate type named {} has already been registered! Skipping!", crateType.getName());
            return;
        }

        TYPES.put(crateType.getName().toLowerCase(Locale.ENGLISH), crateType);
    }

    public static Map<String, CrateType> getTypes() {
        return Collections.unmodifiableMap(TYPES);
    }
}
