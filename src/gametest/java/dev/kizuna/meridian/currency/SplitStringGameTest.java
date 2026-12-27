package dev.kizuna.meridian.currency;

import static dev.kizuna.meridian.currency.CurrencyGameTest.CASH;
import static dev.kizuna.meridian.currency.CurrencyGameTest.COPPER;
import static dev.kizuna.meridian.currency.CurrencyGameTest.FRAGMENT;
import static dev.kizuna.meridian.currency.CurrencyGameTest.STRING;
import static dev.kizuna.meridian.currency.CurrencyGameTest.SYCEE;
import static dev.kizuna.meridian.currency.CurrencyGameTest.count;
import static dev.kizuna.meridian.currency.CurrencyGameTest.reject;
import static dev.kizuna.meridian.currency.CurrencyGameTest.service;
import static dev.kizuna.meridian.currency.CurrencyGameTest.stack;
import static dev.kizuna.meridian.currency.CurrencyGameTest.till;
import static dev.kizuna.meridian.currency.WornPurseGameTest.PURSE;
import static dev.kizuna.meridian.currency.WornPurseGameTest.customer;
import static dev.kizuna.meridian.currency.WornPurseGameTest.inPurse;
import static dev.kizuna.meridian.currency.WornPurseGameTest.inSlots;
import static dev.kizuna.meridian.currency.WornPurseGameTest.purse;
import static dev.kizuna.meridian.currency.WornPurseGameTest.wear;

import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Mount;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** 只带钱串买便宜东西：钱匣找不开时当场解开一贯，剩下的散钱归客人；银子不能这么拆。 */
public final class SplitStringGameTest {
    private static final int PRICE = 60;
    private static final int STRING_WEN = 1000;
    private static final int REST = STRING_WEN - PRICE;
    private static final int TILL = 30;
    private static final int FULL = 64;
    private static final int FEW = 5;
    private static final int FRAGMENT_WEN = 100;
    private static final int FRAGMENT_REST = REST / FRAGMENT_WEN;
    /** 一千零二十四文散铜钱：不用碎银也找得开。 */
    private static final int TILL_STACKS = 16;

