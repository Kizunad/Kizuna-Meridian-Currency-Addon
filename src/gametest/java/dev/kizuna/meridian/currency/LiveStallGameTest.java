package dev.kizuna.meridian.currency;

import static dev.kizuna.meridian.currency.MerchantOffers.Page.BUY;
import static dev.kizuna.meridian.currency.MerchantOffers.Page.SELL;

import dev.kizuna.meridian.inventory.MobInventories;
import dev.kizuna.meridian.inventory.MobInventory;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** 宿主当场开的货单：价钱、限量由宿主说了算，变了就得重新报价；宿主中途不做了就收窗；窗上的按钮先收窗再转给宿主。 */
public final class LiveStallGameTest {
    private static final Identifier BOOK = Identifier.parse("meridian_currency_gametest:book");
    private static final Identifier HIDE = Identifier.parse("meridian_currency_gametest:hide");
    private static final Identifier CHORE = Identifier.parse("meridian_currency_gametest:chore");
    private static final Identifier COPPER = Identifier.parse("meridian_currency:copper");
    private static final int PRICE = 10;
    private static final int BID = 4;
    private static final int PURSE = 60;
    private static final int TILL = 20;
    private static final double REACH = 8;
    private static final Component OWN_WORDS = Component.literal("零钱不够");

    /** 宿主这一侧眼下的主意。 */
    private static final class Host {
        int price = PRICE;
        int lots = 2;
        boolean open = true;
        int chores;

        Stall stall(MerchantFixture f) {
            var service = new Stall.Service(CHORE, Component.literal("别的事"), player -> chores++);
            var live = new Stall.Live(REACH, player -> List.of(
                    new MerchantOffers.Line(BOOK, BUY, new ItemStack(Items.BOOK), new Price(COPPER, price), lots),
                    new MerchantOffers.Line(HIDE, SELL, new ItemStack(Items.LEATHER), new Price(COPPER, BID), 64)));
            return Stall.live(f.stall.id(), f.stall.actor(), live, (viewer, actor) -> open)
                    .with(new Stall.Counter(List.of(service), Optional.of(OWN_WORDS)));
        }
    }

    private static void stock(MerchantFixture f) {
        var pack = MobInventories.open(f.stall.actor());
        for (int slot = 0; slot < MobInventory.SIZE; slot++) {
            pack.extract(slot, Integer.MAX_VALUE);
        }
        pack.insert(new ItemStack(Items.BOOK, 5));
        pack.insert(MerchantFixture.cash(TILL));
    }

    /** 照游戏里那样开窗，从发给客人的包里取这扇窗的号。 */
    private static UUID window(MerchantFixture f, Stall stall) {
        f.customer.connection().packets().clear();
        TradeCounter.open(f.player, stall, Component.empty());
        return f.customer.connection().packets().stream().filter(ClientboundCustomPayloadPacket.class::isInstance)
                .map(packet -> ((ClientboundCustomPayloadPacket) packet).payload())
                .filter(TradeWire.Open.class::isInstance).map(TradeWire.Open.class::cast)
                .findFirst().orElseThrow().session();
    }

