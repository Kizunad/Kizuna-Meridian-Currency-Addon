package dev.kizuna.meridian.currency;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.world.item.ItemStack;

/** 每种面额的净件数为正表示付款，为负表示用钱匣现有的实物找零。 */
final class PaymentPlanner {
    private record Stock(CurrencyCatalog.Coin coin, int payment, int refund) {}
    // 报价在主线程上跑。背囊和钱匣都满时，几乎每个组合都要试放一遍才被判收不下，
    // 穷举下去一次报价能卡几秒；所以每次报价的搜索结点和试放次数都有上限，用完就按已知结果收手。
    static final int NODE_LIMIT = 2048;
    static final int DELIVERY_LIMIT = 32;
    /** 额度里留出这一份，前面没找全时照「少找零」的次序再找一遍。 */
    private static final int NODE_RESERVE = NODE_LIMIT / 4;
    private static final int DELIVERY_RESERVE = DELIVERY_LIMIT / 4;
    private int nodesLeft = NODE_LIMIT - NODE_RESERVE;
    private int deliveriesLeft = DELIVERY_LIMIT - DELIVERY_RESERVE;
    /** 找零先给大面额。 */
    private boolean largeChange = true;
    private final SettlementPlan.Wallets wallets;
    private final ItemStack goods;
    private final boolean meld;
    private final List<Stock> stock;
    private final long[] maximum;
    private final long[] change;
    private final int[] counts;
    private TradeRejected.Reason refusal = TradeRejected.Reason.CHANGE;

    PaymentPlanner(SettlementPlan.Wallets wallets, CurrencyCatalog.Currency currency, ItemStack goods) {
        this(wallets, currency, goods, false /* meld */);
    }

    /** 收款方按目录拆兑把小钱并成大面额再入袋，总文数不变。 */
    static PaymentPlanner melding(SettlementPlan.Wallets wallets, CurrencyCatalog.Currency currency, ItemStack goods) {
        return new PaymentPlanner(wallets, currency, goods, true /* meld */);
    }

    private PaymentPlanner(SettlementPlan.Wallets wallets, CurrencyCatalog.Currency currency, ItemStack goods,
                           boolean meld) {
        this.meld = meld;
        this.wallets = wallets;
        this.goods = goods;
        this.stock = new ArrayList<>();
        for (var coin : CurrencyMod.catalog().denominations()) {
            if (coin.currency().group().equals(currency.group())) {
                addStock(coin);
            }
        }
        stock.sort(Comparator.comparingLong((Stock row) -> row.coin().value()).reversed());
        int size = stock.size();
        counts = new int[size];
        maximum = new long[size + 1];
        change = new long[size + 1];
        for (int i = size - 1; i >= 0; i--) {
            var row = stock.get(i);
            long value = row.coin().value();
            maximum[i] = Math.addExact(maximum[i + 1], Math.multiplyExact(value, row.payment()));
            change[i] = Math.addExact(change[i + 1], Math.multiplyExact(value, row.refund()));
        }
    }

    private void addStock(CurrencyCatalog.Coin coin) {
        int payment = SettlementPlan.count(wallets.payer(), coin.item());
        int refund = SettlementPlan.count(wallets.payee(), coin.item());
        if (!goods.isEmpty() && goods.is(net.minecraft.core.registries.BuiltInRegistries.ITEM
                .getOptional(coin.item()).orElseThrow())) {
            refund -= goods.getCount();
        }
        if (payment > 0 || refund > 0) {
            stock.add(new Stock(coin, payment, Math.max(0, refund)));
        }
    }

    SettlementPlan plan(long price) {
        if (maximum[0] < price) {
            throw new TradeRejected(TradeRejected.Reason.FUNDS);
        }
        var carried = carriedFirst(price);
        if (carried != null) {
            return carried;
        }
        // 先找刚好付清的组合；受格位或面额约束时再用双方库存求解。
        var exact = search(0, price, 0);
        if (exact != null) {
            return exact;
        }
        var best = search(0, price, change[0]);
        if (best == null) {
            best = exhausted() ? plainChange(price) : null;
            if (best == null) {
                throw new TradeRejected(refusal);
            }
            return best;
        }
        // 有零钱可找时选实物找零总值最小的一组，避免拿走多余的大锭再等额退钱。
        long low = 1;
        long high = refundValue(best) - 1;
        while (low <= high && !exhausted()) {
            long limit = low + ((high - low) >>> 1);
            var candidate = search(0, price, limit);
            if (candidate == null) {
                low = limit + 1;
            } else {
                best = candidate;
                high = refundValue(candidate) - 1;
            }
        }
        if (exhausted()) {
            // 额度用完了，best 可能是多掏小钱换回大钱的那种绕法；再照不绕的次序找一遍，谁找零少用谁。
            var plain = plainChange(price);
            if (plain != null && refundValue(plain) < refundValue(best)) {
                return plain;
            }
        }
        return best;
    }

