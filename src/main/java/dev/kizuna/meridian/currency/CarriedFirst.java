package dev.kizuna.meridian.currency;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Function;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

/**
 * 不用找零就付得清时，先花随身格里的钱，花完再动腰上的钱袋。
 * 只挑各面额付几件；同一种面额先拿哪一堆，由 {@link SettlementPlan#take} 照同样的次序定。
 */
final class CarriedFirst {
    /** 某一处的某种面额；following、step 是排在后面的那些合起来的总值和最大公约数。 */
    private record Row(CurrencyCatalog.Coin coin, int held, long following, long step) {}
    private static final int NODE_LIMIT = 512;
    private static final int DELIVERY_LIMIT = 4;
    private final List<Row> rows;
    private final int[] counts;
    private final Function<List<CurrencyCatalog.Bundle>, SettlementPlan> deliver;
    private int nodesLeft = NODE_LIMIT;
    private int deliveriesLeft = DELIVERY_LIMIT;

    private CarriedFirst(List<Row> rows, Function<List<CurrencyCatalog.Bundle>, SettlementPlan> deliver) {
        this.rows = rows;
        this.counts = new int[rows.size()];
        this.deliver = deliver;
    }

    /** coins 从大面额到小面额。钱袋里没钱、凑不出整数或放不下时返回 null，照原来的办法算。 */
    static SettlementPlan pay(SettlementPlan.Wallets wallets, List<CurrencyCatalog.Coin> coins, long price,
                              Function<List<CurrencyCatalog.Bundle>, SettlementPlan> deliver) {
        var slots = wallets.payer();
        int purse = PurseSlots.purseStart(slots);
        var rows = new ArrayList<Row>();
        // 从后往前排：钱袋在后，小面额在后。
        addRows(rows, slots.subList(purse, slots.size()), coins);
        if (rows.isEmpty()) {
            return null;
        }
        addRows(rows, slots.subList(0, purse), coins);
        var search = new CarriedFirst(rows.reversed(), deliver);
        return search.next(0, price);
    }

    private static void addRows(List<Row> rows, List<ItemStack> slots, List<CurrencyCatalog.Coin> coins) {
        for (var coin : coins.reversed()) {
            int held = SettlementPlan.count(slots, coin.item());
            if (held == 0) {
                continue;
            }
            long following = 0;
            long step = 0;
            if (!rows.isEmpty()) {
                var after = rows.getLast();
                following = Math.addExact(after.following(), Math.multiplyExact(after.coin().value(), after.held()));
                step = divisor(after.coin().value(), after.step());
            }
            rows.add(new Row(coin, held, following, step));
        }
    }

    private static long divisor(long first, long second) {
        return second == 0 ? first : divisor(second, first % second);
    }

    private SettlementPlan next(int index, long remaining) {
        if (index == rows.size()) {
            return remaining == 0 ? tryDelivery() : null;
        }
        var row = rows.get(index);
        long value = row.coin().value();
        long high = Math.min(row.held(), remaining / value);
        for (long count = high; count >= 0; count--) {
            long left = remaining - count * value;
            if (left > row.following() || nodesLeft <= 0 || deliveriesLeft <= 0) {
                return null;
            }
            // 后面的面额凑不出这个零头，不必往下试。
            if (row.step() == 0 ? left != 0 : left % row.step() != 0) {
                continue;
            }
            nodesLeft--;
            counts[index] = Math.toIntExact(count);
            var plan = next(index + 1, left);
            if (plan != null) {
                return plan;
            }
        }
        return null;
    }

    private SettlementPlan tryDelivery() {
        deliveriesLeft--;
        var debit = new LinkedHashMap<Identifier, Integer>();
        for (int index = 0; index < counts.length; index++) {
            if (counts[index] > 0) {
                debit.merge(rows.get(index).coin().item(), counts[index], Math::addExact);
            }
        }
        try {
            return deliver.apply(debit.entrySet().stream()
                    .map(entry -> new CurrencyCatalog.Bundle(entry.getKey(), entry.getValue())).toList());
        } catch (TradeRejected noSpace) {
            return null;
        }
    }
}
