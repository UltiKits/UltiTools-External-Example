package com.example.ultitoolsext.commands;

import com.example.ultitoolsext.UltiToolsExtExample;
import com.example.ultitoolsext.data.VisitorRecord;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.ultikits.ultitools.api.UltiToolsAPI;
import com.ultikits.ultitools.entities.WhereCondition;
import com.ultikits.ultitools.testkit.UltiToolsTest;
import net.kyori.adventure.text.Component;
import org.bukkit.event.player.PlayerJoinEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;

import static com.example.ultitoolsext.commands.ExternalPluginTest.nextReply;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@UltiToolsTest(externalPlugins = UltiToolsExtExample.class)
class GreetCommandTest {
    static final String HELLO_SUFFIX =
            "! This message is from an external plugin using UltiTools-API.";

    private ServerMock server;
    private UltiToolsExtExample plugin;
    private PlayerMock player;

    @BeforeEach
    void setUp(ServerMock server) {
        this.server = server;
        plugin = ExternalPluginTest.plugin(server);
        // Adding a player to the server would also record a visit.
        player = new PlayerMock(server, "Steve");
        player.addAttachment(plugin, "ultiext.greet", true);
    }

    @AfterEach
    void clearVisitors() {
        // The testkit shares the connected plugin across this class.
        var data = plugin.getVisitorData();
        data.getAll().forEach(record -> data.delById(record.getId()));
    }

    @Test
    void permittedPlayerReceivesGreetingAndInfo() {
        assertThat(UltiToolsAPI.isConnected(plugin)).as("external plugin connected").isTrue();
        run("hello");
        run("info");
        assertThat(nextReply(player)).isEqualTo("Hello Steve" + HELLO_SUFFIX);
        assertThat(nextReply(player)).isEqualTo("UltiTools External Example v1.0.0 - verifying @Service injection works!");
        assertThat(player.nextComponentMessage()).isNull();
    }

    @Test
    void sameCommandRendersForEachPlayersLocale() {
        var chinese = new PlayerMock(server, "Alex");
        chinese.addAttachment(plugin, "ultiext.greet", true);
        chinese.setLocale(Locale.SIMPLIFIED_CHINESE);
        player.setLocale(Locale.US);

        run("hello");
        assertThat(server.dispatchCommand(chinese, "ultiext hello")).isTrue();

        assertThat(nextReply(player)).isEqualTo("Hello Steve" + HELLO_SUFFIX);
        assertThat(nextReply(chinese)).isEqualTo("你好，Alex！这条消息来自使用 UltiTools-API 的外部插件。");
        assertThat(player.nextComponentMessage()).isNull();
        assertThat(chinese.nextComponentMessage()).isNull();
    }

    @Test
    void missingNameReportsUsageWithoutWriting() {
        run("visit");
        assertThat(nextReply(player)).isEqualTo("Correct Usage: /ultiext visit <name>");
        assertThat(player.nextComponentMessage()).isNull();
        assertThat(plugin.getVisitorData().getAll()).isEmpty();
    }

    @Test
    void visitBindsNameAndInsertsFirstVisit() {
        long before = System.currentTimeMillis();
        run("visit Alex");
        var inserted = onlyVisitor("Alex", 1);
        assertThat(inserted.getLastVisit()).isBetween(before, System.currentTimeMillis());
        assertThat(nextReply(player)).isEqualTo("[DATA] Created record for Alex — first visit!");
    }

    @Test
    void visitUpdatesMatchingRecordInsteadOfInsertingAgain() {
        var existing = new VisitorRecord("Alex");
        existing.setLastVisit(1L);
        plugin.getVisitorData().insert(existing);
        run("visit Alex");
        assertThat(onlyVisitor("Alex", 2).getLastVisit()).isGreaterThan(1L);
        assertThat(nextReply(player)).isEqualTo("[DATA] Updated Alex — visit #2");
    }

    @Test
    void visitsOnlyAffectTheNamedVisitor() {
        plugin.getVisitorData().insert(new VisitorRecord("Sam"));
        for (int count = 1; count <= 2; count++) {
            run("visit Alex");
            assertVisitsAlongsideSam("Alex", count);
        }
    }

    @Test
    void listsEmptyAndNonEmptyStore() {
        run("visitors");
        assertThat(nextReply(player)).isEqualTo("[DATA] No visitor records.");
        assertThat(player.nextComponentMessage()).isNull();

        var sam = new VisitorRecord("Sam");
        sam.incrementVisit();
        var taylor = new VisitorRecord("Taylor");
        taylor.setVisitCount(1000);
        var data = plugin.getVisitorData();
        data.insert(new VisitorRecord("Alex"));
        data.insert(sam);
        data.insert(taylor);
        run("visitors");
        assertThat(nextReply(player)).isEqualTo("[DATA] === Visitor Records (3) ===");
        assertThat(List.of(nextReply(player), nextReply(player), nextReply(player)))
                .containsExactlyInAnyOrder("  Alex — 1 visits", "  Sam — 2 visits", "  Taylor — 1000 visits");
        assertThat(player.nextComponentMessage()).isNull();
    }

