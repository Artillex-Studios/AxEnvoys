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

public class Envoys {
    private static final Logger LOGGER = LoggerFactory.getLogger(Envoys.class);
    private static final Map<String, Envoy> TYPES = new ConcurrentHashMap<>();
    private static final File CRATE_TYPES_FOLDER = FileUtils.PLUGIN_DIRECTORY.resolve("envoys/").toFile();

    // On the caller's thread, one after the other: every envoy reads and writes its file and stops when its file is gone.
    public static synchronized void reload() {
        if (CRATE_TYPES_FOLDER.mkdirs()) {
            FileUtils.copyFromResource("envoys");
        }

        Collection<File> files = org.apache.commons.io.FileUtils.listFiles(CRATE_TYPES_FOLDER, new String[]{"yaml", "yml"}, true);

        for (File file : files) {
            try {
                Envoy loaded = valueOf(file.getName().replace(".yml", "").replace(".yaml", ""));
                Envoy envoy = loaded == null ? new Envoy(file) : loaded;

                if (envoy.reload() && loaded == null) {
                    register(envoy);
                }
            } catch (Exception exception) {
                LOGGER.error("Could not load the envoy {}!", file, exception);
            }
        }

        TYPES.values().removeIf(envoy -> {
            if (files.contains(envoy.getFile())) {
                return false;
            }

            envoy.stop();
            return true;
        });
    }

    public static Envoy valueOf(String name) {
        return TYPES.get(name.toLowerCase(Locale.ENGLISH));
    }

    public static void register(Envoy envoy) {
        if (TYPES.containsKey(envoy.getName())) {
            LOGGER.warn("An envoy type named {} has already been registered! Skipping!", envoy.getName());
            return;
        }

        TYPES.put(envoy.getName().toLowerCase(Locale.ENGLISH), envoy);
    }

    public static Map<String, Envoy> getTypes() {
        return Collections.unmodifiableMap(TYPES);
    }
}
