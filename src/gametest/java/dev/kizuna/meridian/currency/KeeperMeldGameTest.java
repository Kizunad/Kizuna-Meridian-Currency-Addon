package dev.kizuna.meridian.currency;

import static dev.kizuna.meridian.currency.CurrencyGameTest.CASH;
import static dev.kizuna.meridian.currency.CurrencyGameTest.COPPER;
import static dev.kizuna.meridian.currency.CurrencyGameTest.FRAGMENT;
import static dev.kizuna.meridian.currency.CurrencyGameTest.STRING;
import static dev.kizuna.meridian.currency.CurrencyGameTest.SYCEE;
import static dev.kizuna.meridian.currency.CurrencyGameTest.count;
import static dev.kizuna.meridian.currency.CurrencyGameTest.reject;
import static dev.kizuna.meridian.currency.CurrencyGameTest.stack;

import dev.kizuna.meridian.inventory.MobInventory;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** 生意人的背囊放不下一大把散铜钱时，按目录拆兑并成大面额入袋；双方合计的文数一文不差。 */
public final class KeeperMeldGameTest {
    private static final int FULL = CurrencyGameTest.LARGE_STACK;
    private static final int POCKETFUL = 18 * FULL;
    private static final List<Item> GOODS = List.of(Items.BOOK, Items.PAPER, Items.LEATHER, Items.BRICK, Items.FLINT);

