package dev.kizuna.meridian.currency;

import static dev.kizuna.meridian.currency.MerchantFixture.*;
import static dev.kizuna.meridian.currency.MerchantOffers.Page.BUY;

import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;

/** 交易窗口入口：选货刷包限频、报价不落盘、重生后的旧窗口记录。 */
public final class TradeCounterGameTest {
    private static final int BURST = TradeCounter.PICK_BUDGET * 3;
    private static final int NEXT_WINDOW = 12;

    @GameTest
    public void pickFloodIsThrottledAndQuotesStayInMemory(GameTestHelper test) {
        var f = new MerchantFixture(test);
        f.carry(cash(MAX_CASH), cash(PRICE - MAX_CASH));
        var view = f.open(new ItemStack(Items.BOOK), ItemStack.EMPTY);
        for (int sequence = 1; sequence <= BURST; sequence++) {
            var selection = new MerchantService.Selection(view.version(), BUY, BOOK, 1, sequence);
            TradeCounter.receivePick(f.player, new TradeWire.Pick(view.session(), selection));
        }
        var ticketFile = tickets(f).resolve(f.player.getUUID() + ".json");
        test.assertTrue(f.trades.lastTicket(f.player).orElseThrow().sequence() == TradeCounter.PICK_BUDGET,
                "同一周期内超出预算的选货包仍被逐个报价");
        test.assertTrue(!Files.exists(ticketFile), "只报价未确认就写了凭据文件");
        test.runAfterDelay(NEXT_WINDOW, () -> {
            var ticket = f.trades.lastTicket(f.player).orElseThrow();
            test.assertTrue(ticket.sequence() == BURST, "下个周期没有补报最后一包");
            test.assertTrue(!Files.exists(ticketFile), "补报时写了凭据文件");
            f.trades.confirm(f.player, ticket);
            test.assertTrue(Files.exists(ticketFile), "确认前没有落盘凭据");
            f.close();
            test.succeed();
        });
    }

    @GameTest
    public void respawnDropsStaleWatcher(GameTestHelper test) {
        var f = new MerchantFixture(test);
        f.open(new ItemStack(Items.BOOK), ItemStack.EMPTY);
        TradeCounter.open(f.player, f.stall, Component.empty());
        var id = f.player.getUUID();
        test.assertTrue(TradeCounter.watching(id), "开窗没有登记刷新");
        f.player.die(f.player.damageSources().genericKill());
        var server = f.player.level().getServer();
        var respawned = server.getPlayerList().respawn(f.player, false /* keepAllPlayerData */,
                Entity.RemovalReason.KILLED);
        test.assertTrue(respawned != f.player, "重生没有换玩家对象");
        // 原版收到重生包时由连接换上新玩家；这里直接调重生，得自己换，否则退场移走的是旧对象，
        // 新玩家会一直留在世界里，把 128 格外别的用例的怪当成离人太远清掉。
        f.player.connection.player = respawned;
        test.runAfterDelay(NEXT_WINDOW, () -> {
            test.assertTrue(!TradeCounter.watching(id), "重生后旧玩家对象的窗口记录还留着");
            f.close();
            test.assertTrue(!test.getLevel().players().contains(respawned), "重生的玩家没有退场");
            test.succeed();
        });
    }

    private static Path tickets(MerchantFixture f) {
        var root = f.player.level().getServer().getWorldPath(LevelResource.ROOT);
        return root.resolve("meridian_currency").resolve("merchant-tickets");
    }
}
