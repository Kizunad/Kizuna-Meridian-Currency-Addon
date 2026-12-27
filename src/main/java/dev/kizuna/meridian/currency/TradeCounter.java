package dev.kizuna.meridian.currency;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;

public final class TradeCounter {
    private static final Identifier BULLION = Identifier.parse("meridian_currency:bullion");
    private static final Identifier INGOT = Identifier.parse("meridian_currency:silver_sycee");
    private static final int REFRESH_TICKS = 10;
    /** 每个刷新周期内每位玩家即时处理的选货包数；超出的只留最后一包，到下个周期再报价。 */
    static final int PICK_BUDGET = 6;
    // Entity 按实体编号判等，重生的新玩家对象沿用旧编号，所以以玩家对象为键也能在重生后查到并清掉旧记录。
    private static final Map<ServerPlayer, Watching> WATCHERS = new HashMap<>();
    private static final Map<UUID, Picks> PICKS = new HashMap<>();
    private record Watching(UUID session, MerchantService.View view) {}

    private static final class Picks {
        long window = -1;
        int used;
        ServerPlayer player;
        TradeWire.Pick deferred;
    }

    private TradeCounter() {}

    static void register() {
        var incoming = PayloadTypeRegistry.serverboundPlay();
        incoming.register(TradeWire.Pick.TYPE, TradeWire.Pick.CODEC);
        incoming.register(TradeWire.Accept.TYPE, TradeWire.Accept.CODEC);
        incoming.register(TradeWire.Close.TYPE, TradeWire.Close.CODEC);
        incoming.register(TradeWire.Serve.TYPE, TradeWire.Serve.CODEC);
        incoming.register(TradeWire.Haggle.TYPE, TradeWire.Haggle.CODEC);
        var outgoing = PayloadTypeRegistry.clientboundPlay();
        outgoing.register(TradeWire.Open.TYPE, TradeWire.Open.CODEC);
        outgoing.register(TradeWire.Reply.TYPE, TradeWire.Reply.CODEC);
        outgoing.register(TradeWire.Close.TYPE, TradeWire.Close.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(TradeWire.Pick.TYPE, (p, ctx) -> receivePick(ctx.player(), p));
        ServerPlayNetworking.registerGlobalReceiver(TradeWire.Accept.TYPE, (p, ctx) -> accept(ctx.player(), p));
        ServerPlayNetworking.registerGlobalReceiver(TradeWire.Close.TYPE, (p, ctx) -> close(ctx.player(), p.session()));
        ServerPlayNetworking.registerGlobalReceiver(TradeWire.Serve.TYPE, (p, ctx) -> serve(ctx.player(), p));
        ServerPlayNetworking.registerGlobalReceiver(TradeWire.Haggle.TYPE, (p, ctx) -> haggle(ctx.player(), p));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            WATCHERS.remove(handler.player);
            PICKS.remove(handler.player.getUUID());
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            WATCHERS.keySet().removeIf(player -> player.level().getServer() == server);
            PICKS.values().removeIf(picks -> picks.player.level().getServer() == server);
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % REFRESH_TICKS == 0) {
                drainDeferred(server);
                for (var player : server.getPlayerList().getPlayers()) {
                    refresh(player);
                }
            }
        });
    }

    /** 选货包入口：按玩家限频，超出预算的只保留最新一包，避免改过的客户端刷包拖慢主线程。 */
    static void receivePick(ServerPlayer player, TradeWire.Pick pick) {
        long window = player.level().getServer().getTickCount() / REFRESH_TICKS;
        var picks = PICKS.computeIfAbsent(player.getUUID(), id -> new Picks());
        if (picks.window != window) {
            picks.window = window;
            picks.used = 0;
        }
        picks.player = player;
        if (picks.used < PICK_BUDGET) {
            picks.used++;
            picks.deferred = null;
            pick(player, pick);
        } else {
            picks.deferred = pick;
        }
    }

    private static void drainDeferred(MinecraftServer server) {
        long window = server.getTickCount() / REFRESH_TICKS;
        for (var entry : List.copyOf(PICKS.entrySet())) {
            var picks = entry.getValue();
            var pick = picks.deferred;
            if (pick == null) {
                continue;
            }
            picks.deferred = null;
            // 重生或下线后的旧对象不再代它报价。
            if (server.getPlayerList().getPlayer(entry.getKey()) != picks.player) {
                continue;
            }
            picks.window = window;
            picks.used = 1;
            pick(picks.player, pick);
        }
    }

    /** 测试用：这位玩家是否还挂着交易窗口的刷新记录。 */
    static boolean watching(UUID player) {
        return WATCHERS.keySet().stream().anyMatch(watcher -> watcher.getUUID().equals(player));
    }

    /** 内容宿主完成交互准入后打开窗口。摊位身份和初始实物沿用交易服务。 */
    public static void open(ServerPlayer player, Stall stall, Component greeting) {
        if (!merchants(player).listed(stall)) {
            // 货单写坏了或没装：客人只看到今天没货，宿主那边照常往下走。
            player.sendSystemMessage(label("no_offers"));
            return;
        }
        var view = merchants(player).open(player, stall);
        var session = view.session();
        WATCHERS.put(player, new Watching(session, view));
        var buttons = stall.counter().services().stream()
                .map(service -> new TradeWire.Button(service.id(), service.label())).toList();
        var packet = new TradeWire.Open(session, stall.actor().getDisplayName(), greeting, stock(view, stall.counter()), buttons);
        ServerPlayNetworking.send(player, packet);
    }

    /** 这位客人是不是正开着这个演员的交易窗口。 */
    public static boolean trading(ServerPlayer player, Mob actor) {
        return merchants(player).trading(player).filter(stall -> stall.actor() == actor).isPresent();
    }

    /** 宿主主动收摊：正开着这个演员的窗口就关掉，别人的不动。 */
    public static void dismiss(ServerPlayer player, Mob actor) {
        var watching = WATCHERS.get(player);
        if (watching != null && trading(player, actor)) {
            close(player, watching.session());
            ServerPlayNetworking.send(player, new TradeWire.Close(watching.session()));
        }
    }

    /** 点了窗口上方的按钮：先收窗，再交给宿主。 */
    static void serve(ServerPlayer player, TradeWire.Serve request) {
        Optional<Stall.Service> chosen;
        try {
            chosen = merchants(player).stall(player, request.session()).counter().services().stream()
                    .filter(service -> service.id().equals(request.service())).findFirst();
        } catch (TradeRejected closed) {
            chosen = Optional.empty();
        }
        close(player, request.session());
        ServerPlayNetworking.send(player, new TradeWire.Close(request.session()));
        chosen.ifPresent(service -> service.action().accept(player));
    }

    private static void close(ServerPlayer player, UUID session) {
        var watching = WATCHERS.get(player);
        if (watching != null && watching.session().equals(session)) {
            WATCHERS.remove(player);
            merchants(player).close(player, session);
        }
    }

    private static void pick(ServerPlayer player, TradeWire.Pick pick) {
        var session = pick.session();
        var selection = pick.selection();
        var goods = picked(player, session, selection);
        boolean selling = selection.page() == MerchantOffers.Page.SELL;
        // 客人在买货那页点到的这样货，掌柜说句什么；付不起、卖完了照样说。
        var remark = selling ? Optional.<Component>empty()
                : goods.flatMap(ware -> counter(player).flatMap(counter -> counter.remark().apply(ware)));
        var buying = selling ? counter(player).flatMap(Stall.Counter::buying) : Optional.<Stall.Buying>empty();
        try {
            var quote = merchants(player).select(player, session, selection);
            var movement = quote.money();
            var bill = new TradeWire.Bill(quote.ticket().branch(), price(quote.price()),
                    coins(movement.debit()), coins(movement.change()));
            var note = buying.flatMap(rule -> goods.flatMap(rule::note)).orElse(Component.empty());
            reply(player, session, selection.sequence(), note, Optional.of(bill), remark);
        } catch (TradeRejected rejected) {
            var own = buying.flatMap(rule -> goods.flatMap(ware -> switch (rejected.reason()) {
                case FUNDS -> rule.noFunds(ware);
                case GOODS -> rule.declines(ware);
                default -> Optional.empty();
            }));
            reply(player, session, selection.sequence(),
                    own.orElseGet(() -> notice(player, rejected, selection.page())), Optional.empty(), remark);
        }
    }

    /** 客人点到的是哪样东西；货单已经换过、行号对不上就为空。 */
    private static Optional<ItemStack> picked(ServerPlayer player, UUID session, MerchantService.Selection selection) {
        try {
            var view = merchants(player).view(player, session);
            var rows = selection.page() == MerchantOffers.Page.BUY ? view.stock().buy() : view.stock().sell();
            int index = selection.index();
            if (view.version() != selection.version() || index < 0 || index >= rows.size()) {
                return Optional.empty();
            }
            return Optional.of(rows.get(index).goods());
        } catch (TradeRejected closed) {
            return Optional.empty();
        }
    }

    private static Optional<Stall.Counter> counter(ServerPlayer player) {
        return merchants(player).trading(player).map(Stall::counter);
    }

    /** 客人对一样货讲价：话交给宿主答，价钱变没变都把货单重发一遍，手上的报价作废。 */
    static void haggle(ServerPlayer player, TradeWire.Haggle request) {
        var session = request.session();
        Optional<Component> said = Optional.empty();
        try {
            var view = merchants(player).view(player, session);
            var rows = view.stock().buy();
            int index = request.index();
            if (view.version() == request.version() && index >= 0 && index < rows.size()) {
                var goods = rows.get(index).goods();
                said = merchants(player).stall(player, session).counter().haggle().filter(rule -> rule.open(goods))
                        .map(rule -> rule.ask(goods));
            }
        } catch (TradeRejected closed) {
            // 窗已经关了，下面的回包会告诉客人。
        }
        var notice = said.isPresent() ? Component.empty() : label("stale");
        reply(player, session, TradeWire.INVALIDATED, notice, Optional.empty(), said);
    }

    private static void accept(ServerPlayer player, TradeWire.Accept accept) {
        var session = accept.session();
        var ticket = new MerchantService.Ticket(session, accept.branch(), accept.sequence());
        try {
            merchants(player).confirm(player, ticket);
            reply(player, session, accept.sequence(), label("done"), Optional.empty(), Optional.empty());
        } catch (TradeRejected rejected) {
            reply(player, session, accept.sequence(), label("stale"), Optional.empty(), Optional.empty());
        }
    }

    private static void reply(ServerPlayer player, UUID session, int sequence, Component notice,
                              Optional<TradeWire.Bill> quote, Optional<Component> remark) {
        try {
            var view = merchants(player).view(player, session);
            var counter = merchants(player).stall(player, session).counter();
            WATCHERS.put(player, new Watching(session, view));
            ServerPlayNetworking.send(player, new TradeWire.Reply(session, sequence, notice, quote,
                    stock(view, counter), remark));
        } catch (TradeRejected closed) {
            close(player, session);
            ServerPlayNetworking.send(player, new TradeWire.Close(session));
        }
    }

    private static void refresh(ServerPlayer player) {
        var watching = WATCHERS.get(player);
        if (watching == null) {
            return;
        }
        var session = watching.session();
        try {
            var view = merchants(player).view(player, session);
            var old = watching.view();
            var stock = view.stock();
            var previous = old.stock();
            if (view.version() != old.version() || stock.revision() != previous.revision()
                    || !view.wallet().equals(old.wallet()) || !sameAvailability(stock.sell(), previous.sell())) {
                reply(player, session, TradeWire.INVALIDATED, label("stale"), Optional.empty(), Optional.empty());
            }
        } catch (TradeRejected closed) {
            close(player, session);
            ServerPlayNetworking.send(player, new TradeWire.Close(session));
        }
    }

    private static boolean sameAvailability(List<MerchantOffers.Row> rows, List<MerchantOffers.Row> previous) {
        for (int index = 0; index < rows.size(); index++) {
            if (rows.get(index).availableLots() != previous.get(index).availableLots()) {
                return false;
            }
        }
        return true;
    }

    private static MerchantService merchants(ServerPlayer player) {
        return CurrencyService.get(player.level().getServer()).merchants();
    }

    /** 做不成时窗里说什么；找不开的，店家有自己的说法就用他的。 */
    static Component notice(ServerPlayer player, TradeRejected rejected, MerchantOffers.Page page) {
        var common = label(reason(rejected, page));
        if (rejected.reason() != TradeRejected.Reason.CHANGE) {
            return common;
        }
        return merchants(player).trading(player).flatMap(stall -> stall.counter().noChange()).orElse(common);
    }

    private static String reason(TradeRejected rejected, MerchantOffers.Page page) {
        boolean buying = page == MerchantOffers.Page.BUY;
        // 买货时生意人收款，卖货时生意人付款。
        var merchant = buying ? TradeRejected.Full.PAYEE : TradeRejected.Full.PAYER;
        return switch (rejected.reason()) {
            case FUNDS -> buying ? "funds" : "till_funds";
            case CHANGE -> "change_short";
            case SPACE -> {
                if (rejected.full() == merchant) {
                    yield "till_space";
                }
                yield buying ? "space" : "sold_space";
            }
            case GOODS -> "goods";
            case STALE, OPERATION_CONFLICT -> "stale";
        };
    }

    private static TradeWire.Stock stock(MerchantService.View view, Stall.Counter counter) {
        var purse = view.wallet();
        var wallet = CurrencyMod.catalog().denominations().stream()
                .map(coin -> new TradeWire.Coin(coin.item(), purse.counts().get(coin.item()))).toList();
        var stock = view.stock();
        long amount = purse.totalsByGroup().getOrDefault(BULLION, 0L);
        var buy = stock.buy().stream().map(row -> row(row, price(row.price()),
                counter.haggle().filter(rule -> rule.open(row.goods())).isPresent())).toList();
        var sell = stock.sell().stream().map(row -> row(row,
                counter.buying().flatMap(rule -> rule.declines(row.goods())).isPresent()
                        ? label("declined") : price(row.price()), false /* haggle */)).toList();
        return new TradeWire.Stock(view.version(), buy, sell, wallet, wen(amount));
    }

    private static TradeWire.Row row(MerchantOffers.Row row, Component price, boolean haggle) {
        return new TradeWire.Row(row.id(), row.goods(), price, row.availableLots(), row.countFormat(), haggle);
    }

    private static List<TradeWire.Coin> coins(Map<String, Integer> counts) {
        return CurrencyMod.catalog().denominations().stream().map(CurrencyCatalog.Coin::item)
                .filter(item -> counts.containsKey(item.toString()))
                .map(item -> new TradeWire.Coin(item, counts.get(item.toString()))).toList();
    }

    private static Component price(Price price) {
        var catalog = CurrencyMod.catalog();
        if (BULLION.equals(catalog.currency(price.currencyId()).group())) {
            return wen(catalog.value(price));
        }
        return catalog.format(price);
    }

    private static Component wen(long value) {
        long unit = CurrencyMod.catalog().denomination(INGOT).value();
        long major = value / unit;
        long minor = value % unit;
        if (major == 0) {
            return label("wen", minor);
        }
        if (minor == 0) {
            return label("liang", major);
        }
        return label("mixed", major, minor);
    }

    public static Component label(String name, Object... arguments) {
        return Component.translatable("trade.meridian_currency." + name, arguments);
    }
}