    @Test
    void deletesByNameAndConfirms() {
        var data = plugin.getVisitorData();
        data.insert(new VisitorRecord("Alex"));
        data.insert(new VisitorRecord("Sam"));
        run("delvisitor Alex");
        onlyVisitor("Sam", 1);
        assertThat(nextReply(player)).isEqualTo("[DATA] Deleted visitor record for Alex");
    }

    @Test
    void helpListsEverySubcommand() {
        run("help");
        for (String line : List.of(
                "=== UltiTools External Example ===",
                "/ultiext hello           - Greet (tests @Service injection)",
                "/ultiext info            - Plugin info",
                "/ultiext visit <name>    - Record a visit (tests DataOperator insert/update)",
                "/ultiext visitors        - List all visitors (tests DataOperator getAll)",
                "/ultiext delvisitor <name> - Delete a visitor (tests DataOperator del)",
                "/ultiext reload          - Reload message overrides",
                "==============================")) {
            assertThat(nextReply(player)).isEqualTo(line);
        }
        assertThat(player.nextComponentMessage()).isNull();
    }

    @Test
    void autoRegisteredJoinListenerGreetsInsertsUpdatesAndUnregisters() {
        plugin.getVisitorData().insert(new VisitorRecord("Sam"));
        for (int count = 1; count <= 2; count++) {
            join();
            assertThat(nextReply(player)).isEqualTo("Hello Steve" + HELLO_SUFFIX);
            assertVisitsAlongsideSam("Steve", count);
        }

        UltiToolsAPI.disconnect(plugin);
        try {
            join();
            assertThat(player.nextComponentMessage()).isNull();
            assertVisitsAlongsideSam("Steve", 2);
        } finally {
            UltiToolsAPI.connect(plugin);
        }
    }

    private void assertVisitsAlongsideSam(String name, int count) {
        assertThat(plugin.getVisitorData().getAll())
                .extracting(VisitorRecord::getPlayerName, VisitorRecord::getVisitCount)
                .containsExactlyInAnyOrder(tuple("Sam", 1), tuple(name, count));
    }

    private VisitorRecord onlyVisitor(String name, int count) {
        var records = plugin.getVisitorData().getAll();
        assertThat(records).hasSize(1);
        var record = records.getFirst();
        assertThat(record.getPlayerName()).isEqualTo(name);
        assertThat(record.getVisitCount()).isEqualTo(count);
        return record;
    }

    private void run(String input) {
        assertThat(server.dispatchCommand(player, "ultiext " + input)).isTrue();
    }

    private void join() {
        server.getPluginManager().callEvent(new PlayerJoinEvent(player, (Component) null));
    }
}

class GreetCommandFailureTest {
    @TempDir Path directory;
    private ExternalCommands harness;
    private PlayerMock player;

    @BeforeEach
    void setUp() throws Exception {
        harness = new ExternalCommands(directory);
        harness.deliverCommands();
        player = harness.server.addPlayer("Steve");
        player.setOp(true);
    }

    @AfterEach
    void tearDown() {
        if (harness != null) harness.close();
    }

    @Test
    void reloadOfDisconnectedPluginDoesNotConfirmSuccess() throws Exception {
        assertThat(UltiToolsAPI.isConnected(harness.plugin)).isFalse();

        run("reload");

        assertThat(nextReply(player)).isEqualTo("Could not reload messages: this plugin is not connected to UltiTools.");
        assertThat(player.nextComponentMessage()).isNull();
    }

    @Test
    void rootPermissionHidesCommandAndPreventsWrites() {
        player.setOp(false);
        var source = ExternalCommands.source(player);
        for (String label : List.of("ultiext", "uext")) {
            assertThat(harness.dispatcher.getRoot().getChild(label).canUse(source)).isFalse();
            assertThrows(CommandSyntaxException.class, () -> harness.execute(player, label + " visit Alex"));
            assertThrows(CommandSyntaxException.class, () -> harness.execute(player, label + " reload"));
        }
        verifyNoInteractions(harness.data);
        assertThat(player.nextComponentMessage()).isNull();
    }

