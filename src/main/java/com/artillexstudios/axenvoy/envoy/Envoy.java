package com.artillexstudios.axenvoy.envoy;

import com.artillexstudios.axapi.scheduler.ScheduledTask;
import com.artillexstudios.axapi.scheduler.Scheduler;
import com.artillexstudios.axapi.utils.ItemBuilder;
import com.artillexstudios.axapi.utils.PaperUtils;
import com.artillexstudios.axapi.utils.logging.LogUtils;
import com.artillexstudios.axenvoy.AxEnvoyPlugin;
import com.artillexstudios.axenvoy.blockfinder.BlockFinder;
import com.artillexstudios.axenvoy.blockfinder.HeightmapBlockFinder;
import com.artillexstudios.axenvoy.blockfinder.IterativeBlockFinder;
import com.artillexstudios.axenvoy.config.impl.Config;
import com.artillexstudios.axenvoy.config.impl.EnvoyConfig;
import com.artillexstudios.axenvoy.event.EnvoyEndEvent;
import com.artillexstudios.axenvoy.event.EnvoyStartEvent;
import com.artillexstudios.axenvoy.listeners.FlareListener;
import com.artillexstudios.axenvoy.utils.Utils;
import org.apache.commons.math3.distribution.EnumeratedDistribution;
import org.apache.commons.math3.util.Pair;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Envoy {
    private static final Logger LOGGER = LoggerFactory.getLogger(Envoy.class);
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadScheduledExecutor();
    private static final SimpleDateFormat dateFormat = new SimpleDateFormat("HH:mm:ss");
    private final ArrayList<Material> blacklistMaterials = new ArrayList<>();
    private final ArrayList<SpawnedCrate> spawnedCrates = new ArrayList<>();
    private final HashMap<CrateType, Double> cratesMap = new HashMap<>();
    private final String name;
    private final File file;
    private Location center;
    private ArrayList<Calendar> warns = new ArrayList<>();
    private Calendar next = Calendar.getInstance();
    private boolean active;
    private EnvoyConfig config;
    private int minCrateAmount;
    private int maxCrateAmount;
    private long startTime;
    private EnumeratedDistribution<CrateType> randomCrates;
    private boolean startAttempt = false;
    private ScheduledTask cancelTask;
    private HeightMap heightMap;
    private BlockFinder blockFinder;

    public Envoy(@NotNull File file) {
        this.file = file;
        this.name = file.getName().replace(".yml", "").replace(".yaml", "");
        this.active = false;
        this.config = new EnvoyConfig("envoys/" + file.getName());
    }

    /**
     * @return false if the file could not be read: the envoy keeps the settings it had
     */
    public boolean reload() {
        if (!config.reload()) return false;
        this.findCenter();

        if (!config.SPAWN_AMOUNT.contains("-")) {
            this.minCrateAmount = this.maxCrateAmount = Integer.parseInt(config.SPAWN_AMOUNT);
        } else {
            String[] s = config.SPAWN_AMOUNT.split("-");
            this.minCrateAmount = Integer.parseInt(s[0]);
            this.maxCrateAmount = Integer.parseInt(s[1]);
        }

        cratesMap.clear();

        for (Map.Entry<Object, Object> crate : config.CRATES.entrySet()) {
            String key = (String) crate.getKey();
            CrateType crateType = Crates.valueOf(key);
            if (crateType == null) {
                LOGGER.warn("The envoy {} names the crate {}, which does not exist!", name, key);
                continue;
            }

            cratesMap.put(crateType, ((Number) crate.getValue()).doubleValue());
        }

        blacklistMaterials.clear();
        List<String> blacklist = config.RANDOM_SPAWN_BLACKLISTED_MATERIALS;
        ArrayList<Pattern> patterns = new ArrayList<>(blacklist.size());
        for (String pattern : blacklist) {
            patterns.add(Pattern.compile(pattern));
        }

        material:
        for (Material value : Material.values()) {
            for (Pattern pattern : patterns) {
                Matcher matcher = pattern.matcher(value.name().toLowerCase(Locale.ENGLISH));
                if (!matcher.find()) continue;

                this.blacklistMaterials.add(value);

                // Don't waste time looking through all patterns if we've already found one that matches
                continue material;
            }
        }

        List<Pair<CrateType, Double>> list = new ArrayList<>();
        cratesMap.forEach((key, value) -> list.add(new Pair<>(key, value)));

        randomCrates = new EnumeratedDistribution<>(list);

        if (!config.EVERY.isBlank() || !config.TIMES.isEmpty()) {
            updateNext();
        }

        try {
            this.heightMap = HeightMap.valueOf(config.HEIGHTMAP.toUpperCase(Locale.ENGLISH));
        } catch (IllegalArgumentException exception) {
            this.heightMap = HeightMap.MOTION_BLOCKING;
        }

        this.blockFinder = switch (config.TOP_BLOCK_FINDER.toUpperCase(Locale.ENGLISH)) {
            case "ITERATIVE" -> new IterativeBlockFinder();
            default -> new HeightmapBlockFinder();
        };

        return true;
    }

    /**
     * The worlds of an envoy may load after it: without one of them it has no center and does not start.
     */
    public void findCenter() {
        Location center = Utils.deserializeLocation(config.RANDOM_SPAWN_CENTER);
        if (center.getWorld() == null && config.PREDEFINED_SPAWNS) {
            center = config.PREDEFINED_LOCATIONS.stream().map(Utils::deserializeLocation).filter(location -> location.getWorld() != null).findFirst().orElse(center);
        }

        this.center = center.getWorld() == null ? null : center;
    }

    public EnvoyConfig getConfig() {
        return config;
    }

    public String getName() {
        return name;
    }

    public ArrayList<Material> getBlacklistMaterials() {
        return blacklistMaterials;
    }

    public ArrayList<SpawnedCrate> getSpawnedCrates() {
        return spawnedCrates;
    }

    public HashMap<CrateType, Double> getCratesMap() {
        return cratesMap;
    }

    public File getFile() {
        return file;
    }

    public ArrayList<Calendar> getWarns() {
        return warns;
    }

    public Location getCenter() {
        return center;
    }

    public void updateNext() {
        next = Calendar.getInstance();
        if (config.TIMES.isEmpty()) {
            setCalendar(next, null, config.EVERY);
        } else {
            Calendar cld = null;
            for (String time : config.TIMES) {

                Date parsed;
                try {
                    parsed = dateFormat.parse(time);
                } catch (ParseException e) {
                    throw new RuntimeException(e);
                }
                Calendar n = Calendar.getInstance();
                n.setTime(parsed);

                ZonedDateTime zoneDateTime = ZonedDateTime.now();
                zoneDateTime = zoneDateTime.withHour(n.get(Calendar.HOUR_OF_DAY));
                zoneDateTime = zoneDateTime.withMinute(n.get(Calendar.MINUTE));
                zoneDateTime = zoneDateTime.withSecond(n.get(Calendar.SECOND));

                if (zoneDateTime.isBefore(ZonedDateTime.now())) {
                    zoneDateTime = zoneDateTime.plusDays(1);
                }

                Calendar calendar = Calendar.getInstance();
                calendar.setTimeInMillis(zoneDateTime.toInstant().toEpochMilli());
                if (cld == null) {
                    cld = calendar;
                }

                if (calendar.before(cld)) {
                    cld = calendar;
                }
            }

            next = cld;
        }
        this.startAttempt = false;
        warns.clear();
        warns = updateWarns();
    }

    public void setCalendar(Calendar calendar, Calendar parent, String format) {
        if (parent != null) {
            calendar.setTimeInMillis(parent.getTimeInMillis());
            for (String s : format.split(" ")) {
                if (s.contains("d")) {
                    calendar.add(Calendar.DATE, -Integer.parseInt(s.replace("d", "")));
                }
                if (s.contains("h")) {
                    calendar.add(Calendar.HOUR, -Integer.parseInt(s.replace("h", "")));
                }
                if (s.contains("m")) {
                    calendar.add(Calendar.MINUTE, -Integer.parseInt(s.replace("m", "")));
                }
                if (s.contains("s")) {
                    calendar.add(Calendar.SECOND, -Integer.parseInt(s.replace("s", "")));
                }
            }
        } else {
            for (String s : format.split(" ")) {
                if (s.contains("d")) {
                    calendar.add(Calendar.DATE, Integer.parseInt(s.replace("d", "")));
                }
                if (s.contains("h")) {
                    calendar.add(Calendar.HOUR, Integer.parseInt(s.replace("h", "")));
                }
                if (s.contains("m")) {
                    calendar.add(Calendar.MINUTE, Integer.parseInt(s.replace("m", "")));
                }
                if (s.contains("s")) {
                    calendar.add(Calendar.SECOND, Integer.parseInt(s.replace("s", "")));
                }
            }
        }
    }

    public Calendar getNext() {
        return next;
    }

    private ArrayList<Calendar> updateWarns() {
        ArrayList<Calendar> calendars = new ArrayList<>();

        for (String warn : config.ALERT_TIMES) {
            Calendar calendar = Calendar.getInstance();
            setCalendar(calendar, getNext(), warn);
            if (calendar.before(Calendar.getInstance())) continue;
            calendars.add(calendar);
        }

        return calendars;
    }

    public boolean start(Player player) {
        if (center == null) {
            return false;
        }

        if (active) {
            return false;
        }

        active = true;
        startTime = System.currentTimeMillis();

        int crateAmount = ThreadLocalRandom.current().nextInt(minCrateAmount, maxCrateAmount + 1);

        if (config.PREDEFINED_SPAWNS) {
            List<Location> locations = new ArrayList<>(config.PREDEFINED_LOCATIONS.stream().map(Utils::deserializeLocation).toList());

            if (config.LIMIT_PREDEFINED) {
                for (int i = 0; i < crateAmount; i++) {
                    Location location = locations.get(ThreadLocalRandom.current().nextInt(locations.size()));

                    new SpawnedCrate(this, getRandomCrate(), location.clone());
                    locations.remove(location);

                    if (locations.isEmpty()) {
                        break;
                    }
                }
            } else {
                for (Location location : locations) {
                    new SpawnedCrate(this, getRandomCrate(), location.clone());
                }
            }
        }

        if (config.RANDOM_SPAWN) {
            if (PaperUtils.isFolia()) {
                EXECUTOR.execute(() -> {
                    int count = crateAmount - this.spawnedCrates.size();
                    if (count > 0) {
                        for (int i = 0; i < count; i++) {
                            Location location = null;
                            int tries = 0;
                            while (location == null && tries < 100) {
                                tries++;
                                try {
                                    location = Utils.getNextLocationFolia(this, center.clone()).get();
                                } catch (InterruptedException | ExecutionException e) {
                                    throw new RuntimeException(e);
                                }
                            }

                            if (location != null) {
                                new SpawnedCrate(this, getRandomCrate(), location.clone());
                            }
                        }
                    }

                    if (player == null) {
                        if (crateAmount > 1) {
                            for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
                                Utils.sendMessage(onlinePlayer, config.PREFIX, config.MULTIPLE_START.replace("%world%", getCenter() != null ? getCenter().getWorld().getName() : "world").replace("%x%", String.valueOf(getCenter() != null ? getCenter().getBlockX() : "x")).replace("%y%", String.valueOf(getCenter() != null ? getCenter().getBlockY() : "y")).replace("%z%", String.valueOf(getCenter() != null ? getCenter().getBlockZ() : "z")).replace("%amount%", String.valueOf(spawnedCrates.size())).replace("%location%", config.LOCATION_FORMAT.replace("%world%", getCenter() != null ? getCenter().getWorld().getName() : "world").replace("%x%", String.valueOf(getCenter() != null ? getCenter().getBlockX() : "x")).replace("%y%", String.valueOf(getCenter() != null ? getCenter().getBlockY() : "y")).replace("%z%", String.valueOf(getCenter() != null ? getCenter().getBlockZ() : "z"))));
                            }
                        } else {
                            for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
                                Utils.sendMessage(onlinePlayer, config.PREFIX, config.SINGLE_START.replace("%world%", spawnedCrates.get(0).getFinishLocation().getWorld().getName()).replace("%x%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockX())).replace("%y%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockY())).replace("%z%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockZ())).replace("%amount%", String.valueOf(spawnedCrates.size())).replace("%location%", config.LOCATION_FORMAT.replace("%world%", spawnedCrates.get(0).getFinishLocation().getWorld().getName()).replace("%x%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockX())).replace("%y%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockY())).replace("%z%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockZ()))));
                            }
                        }
                    } else {
                        if (crateAmount > 1) {
                            for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
                                Utils.sendMessage(onlinePlayer, config.PREFIX, config.MULTIPLE_START_FLARE.replace("%player_name%", player.getName()).replace("%player%", player.getName()).replace("%world%", getCenter() != null ? getCenter().getWorld().getName() : "world").replace("%x%", String.valueOf(getCenter() != null ? getCenter().getBlockX() : "x")).replace("%y%", String.valueOf(getCenter() != null ? getCenter().getBlockY() : "y")).replace("%z%", String.valueOf(getCenter() != null ? getCenter().getBlockZ() : "z")).replace("%amount%", String.valueOf(spawnedCrates.size())).replace("%location%", config.LOCATION_FORMAT.replace("%world%", getCenter() != null ? getCenter().getWorld().getName() : "world").replace("%x%", String.valueOf(getCenter() != null ? getCenter().getBlockX() : "x")).replace("%y%", String.valueOf(getCenter() != null ? getCenter().getBlockY() : "y")).replace("%z%", String.valueOf(getCenter() != null ? getCenter().getBlockZ() : "z"))));
                            }
                        } else {
                            for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
                                Utils.sendMessage(onlinePlayer, config.PREFIX, config.SINGLE_START_FLARE.replace("%player_name%", player.getName()).replace("%player%", player.getName()).replace("%world%", spawnedCrates.get(0).getFinishLocation().getWorld().getName()).replace("%x%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockX())).replace("%y%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockY())).replace("%z%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockZ())).replace("%amount%", String.valueOf(spawnedCrates.size())).replace("%location%", config.LOCATION_FORMAT.replace("%world%", spawnedCrates.get(0).getFinishLocation().getWorld().getName()).replace("%x%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockX())).replace("%y%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockY())).replace("%z%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockZ()))));
                            }
                        }
                    }

                    if (config.SEND_SPAWN_MESSAGES) {
                        for (SpawnedCrate spawnedCrate : spawnedCrates) {
                            for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
                                if (!onlinePlayer.getPersistentDataContainer().has(AxEnvoyPlugin.MESSAGE_KEY, PersistentDataType.BYTE)) {
                                    Utils.sendMessage(onlinePlayer, config.PREFIX, config.CRATE_SPAWN.replace("%location%", config.LOCATION_FORMAT.replace("%world%", spawnedCrate.getFinishLocation().getWorld().getName()).replace("%x%", String.valueOf(spawnedCrate.getFinishLocation().getBlockX())).replace("%y%", String.valueOf(spawnedCrate.getFinishLocation().getBlockY())).replace("%z%", String.valueOf(spawnedCrate.getFinishLocation().getBlockZ()))));
                                }
                            }
                        }
                    }

                    if (config.TIMEOUT_TIME > 0) {
                        cancelTask = Scheduler.get().runLater(() -> {
                            if (!active) return;

                            stop();
                        }, config.TIMEOUT_TIME * 20L);
                    }
                });
            } else {
                int count = crateAmount - this.spawnedCrates.size();
                if (count > 0) {
                    for (int i = 0; i < count; i++) {
                        Location location = null;
                        int tries = 0;
                        while (location == null && tries < 100) {
                            tries++;
                            location = Utils.getNextLocation(this, center.clone());
                        }

                        if (location != null) {
                            new SpawnedCrate(this, getRandomCrate(), location.clone());
                        } else {
                            if (Config.DEBUG) {
                                LogUtils.debug("Reached max tries while trying to spawn crate!");
                            }
                        }
                    }
                }

                if (spawnedCrates.isEmpty()) {
                    LOGGER.warn("The envoy {} found no place for a crate!", name);
                    active = false;
                    return false;
                }

                if (player == null) {
                    if (crateAmount > 1) {
                        for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
                            Utils.sendMessage(onlinePlayer, config.PREFIX, config.MULTIPLE_START.replace("%world%", getCenter() != null ? getCenter().getWorld().getName() : "world").replace("%x%", String.valueOf(getCenter() != null ? getCenter().getBlockX() : "x")).replace("%y%", String.valueOf(getCenter() != null ? getCenter().getBlockY() : "y")).replace("%z%", String.valueOf(getCenter() != null ? getCenter().getBlockZ() : "z")).replace("%amount%", String.valueOf(spawnedCrates.size())).replace("%location%", config.LOCATION_FORMAT.replace("%world%", getCenter() != null ? getCenter().getWorld().getName() : "world").replace("%x%", String.valueOf(getCenter() != null ? getCenter().getBlockX() : "x")).replace("%y%", String.valueOf(getCenter() != null ? getCenter().getBlockY() : "y")).replace("%z%", String.valueOf(getCenter() != null ? getCenter().getBlockZ() : "z"))));
                        }
                    } else {
                        for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
                            Utils.sendMessage(onlinePlayer, config.PREFIX, config.SINGLE_START.replace("%world%", spawnedCrates.get(0).getFinishLocation().getWorld().getName()).replace("%x%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockX())).replace("%y%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockY())).replace("%z%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockZ())).replace("%amount%", String.valueOf(spawnedCrates.size())).replace("%location%", config.LOCATION_FORMAT.replace("%world%", spawnedCrates.get(0).getFinishLocation().getWorld().getName()).replace("%x%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockX())).replace("%y%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockY())).replace("%z%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockZ()))));
                        }
                    }
                } else {
                    if (crateAmount > 1) {
                        for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
                            Utils.sendMessage(onlinePlayer, config.PREFIX, config.MULTIPLE_START_FLARE.replace("%player_name%", player.getName()).replace("%player%", player.getName()).replace("%world%", getCenter() != null ? getCenter().getWorld().getName() : "world").replace("%x%", String.valueOf(getCenter() != null ? getCenter().getBlockX() : "x")).replace("%y%", String.valueOf(getCenter() != null ? getCenter().getBlockY() : "y")).replace("%z%", String.valueOf(getCenter() != null ? getCenter().getBlockZ() : "z")).replace("%amount%", String.valueOf(spawnedCrates.size())).replace("%location%", config.LOCATION_FORMAT.replace("%world%", getCenter() != null ? getCenter().getWorld().getName() : "world").replace("%x%", String.valueOf(getCenter() != null ? getCenter().getBlockX() : "x")).replace("%y%", String.valueOf(getCenter() != null ? getCenter().getBlockY() : "y")).replace("%z%", String.valueOf(getCenter() != null ? getCenter().getBlockZ() : "z"))));
                        }
                    } else {
                        for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
                            Utils.sendMessage(onlinePlayer, config.PREFIX, config.SINGLE_START_FLARE.replace("%player_name%", player.getName()).replace("%player%", player.getName()).replace("%world%", spawnedCrates.get(0).getFinishLocation().getWorld().getName()).replace("%x%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockX())).replace("%y%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockY())).replace("%z%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockZ())).replace("%amount%", String.valueOf(spawnedCrates.size())).replace("%location%", config.LOCATION_FORMAT.replace("%world%", spawnedCrates.get(0).getFinishLocation().getWorld().getName()).replace("%x%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockX())).replace("%y%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockY())).replace("%z%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockZ()))));
                        }
                    }
                }

                if (config.SEND_SPAWN_MESSAGES) {
                    for (SpawnedCrate spawnedCrate : spawnedCrates) {
                        for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
                            if (!onlinePlayer.getPersistentDataContainer().has(AxEnvoyPlugin.MESSAGE_KEY, PersistentDataType.BYTE)) {
                                Utils.sendMessage(onlinePlayer, config.PREFIX, config.CRATE_SPAWN.replace("%location%", config.LOCATION_FORMAT.replace("%world%", spawnedCrate.getFinishLocation().getWorld().getName()).replace("%x%", String.valueOf(spawnedCrate.getFinishLocation().getBlockX())).replace("%y%", String.valueOf(spawnedCrate.getFinishLocation().getBlockY())).replace("%z%", String.valueOf(spawnedCrate.getFinishLocation().getBlockZ()))));
                            }
                        }
                    }
                }

                if (config.TIMEOUT_TIME > 0) {
                    cancelTask = Scheduler.get().runLater(() -> {
                        if (!active) return;

                        stop();
                    }, config.TIMEOUT_TIME * 20L);
                }
            }
        } else {
            if (crateAmount > 1) {
                for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
                    Utils.sendMessage(onlinePlayer, config.PREFIX, config.MULTIPLE_START.replace("%world%", getCenter() != null ? getCenter().getWorld().getName() : "world").replace("%x%", String.valueOf(getCenter() != null ? getCenter().getBlockX() : "x")).replace("%y%", String.valueOf(getCenter() != null ? getCenter().getBlockY() : "y")).replace("%z%", String.valueOf(getCenter() != null ? getCenter().getBlockZ() : "z")).replace("%amount%", String.valueOf(spawnedCrates.size())).replace("%location%", config.LOCATION_FORMAT.replace("%world%", getCenter() != null ? getCenter().getWorld().getName() : "world").replace("%x%", String.valueOf(getCenter() != null ? getCenter().getBlockX() : "x")).replace("%y%", String.valueOf(getCenter() != null ? getCenter().getBlockY() : "y")).replace("%z%", String.valueOf(getCenter() != null ? getCenter().getBlockZ() : "z"))));
                }
            } else {
                for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
                    Utils.sendMessage(onlinePlayer, config.PREFIX, config.SINGLE_START.replace("%world%", spawnedCrates.get(0).getFinishLocation().getWorld().getName()).replace("%x%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockX())).replace("%y%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockY())).replace("%z%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockZ())).replace("%amount%", String.valueOf(spawnedCrates.size())).replace("%location%", config.LOCATION_FORMAT.replace("%world%", spawnedCrates.get(0).getFinishLocation().getWorld().getName()).replace("%x%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockX())).replace("%y%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockY())).replace("%z%", String.valueOf(spawnedCrates.get(0).getFinishLocation().getBlockZ()))));
                }
            }

            if (config.TIMEOUT_TIME > 0) {
                cancelTask = Scheduler.get().runLater(() -> {
                    if (!active) return;

                    stop();
                }, config.TIMEOUT_TIME * 20L);
            }
        }

        Bukkit.getPluginManager().callEvent(new EnvoyStartEvent(this));

        return true;
    }

    public CrateType getRandomCrate() {
        return randomCrates.sample();
    }

    public void stop() {
        if (Config.DEBUG) {
            LogUtils.debug("Stop called from: ", new Throwable());
        }

        if (!active) return;
        if (this.cancelTask != null && !this.cancelTask.isCancelled()) {
            this.cancelTask.cancel();
            this.cancelTask = null;
        }

        Iterator<SpawnedCrate> crateIterator = this.spawnedCrates.iterator();

        while (crateIterator.hasNext()) {
            SpawnedCrate next = crateIterator.next();
            crateIterator.remove();
            next.claim(null, this, false);
        }

        Bukkit.getPluginManager().callEvent(new EnvoyEndEvent(this));
        this.active = false;
        this.updateNext();
    }

    public ItemStack getFlare(int amount) {
        ItemStack item = ItemBuilder.create(config.FLARE_ITEM).amount(amount).get();
        ItemMeta meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(FlareListener.KEY, PersistentDataType.STRING, this.name.toLowerCase(Locale.ENGLISH));
        item.setItemMeta(meta);
        return item;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }

    public boolean startAttempt() {
        return this.startAttempt;
    }

    public void setStartAttempt(boolean startAttempt) {
        this.startAttempt = startAttempt;
    }

    public HeightMap heightMap() {
        return heightMap;
    }

    public long getStartTime() {
        return startTime;
    }

    public BlockFinder blockFinder() {
        return blockFinder;
    }

    public ScheduledTask cancelTask() {
        return cancelTask;
    }

    public void setCancelTask(ScheduledTask cancelTask) {
        this.cancelTask = cancelTask;
    }
}
