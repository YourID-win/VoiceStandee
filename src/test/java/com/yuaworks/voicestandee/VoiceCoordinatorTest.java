package com.yuaworks.voicestandee;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.GuildVoiceState;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.SelfMember;
import net.dv8tion.jda.api.entities.SelfUser;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.entities.channel.unions.AudioChannelUnion;
import net.dv8tion.jda.api.managers.AudioManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** One server with one streamer in one voice channel; only the calls the coordinator makes are answered. */
class VoiceCoordinatorTest {

    private static final long GUILD = 1;
    private static final long CHANNEL = 2;
    private static final long STREAMER = 3;

    @TempDir
    Path dir;

    private StandeeStore store;
    /** The ids of the channels the bot asked to join. */
    private final List<Long> joined = new ArrayList<>();
    private Snapshot game = Snapshot.EMPTY;

    @BeforeEach
    void streamer() throws Exception {
        store = new StandeeStore(dir);
        store.ensureToken(STREAMER);
    }

    private VoiceCoordinator coordinator(Set<Long> excluded) {
        VoiceCoordinator voice = new VoiceCoordinator(store, excluded, streamer -> game);
        voice.attach(List.of(bot()), () -> { });
        return voice;
    }

    @Test
    void theBotJoinsTheStreamersChannelAndTheOverlayShowsThem() {
        VoiceCoordinator voice = coordinator(Set.of(99L));
        voice.reconcile(GUILD, false);
        assertEquals(List.of(CHANNEL), joined);
        assertEquals(List.of("3"), voice.snapshot(STREAMER).people().stream().map(Snapshot.Person::id).toList());
    }

    @Test
    void noBotJoinsAnExcludedChannelAndTheOverlayShowsNobody() {
        VoiceCoordinator voice = coordinator(Set.of(CHANNEL));
        voice.reconcile(GUILD, false);
        assertEquals(List.of(), joined);
        assertEquals(Snapshot.EMPTY, voice.snapshot(STREAMER));
    }

    @Test
    void aVoiceChannelComesBeforeTheGameAndAnExcludedOneDoesNotCount() {
        game = new Snapshot(true, List.of(new Snapshot.Person("3", "in the game", null, null, true)));
        assertEquals("streamer", coordinator(Set.of()).snapshot(STREAMER).people().get(0).name());
        assertEquals(game, coordinator(Set.of(CHANNEL)).snapshot(STREAMER));
    }

    private JDA bot() {
        User user = fake(User.class, Map.of("isBot", a -> false));
        Object[] channel = new Object[1];
        GuildVoiceState inChannel = fake(GuildVoiceState.class, Map.of("getChannel", a -> channel[0]));
        Member streamer = fake(Member.class, Map.of(
                "getIdLong", a -> STREAMER,
                "getId", a -> Long.toString(STREAMER),
                "getUser", a -> user,
                "getEffectiveName", a -> "streamer",
                "getEffectiveAvatar", a -> new net.dv8tion.jda.api.utils.ImageProxy("https://cdn.discordapp.com/embed/avatars/0.png"),
                "getVoiceState", a -> inChannel));
        channel[0] = fake(AudioChannelUnion.class, VoiceChannel.class, Map.of(
                "getIdLong", a -> CHANNEL,
                "getName", a -> "room",
                "getMembers", a -> List.of(streamer)));
        // the bot itself is in no channel
        SelfMember self = fake(SelfMember.class, Map.of(
                "getVoiceState", a -> fake(GuildVoiceState.class, Map.of("getChannel", b -> null)),
                "hasPermission", a -> true));
        AudioManager audio = fake(AudioManager.class, Map.of(
                "setSelfDeafened", a -> null,
                "setReceivingHandler", a -> null,
                "setConnectionListener", a -> null,
                "openAudioConnection", a -> {
                    joined.add(((VoiceChannel) a[0]).getIdLong());
                    return null;
                }));
        Guild guild = fake(Guild.class, Map.of(
                "getIdLong", a -> GUILD,
                "getName", a -> "server",
                "getMemberById", a -> streamer,
                "getSelfMember", a -> self,
                "getVoiceChannels", a -> List.of(channel[0]),
                "getChannelById", a -> channel[0],
                "getAudioManager", a -> audio));
        SelfUser selfUser = fake(SelfUser.class, Map.of("getIdLong", a -> 4L, "getName", a -> "bot", "getId", a -> "4"));
        return fake(JDA.class, Map.of(
                "getGuilds", a -> List.of(guild),
                "getGuildById", a -> guild,
                "getSelfUser", a -> selfUser));
    }

    private static <T> T fake(Class<T> type, Map<String, Function<Object[], Object>> answers) {
        return fake(type, null, answers);
    }

    private static <T> T fake(Class<T> type, Class<?> also, Map<String, Function<Object[], Object>> answers) {
        Class<?>[] types = also == null ? new Class<?>[] {type} : new Class<?>[] {type, also};
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), types, (proxy, method, args) -> {
            Function<Object[], Object> answer = answers.get(method.getName());
            if (answer == null) {
                throw new UnsupportedOperationException(type.getSimpleName() + "." + method.getName());
            }
            return answer.apply(args);
        }));
    }
}