    @GameTest
    public void roomyBagKeepsTheCoinsAsPaid(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            f.carry(copper(300));
            f.open(new ItemStack(Items.BOOK));
            sell(test, f, 300);
            test.assertTrue(count(f.till(), CASH) == 300 && count(f.till(), FRAGMENT) == 0, "放得下也并了钱");
        }
        test.succeed();
    }

    /** 口袋只开十八格，客人身上纯散铜钱最多 1152 文；1800 文得搭一贯。 */
    @GameTest
    public void looseCopperIsMeldedWhenItWillNotFit(GameTestHelper test) {
        melds(test, 800, copper(800));
        melds(test, POCKETFUL, copper(POCKETFUL));
        var string = new ArrayList<>(List.of(copper(800)));
        string.add(stack(STRING, 1));
        melds(test, 1_800, string.toArray(ItemStack[]::new));
        test.succeed();
    }

    private static void melds(GameTestHelper test, int price, ItemStack... purse) {
        try (var f = new MerchantFixture(test)) {
            f.carry(purse);
            f.open(shelf(2, MobInventory.SIZE));
            sell(test, f, price);
            // 匣里原有的散铜钱留着好找零，只并收进来的。
            test.assertTrue(count(f.till(), CASH) == 2 * FULL + price % 100 && count(f.till(), STRING) == price / 1_000
                    && count(f.till(), FRAGMENT) == price % 1_000 / 100, price + " 文并得不对：" + f.till().contents());
        }
    }

    /** 不经口袋、直接算账：三十六格全是散铜钱也并得进去，前后文数相等。 */
    @GameTest
    public void anyPileOfLooseCopperIsMeldedWithoutLoss(GameTestHelper test) {
        for (int price : new int[] {1_800, 2_299}) {
            var payer = padded(36, copper(price));
            var payee = padded(MobInventory.SIZE, shelf(2, MobInventory.SIZE));
            var plan = PaymentPlanner.melding(new SettlementPlan.Wallets(payer, payee), CurrencyMod.catalog().currency(COPPER),
                    new ItemStack(Items.BOOK)).plan(price);
            test.assertTrue(money(plan.payer()) == 0 && money(plan.payee()) == money(payee) + price
                            && SettlementPlan.count(plan.payee(), CASH) == 2 * FULL + price % 100,
                    price + " 文全铜钱算得不对：" + plan.payee());
        }
        test.succeed();
    }

    private static List<ItemStack> padded(int size, ItemStack... stacks) {
        var slots = new ArrayList<>(List.of(stacks));
        while (slots.size() < size) {
            slots.add(ItemStack.EMPTY);
        }
        return slots;
    }

    @GameTest
    public void oldCopperIsMeldedOnlyWhenThatIsTheLastRoom(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            f.carry(copper(800));
            // 除了两格旧铜钱，别的格子都压着货。
            f.open(shelf(2, 0));
            sell(test, f, 800);
            test.assertTrue(count(f.till(), CASH) == 28 && count(f.till(), FRAGMENT) == 9,
                    "旧铜钱没有一起并：" + f.till().contents());
        }
        test.succeed();
    }

    @GameTest
    public void bagFullOfGoodsStillRefusesAndNothingMoves(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            f.carry(copper(800));
            f.open(shelf(0, 0));
            var purse = f.purse().contents();
            var stock = f.till().contents();
            reject(test, TradeRejected.Reason.SPACE, () -> f.currency.quote(f.purse(), f.till(),
                    new Price(COPPER, 800), new ItemStack(Items.BOOK)));
            MerchantFixture.unchanged(test, purse, f.purse());
            MerchantFixture.unchanged(test, stock, f.till());
        }
        test.succeed();
    }

    /** 收不下时说得出是谁的背囊满了，买和卖两个方向都要说对。 */
    @GameTest
    public void refusalNamesWhoseBagIsFull(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            var dirt = new ItemStack(Items.DIRT, FULL);
            f.carry(copper(800));
            f.open(shelf(0, 0));
            full(test, TradeRejected.Full.PAYEE, () -> f.currency.quote(f.purse(), f.till(),
                    new Price(COPPER, 800), new ItemStack(Items.BOOK)));
            // 客人整叠铜钱只付一部分，别的格子全占着：货没处放。
            f.carry(padded(MobInventory.SIZE, stack(CASH, FULL)).stream()
                    .map(slot -> slot.isEmpty() ? dirt.copy() : slot).toArray(ItemStack[]::new));
            f.open(shelf(1, MobInventory.SIZE));
            full(test, TradeRejected.Full.PAYER, () -> f.currency.quote(f.purse(), f.till(),
                    new Price(COPPER, 10), new ItemStack(Items.BOOK)));
            // 反过来由掌柜付钱收货：掌柜的格子占满，又没有一格腾得出来。
            f.carry(new ItemStack(Items.STICK));
            f.open(shelf(2, 0));
            full(test, TradeRejected.Full.PAYER, () -> f.currency.quote(f.till(), f.purse(),
                    new Price(COPPER, 10), new ItemStack(Items.STICK)));
        }
        test.succeed();
    }

    private static void full(GameTestHelper test, TradeRejected.Full expected, Runnable quote) {
        try {
            quote.run();
        } catch (TradeRejected rejected) {
            test.assertTrue(rejected.reason() == TradeRejected.Reason.SPACE && rejected.full() == expected,
                    "该说 " + expected + "，说成 " + rejected.reason() + "/" + rejected.full());
            return;
        }
        throw new AssertionError("该拒绝的成交了：" + expected);
    }

    @GameTest
    public void markedCoinsAreNeverMelded(GameTestHelper test) {
        try (var f = new MerchantFixture(test)) {
            var marked = stack(CASH, 10);
            marked.set(DataComponents.CUSTOM_NAME, Component.literal("铺记"));
            var coins = new ArrayList<>(List.of(copper(790)));
            coins.add(marked.copy());
            f.carry(coins.toArray(ItemStack[]::new));
            f.open(shelf(2, MobInventory.SIZE));
            sell(test, f, 800);
            test.assertTrue(f.till().contents().stream().anyMatch(stack -> ItemStack.matches(stack, marked)),
                    "带铺记的铜钱被并掉了：" + f.till().contents());
        }
        test.succeed();
    }

    /** 五样货各一叠、{@code copper} 格满叠旧铜钱，其余格子留 {@code free} 格空，再多的压上土块。 */
    private static ItemStack[] shelf(int copper, int free) {
        var slots = new ArrayList<ItemStack>();
        GOODS.forEach(item -> slots.add(new ItemStack(item, 2)));
        for (int i = 0; i < copper; i++) {
            slots.add(stack(CASH, FULL));
        }
        while (slots.size() < MobInventory.SIZE - free) {
            slots.add(new ItemStack(Items.DIRT, FULL));
        }
        return slots.toArray(ItemStack[]::new);
    }

    private static void sell(GameTestHelper test, MerchantFixture f, int price) {
        long before = money(f.purse()) + money(f.till());
        long purse = money(f.purse());
        var quote = f.currency.quote(f.purse(), f.till(), new Price(COPPER, price), new ItemStack(Items.BOOK));
        f.currency.settle(UUID.randomUUID(), quote);
        test.assertTrue(money(f.purse()) == purse - price, "客人付的不是 " + price + " 文");
        test.assertTrue(money(f.purse()) + money(f.till()) == before, "收付前后总文数不等");
        test.assertTrue(f.purse().contents().stream().anyMatch(stack -> stack.is(Items.BOOK)), "货没交到手");
    }

    private static long money(CurrencyAccount account) {
        return money(account.contents());
    }

    private static long money(List<ItemStack> slots) {
        long total = 0;
        for (var id : List.of(CASH, STRING, FRAGMENT, SYCEE)) {
            total += CurrencyMod.catalog().denomination(id).value() * SettlementPlan.count(slots, id);
        }
        return total;
    }

    private static ItemStack[] copper(int count) {
        var stacks = new ArrayList<ItemStack>();
        for (int left = count; left > 0; left -= FULL) {
            stacks.add(stack(CASH, Math.min(left, FULL)));
        }
        return stacks.toArray(ItemStack[]::new);
    }
}
