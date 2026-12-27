package dev.kizuna.meridian.currency;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.GsonHelper;
import net.minecraft.world.item.ItemStack;
import org.slf4j.LoggerFactory;

/** 每份物品的组件和件数都来自服务端数据包。公开的物品栈是副本。 */
public final class MerchantOffers {
    public enum Page { BUY, SELL }

    private static final String DEFAULT_COUNT_FORMAT = "trade.meridian_currency.stock.items";

    public record Row(Identifier id, ItemStack goods, Price price, int availableLots, String countFormat) {
        public Row(Identifier id, ItemStack goods, Price price, int availableLots) {
            this(id, goods, price, availableLots, DEFAULT_COUNT_FORMAT);
        }

        public Row {
            goods = goods.copy();
        }

        @Override
        public ItemStack goods() {
            return goods.copy();
        }
    }

    /** 宿主当场开的一行：{@code goods} 的件数是一份几件，{@code lots} 是眼下最多做几份（现货、客人手里的数另外算）。 */
    public record Line(Identifier id, Page page, ItemStack goods, Price price, int lots) {
        public Line {
            goods = goods.copy();
            if (goods.isEmpty() || goods.getCount() > goods.getMaxStackSize() || lots < 0) {
                throw new IllegalArgumentException("现开的货行不合法 " + id);
            }
        }

        @Override
        public ItemStack goods() {
            return goods.copy();
        }
    }

    record Offer(Identifier id, ItemStack template, Price price, int target, String countFormat, int cap) {
        Offer(Identifier id, ItemStack template, Price price, int target, String countFormat) {
            this(id, template, price, target, countFormat, Integer.MAX_VALUE);
        }

        int available(Page page, List<ItemStack> till, List<ItemStack> purse) {
            int held = count(till);
            int lot = template.getCount();
            if (page == Page.BUY) {
                return Math.min(cap, held / lot);
            }
            return Math.min(cap, Math.min(Math.max(0, target - held), count(purse)) / lot);
        }

        private int count(List<ItemStack> contents) {
            return contents.stream().filter(stack -> ItemStack.isSameItemSameComponents(stack, template))
                    .mapToInt(ItemStack::getCount).reduce(0, Math::addExact);
        }

        Price total(int lots) {
            return new Price(price.currencyId(), Math.multiplyExact(price.units(), lots));
        }

        boolean same(Offer other) {
            return id.equals(other.id) && price.equals(other.price) && cap == other.cap
                    && ItemStack.matches(template, other.template);
        }
    }

    private static final FileToIdConverter FILES = FileToIdConverter.json("merchant_offers");
    private final List<Offer> buy;
    private final List<Offer> sell;

    private MerchantOffers(List<Offer> buy, List<Offer> sell) {
        this.buy = List.copyOf(buy);
        this.sell = List.copyOf(sell);
    }

    /** 读完一遍的结果：{@code broken} 是写坏的那几份，其中以前读成过的沿用旧的，仍在 {@code catalogs} 里。 */
    record Loaded(Map<Identifier, MerchantOffers> catalogs, Set<Identifier> broken) {}

    /** 一份写坏只影响那一份：记一行错误，有旧的用旧的，没有就当没有这份货单，别的照读。 */
    static Loaded load(MinecraftServer server, ResourceManager resources, Map<Identifier, MerchantOffers> previous) {
        var ops = server.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var catalogs = new HashMap<Identifier, MerchantOffers>();
        var broken = new HashSet<Identifier>();
        for (var entry : FILES.listMatchingResources(resources).entrySet()) {
            var file = entry.getKey();
            var id = FILES.fileToId(file);
            try (var reader = entry.getValue().openAsReader()) {
                var json = GsonHelper.convertToJsonObject(JsonParser.parseReader(reader), "货单");
                catalogs.put(id, parse(ops, json));
            } catch (IOException | RuntimeException invalid) {
                broken.add(id);
                var old = previous.get(id);
                if (old != null) {
                    catalogs.put(id, old);
                }
                LoggerFactory.getLogger("meridian_currency").error("商人货单 {} 写坏了，{}", file,
                        old == null ? "跳过这一份" : "沿用重载前的", invalid);
            }
        }
        return new Loaded(Map.copyOf(catalogs), Set.copyOf(broken));
    }

