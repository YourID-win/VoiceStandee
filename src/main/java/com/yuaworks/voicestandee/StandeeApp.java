package com.yuaworks.voicestandee;

import club.minnced.discord.jdave.interop.JDaveSessionFactory;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.audio.AudioModuleConfig;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.MemberCachePolicy;
import net.dv8tion.jda.api.utils.cache.CacheFlag;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * VoiceStandee: the bot that sits in a voice channel, and the web page OBS shows. See README.md.
 *
 * <p>Needs the environment variable VOICE_STANDEE_TOKEN; the others are optional (see {@link Config}).
 */
public final class StandeeApp {

    private StandeeApp() {
    }

    private static void sweep(GameVoice game) {
        while (true) {
            try {
                Thread.sleep(1000);
                game.sweep();
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                // a failed round must not end it
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Config config;
        try {
            config = Config.fromEnv();
        } catch (IllegalStateException e) {
            System.err.println(e.getMessage());
            System.exit(1);
            return;
        }

        StandeeStore store = new StandeeStore(config.dataDir());
        AtomicReference<Runnable> publish = new AtomicReference<>(() -> { });
        DiscordFaces faces = new DiscordFaces();
        GameVoice game = new GameVoice(store, new GameLinks(config.dataDir()), faces, () -> publish.get().run(), System::nanoTime);
        VoiceCoordinator voice = new VoiceCoordinator(store, config.excludedChannels(), game::snapshot);
        OverlayServer server = new OverlayServer(config.bind(), config.port(), store, voice::snapshot);
        publish.set(server::publish);
        Moderation moderation = new Moderation(config, store, server::publish);
        StandeeCommands commands = new StandeeCommands(config, store, server::publish, moderation, voice::streamerChanged,
                config.hasGame() ? game : null);

        JDA jda = JDABuilder.createLight(config.discordToken(), GatewayIntent.GUILD_VOICE_STATES)
                .enableCache(CacheFlag.VOICE_STATE)
                .setMemberCachePolicy(MemberCachePolicy.VOICE)
                .setAudioModuleConfig(new AudioModuleConfig().withDaveSessionFactory(new JDaveSessionFactory()))
                .addEventListeners(voice, commands, moderation)
                .build()
                .awaitReady();
        // more bots, for several voice channels at the same time: they only listen (no commands, no settings)
        List<JDA> bots = new ArrayList<>();
        bots.add(jda);
        for (String token : config.extraTokens()) {
            bots.add(JDABuilder.createLight(token, GatewayIntent.GUILD_VOICE_STATES)
                    .enableCache(CacheFlag.VOICE_STATE)
                    .setMemberCachePolicy(MemberCachePolicy.VOICE)
                    .setAudioModuleConfig(new AudioModuleConfig().withDaveSessionFactory(new JDaveSessionFactory()))
                    .addEventListeners(voice)
                    .build()
                    .awaitReady());
        }
        voice.attach(bots, server::publish);
        faces.attach(jda, server::publish);
        voice.reconcileAll();
        server.start();
        GameServer gameServer = config.hasGame() ? new GameServer(config.gamePort(), game) : null;
        if (gameServer != null) {
            gameServer.start();
            Thread.ofVirtual().name("voice-standee-game").start(() -> sweep(game));
            System.out.println("Listening to the game on port " + gameServer.port() + " of this machine.");
        }

        if (!config.devGuildId().isBlank() && jda.getGuildById(config.devGuildId()) != null) {
            jda.getGuildById(config.devGuildId()).updateCommands().addCommands(StandeeCommands.definitions()).queue();
        } else {
            jda.updateCommands().addCommands(StandeeCommands.definitions()).queue();
            // Commands that were once registered for a single server (the test setup) stay there and would show up twice next to the
            // global ones: clear them. Only this bot's own commands are touched.
            for (Guild guild : jda.getGuilds()) {
                guild.retrieveCommands().queue(old -> {
                    if (!old.isEmpty()) {
                        guild.updateCommands().queue(done -> System.out.println(
                                "Removed " + old.size() + " leftover server commands of '" + guild.getName() + "' (they duplicated the global ones)."));
                    }
                });
            }
        }

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            voice.leaveAll();
            server.stop();
            if (gameServer != null) {
                gameServer.stop();
            }
            for (JDA bot : bots) {
                bot.shutdown();
            }
            try {
                for (JDA bot : bots) {
                    bot.awaitShutdown(5, TimeUnit.SECONDS);
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }, "voice-standee-shutdown"));

        System.out.println("Ready as " + jda.getSelfUser().getName() + (bots.size() > 1 ? " (+" + (bots.size() - 1) + " more bots)" : "") + ". Overlay server on " + config.bind() + ":" + server.port()
                + ", addresses are built on " + config.baseUrl());
    }
}