    @Test
    void failedUpdateSendsOnlyError() throws Exception {
        var existing = new VisitorRecord("Alex");
        when(harness.data.getAll(any(WhereCondition.class))).thenReturn(List.of(existing));
        doThrow(new IllegalAccessException("denied")).when(harness.data).update(existing);
        run("visit Alex");
        assertThat(nextReply(player)).isEqualTo("[ERROR] Update failed: denied");
        assertThat(player.nextComponentMessage()).isNull();
    }

    @Test
    void dataCommandsWithoutAnOperatorSendOnlyErrors() throws Exception {
        when(harness.plugin.getVisitorData()).thenReturn(null);
        for (String input : List.of("visit Alex", "visitors", "delvisitor Alex")) {
            run(input);
            assertThat(nextReply(player)).isEqualTo("[ERROR] DataOperator not initialized!");
        }
        assertThat(player.nextComponentMessage()).isNull();
        verifyNoInteractions(harness.data);
    }

    @Test
    void joinListenerReportsUpdateFailure() throws Exception {
        var existing = new VisitorRecord("Steve");
        when(harness.data.getAll(any(WhereCondition.class))).thenReturn(List.of(existing));
        doThrow(new IllegalAccessException("denied")).when(harness.data).update(existing);
        harness.joinListener.onJoin(new PlayerJoinEvent(player, (Component) null));
        assertThat(nextReply(player)).isEqualTo("Hello Steve" + GreetCommandTest.HELLO_SUFFIX);
        assertThat(nextReply(player)).isEqualTo("[ExtExample] Failed to update visit: denied");
        assertThat(player.nextComponentMessage()).isNull();
    }

    @Test
    void enableConnectsBeforeResolvingDataAndDisableDisconnects() {
        var plugin = mock(UltiToolsExtExample.class);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("external-example-test"));
        doCallRealMethod().when(plugin).onEnable();
        doCallRealMethod().when(plugin).onDisable();
        when(plugin.getVisitorData()).thenCallRealMethod();
        try (var api = mockStatic(UltiToolsAPI.class)) {
            api.when(() -> UltiToolsAPI.getDataOperator(plugin, VisitorRecord.class)).thenAnswer(call -> {
                api.verify(() -> UltiToolsAPI.connect(plugin));
                return harness.data;
            });
            plugin.onEnable();
            assertThat(plugin.getVisitorData()).isSameAs(harness.data);
            plugin.onDisable();
            api.verify(() -> UltiToolsAPI.disconnect(plugin));
            assertThat(plugin.getVisitorData()).isNull();
        }
    }

    @Test
    void enablePropagatesConnectFailureAndDisableIsSafe() {
        var plugin = mock(UltiToolsExtExample.class);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("external-example-test"));
        doCallRealMethod().when(plugin).onEnable();
        doCallRealMethod().when(plugin).onDisable();
        when(plugin.getVisitorData()).thenCallRealMethod();
        var failure = new IllegalStateException("Failed to connect");
        try (var api = mockStatic(UltiToolsAPI.class)) {
            api.when(() -> UltiToolsAPI.connect(plugin)).thenThrow(failure);
            api.when(() -> UltiToolsAPI.disconnect(plugin)).thenCallRealMethod();

            assertThat(assertThrows(IllegalStateException.class, plugin::onEnable)).isSameAs(failure);
            api.verify(() -> UltiToolsAPI.connect(plugin));
            api.verifyNoMoreInteractions();
            assertThat(plugin.getVisitorData()).isNull();

            assertDoesNotThrow(plugin::onDisable);
            api.verify(() -> UltiToolsAPI.disconnect(plugin));
            assertThat(plugin.getVisitorData()).isNull();
        }
    }

    @Test
    void disableClearsCachedDataEvenIfDisconnectThrows() {
        var plugin = mock(UltiToolsExtExample.class);
        var logger = mock(Logger.class);
        when(plugin.getLogger()).thenReturn(logger);
        doCallRealMethod().when(plugin).onEnable();
        doCallRealMethod().when(plugin).onDisable();
        when(plugin.getVisitorData()).thenCallRealMethod();
        var failure = new IllegalStateException("Failed to disconnect");
        try (var api = mockStatic(UltiToolsAPI.class)) {
            api.when(() -> UltiToolsAPI.getDataOperator(plugin, VisitorRecord.class)).thenReturn(harness.data);
            api.when(() -> UltiToolsAPI.disconnect(plugin)).thenThrow(failure);
            plugin.onEnable();
            assertThat(plugin.getVisitorData()).isSameAs(harness.data);

            assertThat(assertThrows(IllegalStateException.class, plugin::onDisable)).isSameAs(failure);
            assertThat(plugin.getVisitorData()).isNull();
            verify(logger, never()).info("UltiTools External Example disabled!");
        }
    }

    private int run(String input) throws CommandSyntaxException {
        return harness.execute(player, "ultiext " + input);
    }
}