    static MerchantOffers parse(DynamicOps<JsonElement> ops, JsonObject json) {
        var ids = new HashSet<Identifier>();
        var buy = new ArrayList<Offer>();
        var sell = new ArrayList<Offer>();
        for (var element : GsonHelper.getAsJsonArray(json, "offers")) {
            var row = element.getAsJsonObject();
            var id = Identifier.parse(GsonHelper.getAsString(row, "id"));
            if (!ids.add(id)) {
                throw new IllegalArgumentException("货行 ID 重复 " + id);
            }
            var goods = ItemStack.CODEC.parse(ops, row.get("goods")).getOrThrow(IllegalArgumentException::new);
            int lot = goods.getCount();
            if (goods.isEmpty() || lot <= 0 || lot > goods.getMaxStackSize()
                    || lot != positiveInt(row.getAsJsonObject("goods"), "count", 1)) {
                throw new IllegalArgumentException("每份件数不合法 " + id);
            }
            var price = Price.CODEC.parse(ops, row.get("price")).getOrThrow(IllegalArgumentException::new);
            // 验证最大一栈总价，未知币种及整数溢出在发布目录前拒绝。
            long value = CurrencyMod.catalog().value(price);
            Math.multiplyExact(value, goods.getMaxStackSize() / lot);
            String countFormat = GsonHelper.getAsString(row, "count_format", DEFAULT_COUNT_FORMAT);
            switch (GsonHelper.getAsString(row, "direction")) {
                case "buy" -> buy.add(new Offer(id, goods, price, 0, countFormat));
                case "sell" -> sell.add(new Offer(id, goods, price, positiveInt(row, "target", 0), countFormat));
                default -> throw new IllegalArgumentException("未知买卖方向 " + id);
            }
        }
        return new MerchantOffers(buy, sell);
    }

    /** 宿主当场开的货单。 */
    static MerchantOffers live(List<Line> lines) {
        var ids = new HashSet<Identifier>();
        var buy = new ArrayList<Offer>();
        var sell = new ArrayList<Offer>();
        for (var line : lines) {
            if (!ids.add(line.id())) {
                throw new IllegalArgumentException("货行 ID 重复 " + line.id());
            }
            (line.page() == Page.BUY ? buy : sell).add(new Offer(line.id(), line.goods(), line.price(),
                    Integer.MAX_VALUE, DEFAULT_COUNT_FORMAT, line.lots()));
        }
        return new MerchantOffers(buy, sell);
    }

    /** 两张货单逐行一样：货、价、次序、最多几份都没变。 */
    boolean same(MerchantOffers other) {
        return same(buy, other.buy) && same(sell, other.sell);
    }

    private static boolean same(List<Offer> rows, List<Offer> others) {
        if (rows.size() != others.size()) {
            return false;
        }
        for (int index = 0; index < rows.size(); index++) {
            if (!rows.get(index).same(others.get(index))) {
                return false;
            }
        }
        return true;
    }

    private static int positiveInt(JsonObject row, String key, int defaultValue) {
        if (!row.has(key) && defaultValue > 0) {
            return defaultValue;
        }
        var number = row.getAsJsonPrimitive(key);
        if (number == null || !number.isNumber()) {
            throw new IllegalArgumentException(key + " 须为正整数");
        }
        int value = number.getAsBigDecimal().intValueExact();
        if (value <= 0) {
            throw new IllegalArgumentException(key + " 须为正整数");
        }
        return value;
    }

    List<Offer> page(Page page) {
        return switch (page) {
            case BUY -> buy;
            case SELL -> sell;
        };
    }

    List<Row> rows(Page page, List<ItemStack> stock, List<ItemStack> purse) {
        return page(page).stream().map(offer -> new Row(offer.id(), offer.template(), offer.price(),
                offer.available(page, stock, purse), offer.countFormat())).toList();
    }
}
