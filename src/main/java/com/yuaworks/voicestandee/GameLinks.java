package com.yuaworks.voicestandee;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Which player of the game is which person on Discord, one to one. Kept in a file of its own, which a version of the bot without the game
 * leaves alone. Reads are lock free; changes are synchronized, and nothing changes if the file cannot be written.
 */
final class GameLinks {

    /** @param guild the server the link was made in: the pictures registered for it are the ones shown */
    record Link(long user, long guild) {
    }

    private final Path file;
    private volatile Map<UUID, Link> links = Map.of();

    GameLinks(Path dir) throws IOException {
        this.file = dir.resolve("game-links.json");
        Files.createDirectories(dir);
        if (Files.exists(file)) {
            DataArray array = DataObject.fromJson(Files.readString(file)).getArray("links");
            Map<UUID, Link> read = new HashMap<>();
            for (int i = 0; i < array.length(); i++) {
                DataObject o = array.getObject(i);
                read.put(UUID.fromString(o.getString("player")), new Link(Long.parseLong(o.getString("user")), Long.parseLong(o.getString("guild"))));
            }
            links = Map.copyOf(read);
        }
    }

    Optional<Link> of(UUID player) {
        return Optional.ofNullable(links.get(player));
    }

    Optional<UUID> playerOf(long user) {
        return links.entrySet().stream().filter(e -> e.getValue().user() == user).map(Map.Entry::getKey).findFirst();
    }

    Set<UUID> players() {
        return links.keySet();
    }

    /** Links the two; what either was linked with before is gone. */
    synchronized void link(UUID player, long user, long guild) throws IOException {
        Map<UUID, Link> next = new HashMap<>(links);
        next.values().removeIf(l -> l.user() == user);
        next.put(player, new Link(user, guild));
        save(next);
    }

    /** @return whether there was a link */
    synchronized boolean unlink(UUID player) throws IOException {
        if (!links.containsKey(player)) {
            return false;
        }
        Map<UUID, Link> next = new HashMap<>(links);
        next.remove(player);
        save(next);
        return true;
    }

    private void save(Map<UUID, Link> next) throws IOException {
        DataArray array = DataArray.empty();
        next.forEach((player, link) -> array.add(DataObject.empty().put("player", player.toString())
                .put("user", Long.toString(link.user())).put("guild", Long.toString(link.guild()))));
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, DataObject.empty().put("links", array).toString());
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        links = Map.copyOf(next);
    }
}