    @GameTest
    public void theHostSetsPricesAndLimits(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            stock(f);
            f.carry(MerchantFixture.cash(PURSE), new ItemStack(Items.LEATHER, 2));
            var host = new Host();
            var view = f.trades.open(f.player, host.stall(f));
            test.assertTrue(view.stock().buy().getFirst().availableLots() == 2, "宿主限两份，货架上五本就给看五份");
            test.assertTrue(view.stock().sell().getFirst().availableLots() == 2, "手里两张皮，能卖的份数不对");
            f.confirm(f.quote(view, BUY, 0, 2));
            test.assertTrue(MerchantFixture.count(f.purse(), CurrencyGameTest.CASH) == PURSE - 2 * PRICE, "买两本付的钱不对");
            view = f.trades.view(f.player, view.session());
            f.confirm(f.quote(view, SELL, 0, 1));
            test.assertTrue(MerchantFixture.count(f.purse(), CurrencyGameTest.CASH) == PURSE - 2 * PRICE + BID,
                    "卖一张皮收的钱不对");
        }
        test.succeed();
    }

    @GameTest
    public void aNewPriceVoidsTheOldQuote(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            stock(f);
            f.carry(MerchantFixture.cash(PURSE));
            var host = new Host();
            var view = f.trades.open(f.player, host.stall(f));
            var quote = f.quote(view, BUY, 0, 1);
            host.price = PRICE * 2;
            try {
                f.confirm(quote);
                test.fail(Component.literal("涨价以后旧报价还能成交"));
            } catch (TradeRejected stale) {
                test.assertTrue(stale.reason() == TradeRejected.Reason.STALE, "旧报价作废的缘由不对 " + stale.reason());
            }
            test.assertTrue(MerchantFixture.count(f.purse(), CurrencyGameTest.CASH) == PURSE, "作废的报价动了钱");
            var fresh = f.trades.view(f.player, view.session());
            test.assertTrue(fresh.version() != view.version(), "涨价没换版次");
            f.confirm(f.quote(fresh, BUY, 0, 1));
            test.assertTrue(MerchantFixture.count(f.purse(), CurrencyGameTest.CASH) == PURSE - PRICE * 2, "没按新价收钱");
        }
        test.succeed();
    }

    @GameTest
    public void theWindowClosesWhenTheHostBacksOut(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            stock(f);
            var host = new Host();
            var stall = host.stall(f);
            TradeCounter.open(f.player, stall, Component.empty());
            test.assertTrue(TradeCounter.trading(f.player, stall.actor()), "开了窗却不算在做买卖");
            host.open = false;
            test.assertTrue(!TradeCounter.trading(f.player, stall.actor()), "宿主不做了还算在做买卖");
            host.open = true;
            TradeCounter.open(f.player, stall, Component.empty());
            TradeCounter.dismiss(f.player, stall.actor());
            test.assertTrue(!TradeCounter.trading(f.player, stall.actor())
                    && !TradeCounter.watching(f.player.getUUID()), "宿主收摊以后窗还开着");
        }
        test.succeed();
    }

    @GameTest
    public void buttonsCloseTheWindowThenReachTheHost(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            stock(f);
            var host = new Host();
            var stall = host.stall(f);
            var session = window(f, stall);
            TradeCounter.serve(f.player, new TradeWire.Serve(session, CHORE));
            test.assertTrue(host.chores == 1 && f.trades.trading(f.player).isEmpty(), "点了按钮，宿主没接到或者窗没关");
            // 窗已经关了，再来一遍不算。
            TradeCounter.serve(f.player, new TradeWire.Serve(session, CHORE));
            test.assertTrue(host.chores == 1, "关了的窗上按钮还能点");
        }
        test.succeed();
    }

    @GameTest
    public void noChangeIsSaidInTheKeepersOwnWords(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            stock(f);
            f.carry(MerchantFixture.cash(PURSE));
            var host = new Host();
            var stall = host.stall(f);
            var change = new TradeRejected(TradeRejected.Reason.CHANGE);
            f.trades.open(f.player, stall);
            test.assertTrue(TradeCounter.notice(f.player, change, BUY).equals(OWN_WORDS), "找不开没用店家自己的话");
            var funds = new TradeRejected(TradeRejected.Reason.FUNDS);
            test.assertTrue(TradeCounter.notice(f.player, funds, BUY).equals(TradeCounter.label("funds")), "钱不够说成了别的");
            // 没备自己的话的，用通用的提示。
            f.trades.open(f.player, stall.with(Stall.Counter.PLAIN));
            test.assertTrue(TradeCounter.notice(f.player, change, BUY).equals(TradeCounter.label("change_short")),
                    "没有自己的话时该用通用的提示");
        }
        test.succeed();
    }

    @GameTest
    public void aWrittenCatalogMayCarryButtonsToo(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            var chores = new int[1];
            var service = new Stall.Service(CHORE, Component.literal("别的事"), player -> chores[0]++);
            var stall = f.stall.with(new Stall.Counter(List.of(service), Optional.empty()));
            var session = window(f, stall);
            TradeCounter.serve(f.player, new TradeWire.Serve(session, CHORE));
            test.assertTrue(chores[0] == 1 && f.trades.trading(f.player).isEmpty(), "写好的货单上按钮不管用");
        }
        test.succeed();
    }
}
