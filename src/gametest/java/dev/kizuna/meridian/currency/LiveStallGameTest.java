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

    /** 在这扇窗里点一样货，取掌柜答的那一包。 */
    private static TradeWire.Reply picked(MerchantFixture f, UUID session, MerchantOffers.Page page, int sequence) {
        f.customer.connection().packets().clear();
        long version = f.trades.view(f.player, session).version();
        TradeCounter.receivePick(f.player, new TradeWire.Pick(session,
                new MerchantService.Selection(version, page, 0, 1, sequence)));
        return f.customer.connection().packets().stream().filter(ClientboundCustomPayloadPacket.class::isInstance)
                .map(packet -> ((ClientboundCustomPayloadPacket) packet).payload())
                .filter(TradeWire.Reply.class::isInstance).map(TradeWire.Reply.class::cast).findFirst().orElseThrow();
    }

    @GameTest
    public void theKeeperSpeaksOfTheWareBeingLookedAt(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            stock(f);
            f.carry(new ItemStack(Items.LEATHER, 2));
            var praise = Component.literal("纸好");
            var stall = new Host().stall(f).with(new Stall.Counter(List.of(), Optional.empty(),
                    goods -> goods.is(Items.BOOK) ? Optional.of(praise) : Optional.empty()));
            var session = window(f, stall);
            var reply = picked(f, session, BUY, 1);
            // 身上一文没有：买不起是一回事，话照说。
            test.assertTrue(reply.bill().isEmpty() && reply.remark().equals(Optional.of(praise)), "点了书没听见说书的话");
            test.assertTrue(picked(f, session, SELL, 2).remark().isEmpty(), "卖货那页不该夸客人的东西");
            var silent = window(f, new Host().stall(f));
            test.assertTrue(picked(f, silent, BUY, 1).remark().isEmpty(), "没备话的掌柜不该开口");
        }
        test.succeed();
    }

    @GameTest
    public void theKeeperExplainsWhatHePaysAndWhyHeCannot(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            stock(f);
            f.carry(MerchantFixture.cash(PURSE), new ItemStack(Items.LEATHER, 2));
            var why = Component.literal("皮子蹭花了");
            var tooDear = Component.literal("去镇上问问");
            var rule = new Stall.Buying() {
                @Override
                public Optional<Component> note(ItemStack goods) {
                    return goods.is(Items.LEATHER) ? Optional.of(why) : Optional.empty();
                }

                @Override
                public Optional<Component> noFunds(ItemStack goods) {
                    return goods.is(Items.LEATHER) ? Optional.of(tooDear) : Optional.empty();
                }
            };
            var plain = new Host().stall(f);
            var session = window(f, plain.with(plain.counter().buying(rule)));
            var offer = picked(f, session, SELL, 1);
            test.assertTrue(offer.bill().isPresent() && offer.notice().equals(why), "报了价没带上那句短话");
            test.assertTrue(picked(f, session, BUY, 2).notice().equals(Component.empty()), "买货那页说了收货的话");
            // 钱匣掏空，付不起。
            var pack = MobInventories.open(f.stall.actor());
            for (int slot = 0; slot < MobInventory.SIZE; slot++) {
                pack.extract(slot, Integer.MAX_VALUE);
            }
            var refused = picked(f, session, SELL, 3);
            test.assertTrue(refused.bill().isEmpty() && refused.notice().equals(tooDear), "付不起时没用他自己的话");
            var silent = window(f, new Host().stall(f));
            test.assertTrue(picked(f, silent, SELL, 1).notice().equals(TradeCounter.label("till_funds")),
                    "没备话的掌柜没用通用的提示");
        }
        test.succeed();
    }

    /** 摆在卖货那页却不收的：单价写「不收」，点了说为什么，报不出价；别的行照常。 */
    @GameTest
    public void whatTheKeeperWillNotTakeSaysSoInsteadOfAPrice(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            stock(f);
            f.carry(MerchantFixture.cash(PURSE), new ItemStack(Items.LEATHER, 2), new ItemStack(Items.STICK, 2));
            var why = Component.literal("树枝遍地都是");
            var rule = new Stall.Buying() {
                @Override
                public Optional<Component> note(ItemStack goods) {
                    return Optional.empty();
                }

                @Override
                public Optional<Component> noFunds(ItemStack goods) {
                    return Optional.empty();
                }

                @Override
                public Optional<Component> declines(ItemStack goods) {
                    return goods.is(Items.STICK) ? Optional.of(why) : Optional.empty();
                }
            };
            var live = new Stall.Live(REACH, player -> List.of(
                    new MerchantOffers.Line(CHORE, SELL, new ItemStack(Items.STICK), new Price(COPPER, 1), 0),
                    new MerchantOffers.Line(HIDE, SELL, new ItemStack(Items.LEATHER), new Price(COPPER, BID), 64)));
            var stall = Stall.live(f.stall.id(), f.stall.actor(), live, (viewer, actor) -> true);
            var session = window(f, stall.with(stall.counter().buying(rule)));
            f.confirm(f.quote(f.trades.view(f.player, session), SELL, 1, 1));
            test.assertTrue(MerchantFixture.count(f.purse(), CurrencyGameTest.CASH) == PURSE + BID, "照收的那样没卖成");
            var reply = picked(f, session, SELL, 2);
            test.assertTrue(reply.bill().isEmpty() && reply.notice().equals(why), "不收的东西没说为什么：" + reply.notice());
            var rows = reply.stock().sell();
            test.assertTrue(rows.getFirst().price().equals(TradeCounter.label("declined"))
                    && !rows.getLast().price().equals(TradeCounter.label("declined")), "「不收」写错了行");
        }
        test.succeed();
    }

    /** 卖成了告诉宿主一次，件数是这一笔的；同一张凭据重交不再说，买货不说。 */
    @GameTest
    public void theHostHearsOnceWhatHeBought(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            stock(f);
            f.carry(MerchantFixture.cash(PURSE), new ItemStack(Items.LEATHER, 2));
            var bought = new java.util.ArrayList<ItemStack>();
            var rule = new Stall.Buying() {
                @Override
                public Optional<Component> note(ItemStack goods) {
                    return Optional.empty();
                }

                @Override
                public Optional<Component> noFunds(ItemStack goods) {
                    return Optional.empty();
                }

                @Override
                public void bought(ItemStack goods) {
                    bought.add(goods);
                }
            };
            var plain = new Host().stall(f);
            var merchants = CurrencyService.get(test.getLevel().getServer()).merchants();
            var view = merchants.open(f.player, plain.with(plain.counter().buying(rule)));
            var sale = merchants.select(f.player, view.session(),
                    new MerchantService.Selection(view.version(), SELL, 0, 2, 1));
            test.assertTrue(bought.isEmpty(), "只报了价就说收下了");
            merchants.confirm(f.player, sale.ticket());
            merchants.confirm(f.player, sale.ticket());
            test.assertTrue(bought.size() == 1 && bought.getFirst().is(Items.LEATHER) && bought.getFirst().getCount() == 2,
                    "收下的东西没告诉宿主，或说错了：" + bought);
            view = merchants.view(f.player, view.session());
            var purchase = merchants.select(f.player, view.session(),
                    new MerchantService.Selection(view.version(), BUY, 0, 1, 2));
            merchants.confirm(f.player, purchase.ticket());
            test.assertTrue(bought.size() == 1, "客人买货也说收下了");
        }
        test.succeed();
    }

    @GameTest
    public void hagglingReachesTheHostAndTheNewPriceComesBack(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            stock(f);
            f.carry(MerchantFixture.cash(PURSE));
            var host = new Host();
            var asked = new int[1];
            var answer = Component.literal("让你一文");
            var rule = new Stall.Haggle() {
                @Override
                public boolean open(ItemStack goods) {
                    return goods.is(Items.BOOK) && asked[0] == 0;
                }

                @Override
                public Component ask(ItemStack goods) {
                    asked[0]++;
                    host.price--;
                    return answer;
                }
            };
            var session = window(f, host.stall(f).with(new Stall.Counter(List.of(), Optional.empty(),
                    goods -> Optional.empty(), Optional.of(rule))));
            var view = f.trades.view(f.player, session);
            var old = f.quote(view, BUY, 0, 1);
            f.customer.connection().packets().clear();
            TradeCounter.haggle(f.player, new TradeWire.Haggle(session, view.version(), 0));
            var reply = f.customer.connection().packets().stream()
                    .filter(ClientboundCustomPayloadPacket.class::isInstance)
                    .map(packet -> ((ClientboundCustomPayloadPacket) packet).payload())
                    .filter(TradeWire.Reply.class::isInstance).map(TradeWire.Reply.class::cast).findFirst().orElseThrow();
            test.assertTrue(asked[0] == 1 && reply.remark().equals(Optional.of(answer)), "讲价没传到宿主或者没带回话");
            test.assertTrue(!reply.stock().buy().getFirst().haggle(), "讲过一次还摆着讲价按钮");
            try {
                f.confirm(old);
                test.fail(Component.literal("讲下价来，旧报价还能成交"));
            } catch (TradeRejected stale) {
                test.assertTrue(stale.reason() == TradeRejected.Reason.STALE, "旧报价作废的缘由不对 " + stale.reason());
            }
            var fresh = f.trades.view(f.player, session);
            // 改过的客户端再发一遍也不算。
            TradeCounter.haggle(f.player, new TradeWire.Haggle(session, fresh.version(), 0));
            test.assertTrue(asked[0] == 1, "不能讲了还讲成一次");
            f.confirm(f.quote(f.trades.view(f.player, session), BUY, 0, 1));
            test.assertTrue(MerchantFixture.count(f.purse(), CurrencyGameTest.CASH) == PURSE - (PRICE - 1),
                    "没按讲下来的价收钱");
        }
        test.succeed();
    }
}