    /** 动用留出的额度，每种面额都先试多付、少找，头一个找到的就不绕。 */
    private SettlementPlan plainChange(long price) {
        nodesLeft += NODE_RESERVE;
        deliveriesLeft += DELIVERY_RESERVE;
        largeChange = false;
        return search(0, price, change[0]);
    }

    private SettlementPlan carriedFirst(long price) {
        return CarriedFirst.pay(wallets, stock.stream().map(Stock::coin).toList(), price,
                debit -> SettlementPlan.transfer(wallets, debit, List.of(), goods, meld));
    }

    /** 只找刚好付清的组合，不动收款方的钱。 */
    SettlementPlan exact(long price) {
        var carried = carriedFirst(price);
        if (carried != null) {
            return carried;
        }
        var plan = search(0, price, 0);
        if (plan == null) {
            throw new TradeRejected(refusal);
        }
        return plan;
    }

    /** 只剩 nodes 个结点可用，核额度用完时的退路。 */
    PaymentPlanner starved(int nodes) {
        nodesLeft = nodes;
        return this;
    }

    int nodesUsed() {
        return (largeChange ? NODE_LIMIT - NODE_RESERVE : NODE_LIMIT) - nodesLeft;
    }

    int deliveriesUsed() {
        return (largeChange ? DELIVERY_LIMIT - DELIVERY_RESERVE : DELIVERY_LIMIT) - deliveriesLeft;
    }

    private boolean exhausted() {
        return nodesLeft <= 0 || deliveriesLeft <= 0;
    }

    private long refundValue(SettlementPlan plan) {
        long sum = 0;
        for (var bundle : plan.change()) {
            long value = CurrencyMod.catalog().denomination(bundle.item()).value();
            sum = Math.addExact(sum, Math.multiplyExact(value, bundle.count()));
        }
        return sum;
    }

    private SettlementPlan search(int index, long remaining, long budget) {
        if (exhausted()) {
            return null;
        }
        nodesLeft--;
        long capacity = Math.min(budget, change[index]);
        if (remaining > maximum[index] || remaining < -capacity) {
            return null;
        }
        if (index == stock.size()) {
            return tryDelivery();
        }
        var row = stock.get(index);
        long value = row.coin().value();
        long available = -Math.min(row.refund(), budget / value);
        long followingChange = Math.min(change[index + 1], budget);
        // 界限夹在可用件数内，避免对价格逐文建表或从一端盲目穷举。
        long low = Math.max(available, Math.ceilDiv(saturatedSubtract(remaining, maximum[index + 1]), value));
        long high = Math.min(row.payment(), Math.floorDiv(saturatedSubtract(remaining, -followingChange), value));
        // 付款从多到少试；找零先给大面额，钱匣有几块给几块，客人少占格子。
        long paying = largeChange ? Math.max(0, high - Math.max(low, 1) + 1) : high - low + 1;
        for (long step = 0; step <= high - low; step++) {
            long count = step < paying ? high - step : low + step - paying;
            counts[index] = Math.toIntExact(count);
            long transfer = value * count;
            long remainingBudget = budget + Math.min(0, transfer);
            var result = search(index + 1, remaining - transfer, remainingBudget);
            if (result != null) {
                return result;
            }
        }
        return null;
    }

    private static long saturatedSubtract(long first, long second) {
        // 单侧库存总值已精确校验，两侧一起估界时才可能超出 long。
        if (second < 0 && first > Long.MAX_VALUE + second) {
            return Long.MAX_VALUE;
        }
        if (second > 0 && first < Long.MIN_VALUE + second) {
            return Long.MIN_VALUE;
        }
        return first - second;
    }

    private SettlementPlan tryDelivery() {
        deliveriesLeft--;
        var debit = new ArrayList<CurrencyCatalog.Bundle>();
        var changeDue = new ArrayList<CurrencyCatalog.Bundle>();
        for (int index = 0; index < counts.length; index++) {
            int count = counts[index];
            var id = stock.get(index).coin().item();
            if (count > 0) {
                debit.add(new CurrencyCatalog.Bundle(id, count));
            } else if (count < 0) {
                changeDue.add(new CurrencyCatalog.Bundle(id, -count));
            }
        }
        try {
            return SettlementPlan.transfer(wallets, debit, changeDue, goods, meld);
        } catch (TradeRejected rejected) {
            refusal = rejected.reason();
            return null;
        }
    }
}
