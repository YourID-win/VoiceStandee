package com.yuaworks.voicestandee;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.requests.ErrorResponse;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * The names and avatars of people who are in the game. The bot only knows those in a voice channel by itself, so the others are asked for
 * and remembered for a while. Never waits: until the answer is there, the person is not known.
 */
final class DiscordFaces implements GameVoice.Faces {

    private static final long KEEP_NANOS = TimeUnit.MINUTES.toNanos(10);
    private static final long RETRY_NANOS = TimeUnit.MINUTES.toNanos(1);

    private record Key(long guild, long user) {
    }

    /** @param until when to ask again (what is known is shown until the answer comes) */
    private record Known(GameVoice.Face face, long until) {
    }

    private final Map<Key, Known> known = new ConcurrentHashMap<>();
    private volatile JDA jda;
    private volatile Runnable onChange = () -> { };

    void attach(JDA jda, Runnable onChange) {
        this.onChange = onChange;
        this.jda = jda;
    }

    @Override
    public Optional<GameVoice.Face> find(long guildId, long user) {
        JDA bot = jda;
        Guild guild = bot == null ? null : bot.getGuildById(guildId);
        if (guild == null) {
            return Optional.empty();
        }
        Key key = new Key(guildId, user);
        long now = System.nanoTime();
        Known before = known.get(key);
        if (before == null || now - before.until() >= 0) {
            GameVoice.Face old = before == null ? null : before.face();
            Known asking = new Known(old, now + RETRY_NANOS);
            // only one of several overlays asks
            if (before == null ? known.putIfAbsent(key, asking) == null : known.replace(key, before, asking)) {
                guild.retrieveMemberById(user).queue(
                        member -> put(key, old, new GameVoice.Face(member.getEffectiveName(), member.getEffectiveAvatar().getUrl(256)), KEEP_NANOS),
                        error -> {
                            boolean left = error instanceof ErrorResponseException e
                                    && (e.getErrorResponse() == ErrorResponse.UNKNOWN_MEMBER || e.getErrorResponse() == ErrorResponse.UNKNOWN_USER);
                            put(key, old, left ? null : old, RETRY_NANOS);
                        });
            }
            return Optional.ofNullable(old);
        }
        return Optional.ofNullable(before.face());
    }

    private void put(Key key, GameVoice.Face old, GameVoice.Face face, long keep) {
        known.put(key, new Known(face, System.nanoTime() + keep));
        if (face == null ? old != null : !face.equals(old)) {
            // the answer can come at once, while the overlay that asked is still being put together: that one has to be finished first
            Thread.startVirtualThread(onChange);
        }
    }
}