    @GameTest
    public void oneStringBuysACheapThingWithoutTouchingTheTill(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            player.getInventory().setItem(0, stack(STRING, 1));
            var counter = counter(test);
            var quote = quote(test, player, counter, PRICE);
            test.assertTrue(quote.money().debit().equals(Map.of(STRING.toString(), 1))
                    && quote.money().change().equals(Map.of(CASH.toString(), REST)), "账单不对：" + quote.money());
            service(test).settle(UUID.randomUUID(), quote);
            test.assertTrue(inSlots(player, STRING) == 0 && inSlots(player, CASH) == REST
                    && player.getInventory().countItem(Items.BRICK) == 1, "客人手里不对：铜钱 " + inSlots(player, CASH));
            test.assertTrue(count(counter, CASH) == TILL + PRICE && count(counter, STRING) == 0,
                    "钱匣不对：铜钱 " + count(counter, CASH));
        }
        test.succeed();
    }

    @GameTest
    public void silverStillNeedsChangeFromTheTill(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            var counter = counter(test);
            for (var silver : new ItemStack[] {stack(FRAGMENT, 1), stack(SYCEE, 1)}) {
                player.getInventory().setItem(0, silver);
                reject(test, TradeRejected.Reason.CHANGE, () -> quote(test, player, counter, PRICE));
            }
            test.assertTrue(count(counter, CASH) == TILL && inSlots(player, SYCEE) == 1, "没成交却动了钱");
        }
        test.succeed();
    }

    /** 要付一贯零六十文：一贯整付，只解另一贯。 */
    @GameTest
    public void onlyOneStringIsUntied(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            player.getInventory().setItem(0, stack(STRING, 3));
            var counter = counter(test);
            var quote = quote(test, player, counter, STRING_WEN + PRICE);
            test.assertTrue(quote.money().debit().equals(Map.of(STRING.toString(), 2))
                    && quote.money().change().equals(Map.of(CASH.toString(), REST)), "账单不对：" + quote.money());
            service(test).settle(UUID.randomUUID(), quote);
            test.assertTrue(inSlots(player, STRING) == 1 && inSlots(player, CASH) == REST
                    && count(counter, STRING) == 1 && count(counter, CASH) == TILL + PRICE, "整付和解开的贯数不对");
        }
        test.succeed();
    }

    /** 钱袋里的一贯同样能解，散钱先回钱袋，装不下的进随身格。 */
    @GameTest
    public void aStringInTheWaistPurseSplitsToo(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            wear(player, Mount.WAIST_RIGHT_FRONT, purse(player, PURSE, stack(STRING, 1)));
            var counter = counter(test);
            service(test).settle(UUID.randomUUID(), quote(test, player, counter, PRICE));
            int kept = inPurse(player, CASH);
            test.assertTrue(inPurse(player, STRING) == 0 && kept >= FULL && kept + inSlots(player, CASH) == REST,
                    "袋里 " + kept + "，随身格 " + inSlots(player, CASH));
            test.assertTrue(count(counter, CASH) == TILL + PRICE, "对方没收到钱");
        }
        test.succeed();
    }

    /** 散钱放不下：说是客人放不下，钱货不动。 */
    @GameTest
    public void noRoomForTheLooseCoinsNamesTheCustomer(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            var slots = player.getInventory().getNonEquipmentItems();
            for (int slot = 0; slot < slots.size(); slot++) {
                player.getInventory().setItem(slot, new ItemStack(Items.STONE, FULL));
            }
            player.getInventory().setItem(0, stack(STRING, 1));
            player.getInventory().setItem(1, ItemStack.EMPTY);
            var counter = counter(test);
            try {
                quote(test, player, counter, PRICE);
                test.fail("散钱放不下也开了价");
            } catch (TradeRejected rejected) {
                test.assertTrue(rejected.reason() == TradeRejected.Reason.SPACE
                        && rejected.full() == TradeRejected.Full.PAYER, rejected.reason() + "/" + rejected.full());
            }
            test.assertTrue(inSlots(player, STRING) == 1 && count(counter, CASH) == TILL, "没成交却动了钱");
        }
        test.succeed();
    }

    /** 改过名的一贯是纪念，不解。 */
    @GameTest
    public void aNamedStringIsNeverUntied(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            var keepsake = stack(STRING, 1);
            keepsake.set(DataComponents.CUSTOM_NAME, Component.literal("压岁钱"));
            player.getInventory().setItem(0, keepsake);
            var counter = counter(test);
            reject(test, TradeRejected.Reason.CHANGE, () -> quote(test, player, counter, PRICE));
        }
        test.succeed();
    }

    /** 剩的整百文先拿掌柜的碎银换，有几块换几块：身上只剩八格空也买得成，掌柜的总文数只多出货钱。 */
    @GameTest
    public void theKeepersFragmentsStandInForLooseHundreds(GameTestHelper test) {
        for (int held : new int[] {FRAGMENT_REST + 3, FEW}) {
            try (var f = new MerchantFixture(test)) {
                int swapped = Math.min(held, FRAGMENT_REST);
                fill(f.player, 8);
                f.player.getInventory().setItem(0, stack(STRING, 1));
                f.open(stack(CASH, TILL), stack(FRAGMENT, held), new ItemStack(Items.BRICK));
                var quote = f.currency.quote(f.purse(), f.till(), new Price(COPPER, PRICE), new ItemStack(Items.BRICK));
                int loose = REST - swapped * FRAGMENT_WEN;
                test.assertTrue(quote.money().debit().equals(Map.of(STRING.toString(), 1)) && quote.money().change()
                        .equals(Map.of(FRAGMENT.toString(), swapped, CASH.toString(), loose)), "账单不对：" + quote.money());
                f.currency.settle(UUID.randomUUID(), quote);
                test.assertTrue(inSlots(f.player, FRAGMENT) == swapped && inSlots(f.player, CASH) == loose
                        && f.player.getInventory().countItem(Items.BRICK) == 1, "客人手里不对：" + f.purse().contents());
                test.assertTrue(money(f.till()) == TILL + held * FRAGMENT_WEN + PRICE, "掌柜的总文数不对：" + f.till().contents());
            }
        }
        test.succeed();
    }

    /** 钱匣自己找得开时也先给碎银，不拿满匣散铜钱塞给客人。 */
    @GameTest
    public void ordinaryChangeAlsoStartsWithTheLargerPieces(GameTestHelper test) {
        try (var customer = customer(test)) {
            var player = customer.player();
            var slots = new ItemStack[TILL_STACKS + 3];
            Arrays.fill(slots, ItemStack.EMPTY);
            for (int slot = 0; slot < TILL_STACKS; slot++) {
                slots[slot] = stack(CASH, FULL);
            }
            slots[TILL_STACKS] = stack(FRAGMENT, FRAGMENT_REST);
            slots[TILL_STACKS + 1] = new ItemStack(Items.BRICK);
            var counter = till(service(test), slots);
            for (var coin : new ItemStack[] {stack(STRING, 1), stack(SYCEE, 1)}) {
                player.getInventory().setItem(0, coin);
                var quote = quote(test, player, counter, PRICE);
                test.assertTrue(quote.money().change().equals(Map.of(FRAGMENT.toString(), FRAGMENT_REST,
                        CASH.toString(), REST - FRAGMENT_REST * FRAGMENT_WEN)), "找零不对：" + quote.money());
            }
        }
        test.succeed();
    }

    /** 碎银换完还是放不下：照旧说是客人放不下。 */
    @GameTest
    public void stillNoRoomAfterSwappingIsRefused(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            fill(f.player, 0);
            f.player.getInventory().setItem(0, stack(STRING, 1));
            f.open(stack(CASH, TILL), stack(FRAGMENT, FRAGMENT_REST), new ItemStack(Items.BRICK));
            try {
                f.currency.quote(f.purse(), f.till(), new Price(COPPER, PRICE), new ItemStack(Items.BRICK));
                test.fail("放不下也开了价");
            } catch (TradeRejected rejected) {
                test.assertTrue(rejected.reason() == TradeRejected.Reason.SPACE
                        && rejected.full() == TradeRejected.Full.PAYER, rejected.reason() + "/" + rejected.full());
            }
            test.assertTrue(TradeCounter.notice(f.player, new TradeRejected(TradeRejected.Reason.SPACE,
                    TradeRejected.Full.PAYER), MerchantOffers.Page.BUY).equals(TradeCounter.label("space")), "话说得不对");
            test.assertTrue(TradeCounter.notice(f.player, new TradeRejected(TradeRejected.Reason.SPACE,
                    TradeRejected.Full.PAYEE), MerchantOffers.Page.SELL).equals(TradeCounter.label("sold_space")), "话说得不对");
        }
        test.succeed();
    }

    /** 随身格压满石头，只在第一格之后留 free 格空。 */
    private static void fill(ServerPlayer player, int free) {
        int size = player.getInventory().getNonEquipmentItems().size();
        for (int slot = 1; slot < size; slot++) {
            player.getInventory().setItem(slot, slot <= free ? ItemStack.EMPTY : new ItemStack(Items.STONE, FULL));
        }
    }

    private static long money(CurrencyAccount account) {
        return CurrencyMod.catalog().denominations().stream()
                .mapToLong(coin -> coin.value() * count(account, coin.item())).sum();
    }

    private static CurrencyAccount counter(GameTestHelper test) {
        return till(service(test), new ItemStack(Items.BRICK), stack(CASH, TILL), ItemStack.EMPTY, ItemStack.EMPTY);
    }

    private static CurrencyService.Quote quote(GameTestHelper test, ServerPlayer player, CurrencyAccount counter,
                                               int price) {
        return service(test).quote(service(test).player(player), counter, new Price(COPPER, price),
                new ItemStack(Items.BRICK));
    }
}
