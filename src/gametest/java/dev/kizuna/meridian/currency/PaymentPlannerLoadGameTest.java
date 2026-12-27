package dev.kizuna.meridian.currency;

import static dev.kizuna.meridian.currency.CurrencyGameTest.*;

import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

/** 待核：背囊满、钱多时一次报价要穷举多少组合、花多少时间。 */
public final class PaymentPlannerLoadGameTest {
    private static final int PLAYER_SLOTS = 36;
    private static final int TILL_SLOTS = 18;
    // 墙钟只防「一次报价卡几秒」这种回归：共用机器忙时单次报价实测 17–65 ms 不等，
    // 所以一 tick 内的保证改由下面数搜索结点和试放次数来核，这里只留五个 tick 的余量。
    private static final long STALL_MILLIS = 250;
    private static final int[] PRICES = {37_777, 9_999, 123_456};

    @GameTest
    public void fullPursesQuoteWithinOneTick(GameTestHelper test) {
        var service = service(test);
        // 付钱方：四种面额各占若干满格，36 格全满。
        var payer = till(service, fill(PLAYER_SLOTS, 8, 8, 10, 10));
        // 收钱方：18 格全是满堆的钱，收不下任何一件，每个候选组合都会被试放判 SPACE。
        var payee = till(service, fill(TILL_SLOTS, 4, 4, 5, 5));
        var wallets = new SettlementPlan.Wallets(payer.contents(), payee.contents());
        var currency = CurrencyMod.catalog().currency(COPPER);
        for (int price : PRICES) {
            var planner = new PaymentPlanner(wallets, currency, ItemStack.EMPTY);
            try {
                planner.plan(CurrencyMod.catalog().value(new Price(COPPER, price)));
            } catch (TradeRejected expected) {
                // 收不下，拒绝是对的；这里只数做了多少功。
            }
            System.out.println("PAYMENT_PLANNER_WORK price=" + price + " nodes=" + planner.nodesUsed()
                    + " deliveries=" + planner.deliveriesUsed());
            test.assertTrue(planner.nodesUsed() <= PaymentPlanner.NODE_LIMIT, "报价搜索结点超出上限");
            test.assertTrue(planner.deliveriesUsed() <= PaymentPlanner.DELIVERY_LIMIT, "报价试放次数超出上限");
        }
        long worst = 0;
        for (int price : PRICES) {
            long start = System.nanoTime();
            try {
                service.quote(payer, payee, new Price(COPPER, price));
            } catch (TradeRejected expected) {
                // 收不下，拒绝是对的；这里只量耗时。
            }
            long millis = (System.nanoTime() - start) / 1_000_000;
            System.out.println("PAYMENT_PLANNER_MS price=" + price + " ms=" + millis);
            worst = Math.max(worst, millis);
        }
        test.assertTrue(worst < STALL_MILLIS, "背囊满时单次报价耗时 " + worst + " ms，报价卡住了");
        test.succeed();
    }

    /** 额度在哪一步用完都一样：付三块碎银找五十文，不让客人多掏碎银换回一锭。 */
    @GameTest
    public void runningOutOfSearchNeverSwapsSmallMoneyForLarge(GameTestHelper test) {
        var wallets = new SettlementPlan.Wallets(List.of(stack(FRAGMENT, 15), ItemStack.EMPTY, ItemStack.EMPTY),
                List.of(stack(SYCEE, 1), stack(CASH, 64), stack(CASH, 36), ItemStack.EMPTY));
        var currency = CurrencyMod.catalog().currency(COPPER);
        for (int nodes = 0; nodes <= 100; nodes++) {
            var plan = new PaymentPlanner(wallets, currency, ItemStack.EMPTY).starved(nodes).plan(250);
            test.assertTrue(plan.debit().equals(List.of(new CurrencyCatalog.Bundle(FRAGMENT, 3)))
                    && plan.change().equals(List.of(new CurrencyCatalog.Bundle(CASH, 50))),
                    "剩 " + nodes + " 个结点时绕了：付 " + plan.debit() + "，找 " + plan.change());
        }
        test.succeed();
    }

    private static ItemStack[] fill(int slots, int sycee, int strings, int fragments, int cash) {
        var stacks = new ArrayList<ItemStack>();
        add(stacks, SYCEE, 16, sycee);
        add(stacks, STRING, 16, strings);
        add(stacks, FRAGMENT, 64, fragments);
        add(stacks, CASH, 64, cash);
        while (stacks.size() < slots) {
            stacks.add(stack(CASH, 64));
        }
        return stacks.subList(0, slots).toArray(ItemStack[]::new);
    }

    private static void add(List<ItemStack> stacks, Identifier id, int size, int copies) {
        for (int copy = 0; copy < copies; copy++) {
            stacks.add(stack(id, size));
        }
    }
}
