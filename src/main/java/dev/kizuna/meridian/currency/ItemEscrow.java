package dev.kizuna.meridian.currency;

import com.google.gson.JsonArray;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.GsonHelper;
import net.minecraft.world.item.ItemStack;

/**
 * 案级实物托管：按案号开一只钱匣，存入的是带完整组件的原栈，领取时整匣原样交还。
 * 存入、领取都以调用方给的稳定操作号去重；重试返回原回执，不会多存或多发。
 */
public final class ItemEscrow {
    static final int SLOTS = 9;
    private final CurrencyService service;

    ItemEscrow(CurrencyService service, MinecraftServer server) {
        CurrencyService.requireThread(server);
        this.service = service;
    }

    /** 把指定的几栈原物从付出方移进托管匣；有一栈对不上件数或组件就整笔拒收。 */
    public CurrencyService.Receipt deposit(UUID operation, CurrencyAccount from, UUID escrow, List<ItemStack> goods) {
        if (goods.isEmpty() || goods.size() > SLOTS || goods.stream().anyMatch(ItemStack::isEmpty)) {
            throw new IllegalArgumentException("托管货物须为 1–" + SLOTS + " 栈非空实物");
        }
        var stored = goods.stream().map(ItemStack::copy).toList();
        var order = new CurrencyService.Order("item_escrow_deposit", escrow.toString(), "", stored.size(),
                describe(stored));
        var existing = service.receipt(operation);
        if (existing.isPresent()) {
            // 重试只认同一笔：付出方、托管匣和货物都对得上才返回原回执，否则是操作号撞了别的意图。
            var parties = new CurrencyService.Parties(from.id(), till(escrow).id());
            requireSame(existing.get(), parties, order);
            return existing.get();
        }
        var quote = service.transfer(from, till(escrow), slots -> {
            var taken = new ArrayList<ItemStack>();
            for (var stack : stored) {
                taken.addAll(SettlementPlan.takeExact(slots.payer(), stack));
            }
            SettlementPlan.insert(slots.payee(), taken);
            return order;
        });
        return service.settle(operation, quote);
    }

    /** 整匣交给领取方；放不下就拒收（SPACE），托管匣原样保留，可换个时候用同一操作号再领。 */
    public CurrencyService.Receipt claim(UUID operation, UUID escrow, CurrencyAccount to) {
        var existing = service.receipt(operation);
        if (existing.isPresent()) {
            // 领完后匣已空，货物无从重算；核对种类、托管匣和领取方，对不上就是操作号撞了别的意图。
            var receipt = existing.get();
            var parties = new CurrencyService.Parties(till(escrow).id(), to.id());
            var order = receipt.order();
            if (!order.kind().equals("item_escrow_claim") || !order.source().equals(escrow.toString())
                    || !receipt.parties().equals(parties)) {
                throw new TradeRejected(TradeRejected.Reason.OPERATION_CONFLICT);
            }
            return receipt;
        }
        var held = contents(escrow);
        if (held.isEmpty()) {
            throw new TradeRejected(TradeRejected.Reason.GOODS);
        }
        var order = new CurrencyService.Order("item_escrow_claim", escrow.toString(), "", held.size(),
                describe(held));
        var quote = service.transfer(till(escrow), to, slots -> {
            var goods = slots.payer().stream().filter(stack -> !stack.isEmpty()).map(ItemStack::copy).toList();
            SettlementPlan.insert(slots.payee(), goods);
            Collections.fill(slots.payer(), ItemStack.EMPTY);
            return order;
        });
        return service.settle(operation, quote);
    }

    /** 预置奖货：只在这只匣第一次打开时放进去，之后再调用只读原库存，不会重复造货。 */
    public void stock(UUID escrow, List<ItemStack> goods) {
        if (goods.size() > SLOTS) {
            throw new IllegalArgumentException("预置货物超过 " + SLOTS + " 栈");
        }
        var opening = new ArrayList<ItemStack>(Collections.nCopies(SLOTS, ItemStack.EMPTY));
        for (int slot = 0; slot < goods.size(); slot++) {
            opening.set(slot, goods.get(slot).copy());
        }
        service.openTill(escrow, opening);
    }

    /** 托管匣里现有的实物副本，空格不计。 */
    public List<ItemStack> contents(UUID escrow) {
        return till(escrow).contents().stream().filter(stack -> !stack.isEmpty()).map(ItemStack::copy).toList();
    }

    private CurrencyAccount till(UUID escrow) {
        return service.openTill(escrow, Collections.nCopies(SLOTS, ItemStack.EMPTY));
    }

    private static void requireSame(CurrencyService.Receipt receipt, CurrencyService.Parties parties,
                                    CurrencyService.Order order) {
        if (!receipt.parties().equals(parties) || !receipt.order().equals(order)) {
            throw new TradeRejected(TradeRejected.Reason.OPERATION_CONFLICT);
        }
    }

    private String describe(List<ItemStack> goods) {
        var snapshot = new JsonArray();
        goods.forEach(stack -> snapshot.add(service.snapshot(stack)));
        return GsonHelper.toStableString(snapshot);
    }
}
